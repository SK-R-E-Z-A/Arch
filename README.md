# Arch — ultra-fast, minimal-RAM Android browser

Clean-room native **Kotlin** browser on the Android **System WebView** (no bundled
Chromium, no Flutter/RN, zero `lib/*.so`). Red-on-OLED-black. Zero telemetry.

- **Package:** `com.arch.browser`  ·  **minSdk** 26 · **target/compile** 35
- **No** Firebase / Crashlytics / Play-Services-Measurement / datatransport / RxJava.
- Concurrency: Kotlin **Coroutines + StateFlow** only. DI: a tiny `by lazy` service locator.
- UI: classic Android **Views** (not Compose) — lower heap + faster cold start.

## Build & install

Needs JDK 17 and an Android SDK (`sdk.dir` in `local.properties`, or `ANDROID_HOME`).

```
./gradlew assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest    # JVM tests, no device needed
./gradlew assembleRelease      # signed if a key is configured (below), otherwise app-release-unsigned.apk
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### Release signing
Create a key once, **outside the repo**, and back it up: an app can only be updated with the same key.
```
keytool -genkeypair -v -keystore "$HOME/arch-release.jks" -alias arch -keyalg RSA -keysize 4096 -validity 10000
```
Then add these to `local.properties` (gitignored), or set the environment variables
`ARCH_STORE_FILE`, `ARCH_STORE_PASSWORD`, `ARCH_KEY_ALIAS`, `ARCH_KEY_PASSWORD`:
```
release.storeFile=C:/Users/you/arch-release.jks
release.storePassword=...
release.keyAlias=arch
release.keyPassword=...
```

## Architecture

| Concern | Where | Notes |
|---|---|---|
| Zero-bloat start | `ArchApplication` | `onCreate()` only registers the service locator; all heavy work deferred past the first frame in `MainActivity.deferredInit()`. |
| Tabs in memory | `tab/TabManager`, `tab/WebViewPool` | 4 loaded tabs (2 under ~3 GB RAM, 1 on low-RAM devices), paused while off screen. The rest are `saveState()`-serialized + `destroy()`-ed; URL/scroll persisted to SQLite. Leaving the app keeps them loaded; memory pressure (`TRIM_MEMORY_RUNNING_LOW` and above) drops all but the active one. A dead renderer reloads its page instead of crashing the app. |
| Private tabs | `tab/TabManager`, `tab/WebViewPool` | Own WebView profile, negative tab ids, never written to the database, history or icon cache. Wiped when the last one closes; the profile folder is deleted at the next start. Hidden if the WebView lacks `MULTI_PROFILE`. |
| Menu and page tools | `ui/MenuSheet`, `PageTools` | Read aloud uses the phone's speech engine; Translate opens the page through Google Translate, so Google sees its address. |
| Settings | `util/Prefs`, `SettingsActivity` | `settings.xml` lists sites with ads allowed, so it is left out of cloud backup. |
| Ad/tracker blocking | `engine/ContentBlocker` | Memory-mapped sorted FNV-1a hash table (`assets/blocklist.bin`, kept uncompressed). Binary-search match in `shouldInterceptRequest`; ~0 ART heap. Never blocks a page load or a site's own host. Rebuild via `tools/BlockListGen.java`. |
| Storage | `data/ArchDatabase` | SQLite **WAL**, `synchronous=NORMAL`, indexed `tabs`/`history`/`bookmarks`/`site_settings`. |
| Security | `res/xml/network_security_config.xml`, manifest, `res/xml/*`, `MainActivity.openExternal` | `http://` pages **blocked by the app** until approved per host per session (`TabManager.mayLoad`; the platform flag has to allow cleartext for that to be possible); mixed content never allowed; bad certificates never bypassed; user CAs trusted in **debug only**; FileProvider limited to cache and Arch's downloads; no global JS bridge; external `intent:` URLs sanitized against redirection (CWE-926); cloud backup excludes browsing history (prefs only). |
| Build | `app/build.gradle.kts`, `gradle.properties` | R8 full mode, `isShrinkResources`, `baseline-prof.txt` + ProfileInstaller. |

## Features
- Tabs (private too), bookmark folders with HTML import/export, history, themes, custom CSS, search shortcuts, gestures, keyboard shortcuts.
- Page tools: reader mode, element hider and inspector, media finder, QR show and scan, page source, network and console log, picture-in-picture.
- Own downloader (pause, resume, retry), ad filter lists, per-site camera/microphone/location, cookie view, Do Not Track.
- Userscripts, an AI assistant on your own server and key, saved passwords behind the screen lock, bookmark sync over your own WebDAV server.
- Up to 8 pinned sites on the start page, pull down to reload, app icon shortcuts, a home screen search widget.
- Tab groups, an optional screen-lock on private tabs, and pages saved for reading offline. Saved pages stay until you delete them, private ones too.
- A Customize screen: accent colour, corners, pure black, toolbar at top or bottom, what the start page and menu show.

## Permissions
| Permission | Why |
|---|---|
| Internet, network state | Browsing; "images on Wi-Fi only" |
| Foreground service (data sync), notifications | Downloads that keep running |
| Camera, microphone, audio settings, location | Only when a site you allow asks, or to scan a QR code |

## Known gaps
- Blob files fail if the page withdraws them or forbids reading; streamed video cannot be downloaded.
- Downloaded APK files may not open for installing (Arch does not ask for that permission).
- Subscribed ad lists use host rules and per-site hiding only.
- Reader mode and the element picker do not see inside frames or shadow DOM.
- Add to Home works only if the home screen app supports pinned shortcuts.
- On Android 8-9 downloads go to the app's own folder, which needs no storage permission.
- A 307/308 redirect of a form POST from https to http is caught only after the request was sent.
- WebView navigation back-stack survives tab switches/trims (saved Bundle) but not a full
  process death (only URL + scroll are persisted to disk there).
- `cacheMode` is `LOAD_DEFAULT`, **not** the requested `LOAD_CACHE_ELSE_NETWORK` — the latter
  serves stale pages and breaks logins; WebView's BFCache already gives instant back/forward.
  Flip it in `WebViewPool.create()` if you want the original behavior.

## Blocklist sources
`tools/lists/adaway.txt`: [AdAway](https://github.com/AdAway/adaway.github.io), CC BY 3.0.
`tools/lists/stevenblack.txt`: [StevenBlack/hosts](https://github.com/StevenBlack/hosts), MIT.
Both taken unmodified at StevenBlack/hosts commit `8066d290`; compiled together with `tools/blocklist_domains.txt`,
minus `tools/allowlist_domains.txt`.

## Icons
Generated from `../arch logo.jpeg` via JDK ImageIO into adaptive foreground/monochrome
(108dp), legacy square/round (48dp) and white notification silhouettes (24dp) across all
five densities, on a `#0A0A0A` background.

## License
Apache-2.0, see [LICENSE](LICENSE). Created by [SK-R-E-Z-A](https://github.com/SK-R-E-Z-A); keep the [NOTICE](NOTICE) when you reuse it.
