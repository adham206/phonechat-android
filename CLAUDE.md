# PhoneChat — Android side

Context for whoever (human or Claude) picks up this repo next. Read this
before changing anything, and read **Testing status** at the bottom before
trusting that any native-bridge feature actually works — almost none of it
has run on a real device yet.

## What this is

A thin WebView "shell" app. It does **not** implement the chat UI natively —
it loads the PC server's web page (`http://<pc-ip>:<port>/?t=<token>`, served
by the sibling repo **`adham206/phonechat-pc`**) inside a `WebView` and adds
native Android capabilities the web page can't reach on its own: picking from
the gallery/camera, recording voice notes, cropping photos, clipboard sync,
and background notifications when the app is closed. Communication between
the web page's JS and native Android code goes through a single
`@JavascriptInterface`-annotated bridge object exposed as `window.Native` in
`MainActivity.java`.

`minSdkVersion` is **24** — several implementation choices below exist
specifically to stay compatible with API 24 (noted inline).

## Key files

- `app/src/main/java/com/phonechat/app/MainActivity.java` — the whole app:
  `WebView` setup, the `WebAppInterface` (`window.Native`) bridge, activity
  lifecycle, and wiring for every native feature below. This file has grown a
  lot across rounds; read it before assuming where something lives.
- `Uploader.java` — streams any `InputStream` directly to the PC's `/upload`
  endpoint via `HttpURLConnection`, bypassing the WebView's own (unreliable)
  file-chooser upload path.
- `GalleryActivity.java` — custom `MediaStore`-based photo/video grid with
  multi-select (built because the system picker + WebView file input combo
  was the original bug that started this whole native-bridge effort — picking
  from the gallery silently failed to send).
- `VoiceRecordActivity.java` — `MediaRecorder`-based voice notes (AAC/`.m4a`,
  180s cap).
- `CropActivity.java` — a self-contained photo-crop screen, **no external
  cropping library**. Custom `View` subclass draws the bitmap plus a
  draggable/resizable crop rectangle. Dims the area outside the crop rect with
  four non-overlapping `drawRect` strips, **not** `Canvas.clipOutRect()` —
  that API needs level 26+ and this app's minSdk is 24. Downscales large
  camera photos (`inSampleSize`) to a 1600px max dimension to avoid OOM.
- `ConnectionService.java` — foreground service for background notifications
  (see below).

## Native feature notes

- **Gallery/camera/voice → crop → upload flow:** a single non-multi-select
  image pick or a camera photo routes through `CropActivity`
  (`REQ_CROP = 4006`) before upload; multi-select picks and videos upload
  directly. `cropOriginalMime`/`cropOriginalName` preserve the original
  file's identity for the "use full image" (skip crop) path.
- **Clipboard sync:** `MainActivity` registers a
  `ClipboardManager.OnPrimaryClipChangedListener`
  (`watchClipboard()`) and pushes changes to the web page via
  `window.onNativeClipboard(text)`. `WebAppInterface.setClipboard(text)` is
  the reverse direction (web → native), guarded by an
  `ignoreNextClipboardChange` boolean so the PC-triggered write doesn't
  re-trigger the listener and loop. Server-side half lives in
  `phonechat-pc`'s `server/clipboard.js`.
- **Background notifications (`ConnectionService.java`):** a foreground
  service, type `dataSync` (deliberately **not** `connectedDevice` — that
  type has Bluetooth/UWB-style runtime permission prerequisites this app
  doesn't hold and would risk a `SecurityException` at `startForeground()`).
  It polls `GET /api/history?since=<lastSeenTs>` over plain
  `HttpURLConnection` every ~12s — deliberately **not** a persistent
  WebSocket client or OkHttp, to avoid any new Gradle dependency. Uses
  `MainActivity.isForeground` (set in `onResume()`/`onPause()`) to decide
  whether a newly-seen message deserves a notification, which elegantly
  avoids needing to distinguish "my own just-sent message" from "an
  incoming one" (no outgoing send can happen from this instance while
  backgrounded, by definition). **Known, accepted limitation:** Android 15
  adds new time limits on how long a `dataSync` foreground service may run in
  the background — the service will eventually stop and just restart next
  time the app is opened. This was a deliberate trade-off, not an oversight.
