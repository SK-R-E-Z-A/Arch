# Arch — ultra-fast, minimal-RAM Android browser

Clean-room native **Kotlin** browser on the Android **System WebView** (no bundled
Chromium, no Flutter/RN, zero `lib/*.so`). Red-on-OLED-black. Zero telemetry.

- **Package:** `com.arch.browser`  ·  **minSdk** 26 · **target/compile** 35
- **No** Firebase / Crashlytics / Play-Services-Measurement / datatransport / RxJava.
- Concurrency: Kotlin **Coroutines + StateFlow** only. DI: a tiny `by lazy` service locator.
- UI: classic Android **Views** (not Compose) — lower heap + faster cold start.

## Build & install

> This machine has JDK 17 but **no Android SDK / Gradle**, so the APK was **not compiled here**.
> Build it on a machine with Android Studio (the SDK + Gradle come with it).

**Android Studio (recommended)**
1. Open the `ArchBrowser/` folder. On first sync, Studio completes the Gradle wrapper
   and downloads the SDK packages it needs.
2. Run ▶ on the `app` configuration, or **Build → Build APK(s)**.

**Command line** (needs `ANDROID_HOME`/`local.properties` pointing at an SDK, plus the
wrapper JAR — see note):
```
cd ArchBrowser
./gradlew assembleDebug      # app/build/outputs/apk/debug/app-debug.apk
./gradlew assembleRelease    # requires a signing config
```

Install to a connected phone (this machine already has `adb` via scrcpy):
```
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### Note on the Gradle wrapper JAR
`gradle/wrapper/gradle-wrapper.jar` is the one binary not included (it can't be authored
as text). Android Studio adds it automatically on first sync. To generate it from a shell
instead, run once with a system Gradle: `gradle wrapper --gradle-version 8.9`.

## Architecture

| Concern | Where | Notes |
|---|---|---|
| Zero-bloat start | `ArchApplication` | `onCreate()` only registers the service locator; all heavy work deferred past the first frame in `MainActivity.deferredInit()`. |
| Low-RAM tabs | `tab/TabManager`, `tab/WebViewPool` | ≤1 live WebView (≤2 on high-RAM). Inactive tabs are `saveState()`-serialized + `destroy()`-ed; URL/scroll persisted to SQLite. `onTrimMemory(UI_HIDDEN)` destroys inactive renderers. |
| Ad/tracker blocking | `engine/ContentBlocker` | Memory-mapped sorted FNV-1a hash table (`assets/blocklist.bin`, kept uncompressed). Binary-search match in `shouldInterceptRequest`; ~0 ART heap. Rebuild via `tools/BlockListGen.java`. |
| Storage | `data/ArchDatabase` | SQLite **WAL**, `synchronous=NORMAL`, indexed `tabs`/`history`/`bookmarks`/`site_settings`. |
| Security | `res/xml/network_security_config.xml`, manifest, `res/xml/*`, `MainActivity.openExternal` | Cleartext **off**; user CAs trusted in **debug only**; FileProvider limited to `cache-path`; no global JS bridge; external `intent:` URLs sanitized against redirection (CWE-926); cloud backup excludes browsing history (prefs only). |
| Build | `app/build.gradle.kts`, `gradle.properties` | R8 full mode, `isShrinkResources`, `baseline-prof.txt` + ProfileInstaller. |

## Known v1 gaps (intentional, documented)
- No file-upload (`<input type=file>`) chooser, no custom download UI yet.
- History/bookmarks are recorded but have no dedicated list screen yet.
- WebView navigation back-stack survives tab switches/trims (saved Bundle) but not a full
  process death (only URL + scroll are persisted to disk there).
- `cacheMode` is `LOAD_DEFAULT`, **not** the requested `LOAD_CACHE_ELSE_NETWORK` — the latter
  serves stale pages and breaks logins; WebView's BFCache already gives instant back/forward.
  Flip it in `WebViewPool.create()` if you want the original behavior.

## Icons
Generated from `../arch logo.jpeg` via JDK ImageIO into adaptive foreground/monochrome
(108dp), legacy square/round (48dp) and white notification silhouettes (24dp) across all
five densities, on a `#0A0A0A` background.
