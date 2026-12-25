// The old Camera API on purpose: it turns the preview itself and hands over plain brightness bytes, which
// camera2 needs several times the code for. It is deprecated but still works on every Android version.
@file:Suppress("DEPRECATION")

package com.arch.browser

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.hardware.Camera
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.view.TextureView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.arch.browser.databinding.ActivityQrScanBinding
import com.arch.browser.engine.QrCodes
import com.arch.browser.ui.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Reads a QR code and returns its text as [EXTRA_TEXT]. The text is untrusted; this screen never opens it. */
class QrScanActivity : AppCompatActivity(), TextureView.SurfaceTextureListener {

    private class Shape(val width: Int, val height: Int, val info: Camera.CameraInfo)

    private lateinit var binding: ActivityQrScanBinding

    // Opening, decoding and releasing all happen on this one thread, so they can't overlap.
    private val thread = HandlerThread("qr-camera").apply { start() }
    private val worker = Handler(thread.looper)
    private var camera: Camera? = null // camera thread only

    private var resumed = false
    private var shape: Shape? = null
    private var rotation = 0

    // Nothing to do with the answer: start() runs again on resume and looks for itself.
    private val askCamera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { start() }
    private val pickImage = registerForActivityResult(ActivityResultContracts.GetContent()) { if (it != null) read(it) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityQrScanBinding.inflate(layoutInflater)
        setContentView(binding.root)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(0, bars.top, 0, bars.bottom)
            insets
        }
        binding.back.setOnClickListener { finish() }
        binding.fromImage.setOnClickListener {
            try {
                pickImage.launch("image/*")
            } catch (e: ActivityNotFoundException) {
                toast(R.string.no_app)
            }
        }
        binding.preview.surfaceTextureListener = this
        if (savedInstanceState == null && hasCamera() && !allowed()) askCamera.launch(Manifest.permission.CAMERA)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        start()
    }

    override fun onPause() {
        resumed = false
        shape = null
        onCamera { close() }
        super.onPause()
    }

    override fun onDestroy() {
        thread.quitSafely() // after the close() from onPause
        super.onDestroy()
    }

    private fun hasCamera() = packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)

    private fun allowed() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun start() {
        if (!resumed) return
        if (!hasCamera()) return say(R.string.page_qr_no_camera)
        if (!allowed()) return say(R.string.page_qr_no_permission)
        val texture = binding.preview.surfaceTexture ?: return // onSurfaceTextureAvailable comes back here
        rotation = binding.preview.display?.rotation ?: 0
        val turn = rotation
        onCamera { open(texture, turn) }
    }

    // ---- camera thread ----

    private fun onCamera(run: () -> Unit) = worker.post { guard(run) }

    /** Camera calls throw bare RuntimeExceptions: in use, switched off by policy, unplugged. */
    private fun guard(run: () -> Unit) {
        try {
            run()
        } catch (e: Exception) {
            close()
            say(R.string.page_qr_no_camera)
        }
    }

    private fun open(texture: SurfaceTexture, rotation: Int) {
        if (camera != null) return
        val infos = List(Camera.getNumberOfCameras()) { id -> Camera.CameraInfo().also { Camera.getCameraInfo(id, it) } }
        val id = infos.indexOfFirst { it.facing == Camera.CameraInfo.CAMERA_FACING_BACK }.coerceAtLeast(0)
        val cam = Camera.open(id)
        camera = cam

        val settings = cam.parameters
        // About 1280x720: enough for a dense code, and quick to decode.
        val sizes = settings.supportedPreviewSizes.sortedBy { it.width * it.height }
        val size = sizes.lastOrNull { it.width * it.height <= 1_000_000 } ?: sizes.first()
        settings.setPreviewSize(size.width, size.height)
        // ponytail: a camera without continuous focus stays where it is; add tap to focus if one turns up.
        listOf(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE, Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO)
            .firstOrNull { it in settings.supportedFocusModes.orEmpty() }
            ?.let { settings.focusMode = it }
        cam.parameters = settings

        cam.setErrorCallback { _, _ ->
            close()
            say(R.string.page_qr_no_camera)
        }
        cam.setDisplayOrientation(degrees(infos[id], rotation))
        cam.setPreviewTexture(texture)
        // There is one buffer and it goes back only after decoding, so frames in between are dropped.
        // Frames are NV21, the default format: width * height brightness bytes, then half as many for colour.
        cam.addCallbackBuffer(ByteArray(size.width * size.height * 3 / 2))
        cam.setPreviewCallbackWithBuffer { frame, source ->
            guard {
                if (frame != null && camera === source) {
                    val text = QrCodes.decode(frame, size.width, size.height)
                    if (text == null) source.addCallbackBuffer(frame) else runOnUiThread { deliver(text) }
                }
            }
        }
        cam.startPreview()

        say(R.string.page_qr_hint)
        runOnUiThread {
            if (resumed) {
                shape = Shape(size.width, size.height, infos[id])
                fit()
            }
        }
    }

    private fun close() {
        val cam = camera ?: return
        camera = null
        try {
            cam.setPreviewCallbackWithBuffer(null)
            cam.stopPreview()
        } catch (e: RuntimeException) {
            // Already dead; it still has to be released.
        } finally {
            cam.release()
        }
    }

    // ---- main thread ----

    /** Show the whole picture, upright and undistorted. */
    private fun fit() {
        val shape = shape ?: return
        val view = binding.preview
        if (view.width == 0 || view.height == 0) return
        rotation = view.display?.rotation ?: return
        val degrees = degrees(shape.info, rotation)
        onCamera { camera?.setDisplayOrientation(degrees) }

        val sideways = degrees % 180 != 0
        val width = (if (sideways) shape.height else shape.width).toFloat()
        val height = (if (sideways) shape.width else shape.height).toFloat()
        val scale = minOf(view.width / width, view.height / height)
        // The view stretches the picture to its own size; undo that around the centre.
        view.setTransform(Matrix().apply {
            setScale(width * scale / view.width, height * scale / view.height, view.width / 2f, view.height / 2f)
        })
    }

    /** How far to turn the picture; from the documentation of Camera.setDisplayOrientation. */
    private fun degrees(info: Camera.CameraInfo, rotation: Int): Int {
        val screen = rotation * 90 // Surface.ROTATION_0..270 are 0..3
        return if (info.facing == Camera.CameraInfo.CAMERA_FACING_FRONT) (360 - (info.orientation + screen) % 360) % 360
        else (info.orientation - screen + 360) % 360
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) = start()

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) = fit()

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
        // Turning the phone upside down changes no size, so nothing else reports it.
        if (binding.preview.display?.rotation != rotation) fit()
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        // The camera has to let go first. After onDestroy the thread is gone, and so is the camera.
        val queued = worker.post {
            close()
            surface.release()
        }
        return !queued // true: the view releases it
    }

    private fun say(@StringRes text: Int) = runOnUiThread { binding.status.setText(text) }

    private fun read(uri: Uri) {
        lifecycleScope.launch {
            val text = withContext(Dispatchers.IO) { decodeImage(uri) }
            if (text != null) deliver(text) else if (!isFinishing) toast(R.string.page_qr_none)
        }
    }

    private fun decodeImage(uri: Uri): String? = try {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        options.inSampleSize = QrCodes.sampleSize(options.outWidth, options.outHeight)
        options.inJustDecodeBounds = false
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            ?.let { QrCodes.decode(it) }
    } catch (e: Exception) {
        null // gone, not ours to read, or not a picture
    }

    /** The camera and a picked image can both find a code; the first one wins. */
    private fun deliver(text: String) {
        if (isFinishing) return
        setResult(RESULT_OK, Intent().putExtra(EXTRA_TEXT, text))
        finish()
    }

    companion object {
        const val EXTRA_TEXT = "text"
    }
}