- **No OkHttp, no re-added explicit `androidx.core` dependency** anywhere in
  this app — both were deliberately avoided. An earlier attempt to add
  `androidx.core:core:1.12.0` explicitly caused a duplicate-Kotlin-stdlib-class
  build failure; the app relies on the version transitively bundled via
  `androidx.appcompat:appcompat:1.6.1` instead. Don't re-add it without a real
  reason, and if you do, test the build carefully.
- The app has **no custom icon/drawable resources at all** — notifications
  use the built-in `android.R.drawable.stat_notify_chat` system resource.

## Build / release process

Push to `main` → GitHub Actions runs `gradle assembleDebug` → on success,
publishes a GitHub Release tagged `apk-<run_number>` with the built APK.
There is no local build step required to ship — CI is the only thing that
has ever actually built this app (see Testing status: CI building
successfully only proves it *compiles*, not that it *works*).

## Current status (as of the last working round)

Last **released** APK: `apk-5` (contains only the gallery/camera/voice-note
native bridge + upload fix). Three more commits are merged to `main` and
passed CI but have **not** been packaged into a release yet:

1. Clipboard sync bridge
2. Photo crop screen
3. Background notifications (`ConnectionService`)

The next APK release should bundle all three together (and HTTPS/cert
pinning once that's done — see below) as `apk-6`, rather than shipping one
release per feature.

## Pending: HTTPS + certificate pinning

The PC side is being switched to serve over HTTPS with a self-signed
certificate (see `phonechat-pc`'s `CLAUDE.md` for the server-side plan — not
yet implemented there either as of this writing). The Android-side half,
**not yet started**, needs to:

1. Parse an `fp=<sha256-fingerprint>` query param out of the pairing URL
   (QR code or pasted link) alongside the existing token, and persist it in
   `SharedPreferences`.
2. Override `WebViewClient.onReceivedSslError(view, handler, error)`. The
   default behavior (`handler.cancel()`) is actually the *safe* default for
   an unrecognized cert — the naive "fix" of unconditionally calling
   `handler.proceed()` must **never** be used; that would silently disable
   TLS verification entirely (this is a well-documented Android
   anti-pattern — see CodeQL rule `java/improper-webview-certificate-validation`).
3. Extract the server's actual presented certificate's raw bytes via
   `Bundle b = SslCertificate.saveState(error.getCertificate()); byte[] der = b.getByteArray("x509-certificate");`
   (a documented, if obscure, public API — confirmed via research before
   writing this). Hash those bytes with `MessageDigest.getInstance("SHA-256")`
   and compare, constant-time if practical, against the pinned fingerprint
   from step 1.
4. Call `handler.proceed()` **only** on an exact match. On any mismatch
   (including "no pinned fingerprint saved yet" for an `https://` URL), call
   `handler.cancel()` and show the user a message asking them to re-scan the
   QR code — this is correct, expected behavior if the PC's certificate ever
   changes (e.g., reinstalled), not a bug to work around.
5. For backward compatibility, a plain `http://` pairing URL (no `fp` param)
   should skip all of this — `onReceivedSslError` won't even fire for
   non-TLS connections.

Do the research pass (WebView SSL error handling APIs, `SslCertificate`
internals) again before implementing if this has sat for a while — Android
WebView internals shift between OS/WebView-package versions.

## Testing status — read before assuming anything works

This app has been built entirely in a cloud sandbox with **no Android SDK
emulator and no physical Android device** available at any point. Every
feature below has only ever been confirmed to **compile successfully in
CI** — none of it has been exercised on an actual device:

- Gallery/camera/voice-note picking and upload (the original bug this
  whole native-bridge effort was built to fix)
- Photo crop touch interaction (the view-space ↔ bitmap-space coordinate
  math was reasoned through carefully but never touch-tested)
- Clipboard sync (`ClipboardManager` listener + native→web push)
- Background notifications (foreground service lifecycle, notification
  permission flow on API 33+, actual behavior under Android's background
  execution limits)

**If you now have a real device or emulator, testing all of the above is the
single highest-value next step** before adding more features — treat
everything above as "should work, reasoned through carefully, never
confirmed" rather than "known working."
