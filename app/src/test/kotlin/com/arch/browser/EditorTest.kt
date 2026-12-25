package com.arch.browser

import android.app.Activity
import android.os.Bundle
import android.os.Parcel
import android.widget.EditText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class EditorTest {

    @Test fun `a large text survives recreation without going into the bundle`() {
        val caller = Robolectric.buildActivity(Activity::class.java).setup().get()
        EditorActivity.open(caller, R.string.save, R.string.save, "x") {}
        val controller = Robolectric.buildActivity(EditorActivity::class.java).setup()
        // Twice the limit below, so that it would show in the Bundle; in lines, or the layout gets slow.
        val changed = ("y".repeat(99) + "\n").repeat(2_000)
        controller.get().findViewById<EditText>(R.id.text).apply {
            setText(changed)
            setSelection(7)
        }

        val bundle = Bundle()
        controller.saveInstanceState(bundle)
        val parcel = Parcel.obtain()
        parcel.writeBundle(bundle)
        assertTrue("state is ${parcel.dataSize()} bytes", parcel.dataSize() < 100_000)
        parcel.recycle()

        controller.recreate()
        val field = controller.get().findViewById<EditText>(R.id.text)
        assertTrue("changed text is back", changed == field.text.toString()) // no huge failure message
        assertEquals(7, field.selectionStart)

        controller.get().finish() // or the request leaks into other tests
        controller.pause().stop().destroy()
    }
}
