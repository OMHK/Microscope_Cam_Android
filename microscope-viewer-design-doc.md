# USB Microscope Viewer — Android App Design Document

## 1. Overview

A native Android app that connects to a USB microscope camera (RELIFE M13) over
USB-OTG and provides a live, low-latency view with capture tools, aimed at bench
use during electronics repair work and product photography for resale listings.

Primary use cases (all in scope):
- Board/SMD repair inspection — solder joints, fine-pitch ICs, dead-bug mounts
- General-purpose magnified inspection
- Documentation photos for resale listings

## 2. Hardware Context: RELIFE M13

- Sensor: 1/2.33" 38MP CMOS
- Outputs: HDMI (Type-A) and USB (Type-B) simultaneously; TF card slot for
  standalone recording
- **USB video mode is what this app uses**: UVC-compliant, MJPG only, capped at
  1920x1080@30fps (also offers 1280x720@30, 640x480@30, 320x240@30). The HDMI
  output is higher-capability but irrelevant to this app.
- Power: external DC 5V–12V input — the camera is **not** USB bus-powered, so
  OTG power delivery from the Android device is not a constraint.
- Exposure/white-balance/brightness control support over UVC is **unconfirmed**
  — some budget UVC microscopes only expose fixed auto-exposure with no
  standard or vendor-extension controls. Flagged as an open item (Section 11).

Physical connection: M13's USB-B port → USB-B-to-USB-C (or USB-B-to-USB-A +
USB-A-to-USB-C OTG adapter) cable → Android device's USB-C port. Confirm the
target device supports USB host/OTG mode.

Sources: RELIFE M-12/M-13 spec sheet (worldgsmtelecom.com, martview.com);
USB Video Class overview (Wikipedia).

## 3. Goals

- Real-time, low-latency live view of the M13 feed suitable for hands-on
  soldering/rework (not just still-photo capture)
- Fast snapshot capture for repair documentation and resale photos
- Freeze-frame for steady inspection without camera shake
- Organize captures by session/project (e.g. a repair batch, a listing)
- Reliable on a dedicated bench device — long uptime, graceful USB
  reconnect handling

## 4. Non-Goals (v1)

- Certified/calibrated measurement (any on-screen ruler is approximate only —
  USB microscopes don't guarantee reproducible magnification per frame unless
  physically locked at a fixed zoom/working distance)
- HDMI capture path
- Simultaneous multi-camera support
- Cloud sync / remote access — local storage only

## 5. Target Environment & Assumptions

- Dedicated Android tablet or phone kept at the bench, permanently paired
  with the M13
- Sideloaded APK — no Play Store distribution, so no Play policy or scoped
  external-distribution constraints to design around
- **Assumption** (device/OS version not yet specified): target modern stable
  Android, min SDK 26+ (broad USB host support), since this is unconfirmed,
  Claude Code should keep the USB/camera layer behind an interface
  (Section 7) so minSdk can be tightened or loosened without a rewrite
- Device is assumed USB-C with OTG host mode support

## 6. Feature Set

### Phase 1 — MVP
- USB device detection & permission flow (attach/detach events, Android's
  USB permission dialog, persist granted permission across launches)
- Live preview at best available resolution, defaulting to 1920x1080@30 MJPG
  with a resolution picker as fallback (see Section 11 on decode performance)
- Digital pinch-to-zoom / pan on the live feed. Note: this crops/scales the
  already-1080p-capped frame, so it's a framing convenience, not a way to
  recover more detail — optical zoom via the M13's own focus/zoom ring
  remains the primary tool for fine-pitch inspection. Worth surfacing this
  distinction in-app (e.g. not implying zoomed captures gain resolution)
- Freeze frame — pause the live feed on demand
- Snapshot capture to local storage, full-frame JPEG, with a small
  confirmation dialog naming the save path after each capture
- Keep-screen-on while the app is foregrounded
- ~~In-app gallery of captures~~ — **cut 2026-09-08**: captures go through
  MediaStore already, so they show up in the system Gallery/Photos app for
  free; a duplicate in-app browsing UI wasn't worth maintaining, especially
  given backgrounding the app to check a separate screen risks the
  camera-reopen fragility from Section 11 item 8. The save-path dialog
  above replaces it for the "did I get the shot" bench-side check.

### Phase 2
- Video recording (MP4)
- On-screen grid/crosshair overlay for centering (software overlay,
  independent of the M13's own on-sensor crosshair feature)
- ~~Manual exposure/white-balance controls~~ — **dropped 2026-09-08**:
  confirmed non-functional on the M13 (Section 11 item 1); the underlying
  brightness/contrast plumbing is still in `MicroscopeSource` if a future
  camera makes this viable again
- Session/project tagging — named folders such as a specific repair batch or
  a resale listing, matching how captures are actually organized
- Side-by-side comparison view of two saved frames (e.g. before/after repair)
- Approximate on-screen scale bar (explicitly labeled as non-calibrated)

### Phase 3 — stretch
- Share-sheet export with a naming convention matching resale listing SKUs
- Basic annotation (arrows/circles) on saved images for repair notes or
  flagging listing defects
- Support for a second/alternate USB camera source

## 7. Technical Architecture

- **Platform**: Native Android, Kotlin, Jetpack Compose UI
- **USB/UVC layer**: `ernestp/AndroidUSBCamera` — the actively maintained
  fork of the formerly-popular `jiangdongguo/AndroidUSBCamera` (upstream has
  had no commits since Sep 2024). The fork targets current Android versions,
  needs no root, and works purely through `UsbManager` + libusb/libuvc — it
  doesn't depend on the device vendor having enabled Android's built-in
  external-camera HAL, which is not something to assume is present on an
  arbitrary tablet.
  - Note for Claude Code: keep this behind a `MicroscopeSource` interface so
    the concrete UVC implementation (or a future Camera2-external-camera
    fallback, where supported) can be swapped without touching UI/capture
    code.
  - **Confirmed API** (read from the library's actual v3.6.0 source, not
    guessed): the fork kept the original package name
    `com.jiangdg.ausbc` (not `ernestp`). The current, non-deprecated public
    entry point is the abstract `com.jiangdg.ausbc.base.CameraFragment` — a
    real Fragment, not a plain class (a lower-level `CameraClient` exists
    but is `@Deprecated` since 3.3.0 and has an `internal` constructor —
    avoid it). Embed `CameraFragment` subclasses into Compose via the
    official `androidx.fragment:fragment-compose` `AndroidFragment`
    composable rather than manual `FragmentContainerView` plumbing.
- **App architecture**: MVVM, single-Activity + Compose navigation
- **Suggested module breakdown**:
  - `usb` — device detection, permission flow, UVC session lifecycle
  - `camera` — `MicroscopeSource` abstraction over the UVC library
  - `capture` — snapshot/video capture, file writing
  - `storage` — session/project folder management, naming
  - `ui` — Compose screens (Live View, Settings) — no in-app Gallery
    screen (cut 2026-09-08, see Section 6)
- **Storage**: write via `MediaStore` (Pictures/Videos) rather than purely
  app-private storage, so captures show up in the device's normal Files/
  Gallery apps and are easy to pull off via USB — useful given captures feed
  into resale listings, and doubles as the browsing UI since there's no
  in-app one. Subfolder per session.
- **Manifest**: declare `<uses-feature android:name="android.hardware.usb.host">`.
  Also declare a class-based `device_filter.xml` (USB class 14 = Video) +
  an `android.hardware.usb.action.USB_DEVICE_ATTACHED` intent-filter on the
  launch activity, for best-effort auto-launch + auto-permission-grant on
  attach. This is genuinely best-effort, not universal: most consumer UVC
  cameras (likely the M13 included) declare a composite "Miscellaneous"
  class at the device level via an Interface Association Descriptor, and
  only expose the Video class per-interface — invisible to this
  device-level manifest filter. When it doesn't match, the app must be
  opened manually; permission then goes through the normal
  `UsbManager.requestPermission()` dialog once per attach.
- **Device filtering (runtime, universal)**: rather than matching a
  specific vendor/product ID, the `usb` module identifies any UVC camera by
  scanning attached devices' USB interfaces for class 14 (Video) — this is
  what actually matters day to day, works with the M13 or any UVC
  replacement/second camera without a hardware-ID lookup, and doesn't
  depend on the manifest filter above matching.

## 8. UI/UX Flow (brief)

- **Live View** (home): full-screen preview; bottom toolbar for snapshot,
  record, freeze, zoom; top bar for resolution/exposure quick-settings and a
  connection-status indicator (attached / streaming / disconnected). A
  snapshot shows a small confirmation dialog naming the save path — no
  separate Gallery screen (cut 2026-09-08; system Gallery/Photos app covers
  browsing since captures already go through MediaStore)
- **Settings** (gear button, disabled while recording): theme, overlay,
  mirror/flip, start in full screen, session folder and file name prefix,
  default resolution, camera to open first, video quality, save notice,
  volume buttons, version and licenses. Details in Section 12, step 7

## 9. File Naming Convention

`Pictures/MicroscopeViewer/<session-name>/<yyyyMMdd_HHmmss>.jpg`
(and `.mp4` for video). Default session name is date-based if the user hasn't
picked/created one. An optional prefix from the settings gives
`<prefix>_<yyyyMMdd_HHmmss>.jpg`.

## 10. Non-Functional Requirements

- **Latency**: target well under 200ms glass-to-glass — this is used live
  while soldering, not just for stills, so buffering must be minimized
- **Stability**: multi-hour bench sessions; must survive USB disconnect/
  power blips and auto-resume the stream when the device reappears, without
  crashing or requiring app restart
  - **Confirmed gap (2026-09-08 real-hardware test)**: this does NOT
    currently work. A reconnect can change the M13's USB bus/device path
    (`/dev/bus/usb/X/Y`), and `libausbc`'s internal `USBMonitor` polls
    `hasPermission()` for the new path every ~5s indefinitely without ever
    re-triggering a permission request — it just silently never recovers,
    stuck showing our "opening camera" state forever, with no ERROR
    surfaced. Recovery currently requires manually re-triggering the OS
    permission flow (unplug/replug and re-grant). Needs real fixing before
    Phase 1 is actually done, not just deferred to build-order step 7 —
    see item 8 below.
- **No network dependency** for any core function

## 11. Open Questions / Risks for Claude Code to Resolve During Implementation

1. ~~**Exposure/WB/brightness controls**~~ — **confirmed non-functional on
   the M13, 2026-09-08**: `libausbc`'s `CameraFragment` exposes
   `setBrightness/getBrightness` and `setContrast/getContrast` (no separate
   exposure or white-balance API despite this item's original wording —
   brightness/contrast is all that's actually available). Tested on real
   hardware: setting brightness from 0 to 228 produced zero visible change
   in the image, and re-querying `getBrightness()` afterward still
   returned 0 — the value doesn't even stick internally, let alone reach
   the sensor. This is exactly the risk flagged in Section 2 (some budget
   UVC boards accept the control write but don't honor it). Per-user
   decision 2026-09-08: the Controls UI (brightness/contrast sliders) was
   removed from `ui/MainActivity.kt` — a slider confirmed to do nothing
   would just look broken at the bench. The underlying plumbing
   (`MicroscopeSource.getBrightnessLevel/setBrightnessLevel/
   getContrastLevel/setContrastLevel`, implemented in
   `UvcPreviewFragment.kt`) was deliberately left in place — cheap to
   keep, and ready to wire back into the UI if a future camera (Section 6
   Phase 3 "second/alternate USB camera source") actually honors these
   controls. Don't re-add UI for this without re-testing on whatever
   hardware is in use at the time.
2. ~~**Cable/OTG confirmation**~~ — **confirmed 2026-09-08**: OTG host mode
   and cabling work; the M13 attaches and streams.
3. ~~**Target device/OS version**~~ — **confirmed 2026-09-08, corrected
   2026-09-30**: Android 15 (SDK 35), model string `Tab_A6_Kids` — but the
   crash logs' build fingerprint
   (`Blackview/Tab_A6_Kids_NEU/Tab_A6_Kids:15/...`) shows this is actually
   a **Blackview**-manufactured device rebranded as "Tab A6 Kids," not a
   genuine Samsung Galaxy Tab A6 as the model string alone suggested.
   Still well above minSdk 26, no reason to change that assumption based
   on this alone — but don't assume Samsung-specific quirks/support apply.
4. **MJPG decode load at 1080p30**: verify sustained performance on the
   actual target device; fall back to a 720p30 default if frame drops occur
   on lower-end hardware.
5. **Latency budget has no confirmed implementation path**: the <200ms
   glass-to-glass target (Section 10) assumes GPU-accelerated rendering.
   Confirm `ernestp/AndroidUSBCamera`'s render path (it exposes an OpenGL
   `RenderMode` option) is actually wired up end-to-end rather than falling
   back to a decode-to-Bitmap-to-ImageView path, which would blow the
   budget.
   - **New finding 2026-09-08**: `getCameraRequest()` currently uses
     `RenderMode.NORMAL`, not `RenderMode.OPENGL` (changed from this doc's
     original OPENGL recommendation during Phase 1 work, reason not
     recorded at the time). Logcat during plain idle streaming shows
     near-continuous background GC (every few hundred ms), consistent with
     a Java-side-heavy per-frame path rather than GPU-accelerated
     rendering — worth switching back to `RenderMode.OPENGL` and
     re-measuring before trusting the latency budget, rather than assuming
     NORMAL is fine because the preview looks smooth on this one device.
6. ~~**Frame orientation/mirroring**~~ — **confirmed fine 2026-09-08**: M13
   preview and captures both come through right-side-up, not
   flipped/mirrored, on real hardware.
7. **Storage permission across SDK levels**: `MediaStore` inserts need no
   runtime permission on API 29+, but minSdk 26–28 (if targeted per item 3)
   still needs legacy `WRITE_EXTERNAL_STORAGE`. The `storage` module should
   branch on `Build.VERSION.SDK_INT`.
8. **USB permission doesn't survive a reconnect that changes the device's
   bus path (confirmed bug, not theoretical)**: `libausbc`'s `USBMonitor`
   polls `hasPermission()` against whatever `/dev/bus/usb/X/Y` path the
   device currently has, but Android's permission grant was tied to the
   path at grant time. A reconnect that reassigns the path (observed on
   real hardware, cause not yet isolated — could be a marginal cable/OTG
   adapter, or normal Android renumbering behavior) leaves the app stuck
   silently polling forever with no error surfaced, no re-prompt, and no
   automatic recovery. This directly breaks the Section 10 stability
   requirement and needs a real fix (e.g., detect a stuck Opening state
   and force a fresh `requestPermission()` cycle) before Phase 1 build-order
   step 7 (reconnect handling) — don't assume the existing wiring already
   covers this.
   - **Fixed 2026-09-08**: `UvcPreviewFragment` now runs a periodic watchdog
     (`restartWatchdog()`) that force-calls `requestPermission()` if stuck
     in `Opening` or `Idle`-with-device-present for 8s. Confirmed working
     on real hardware across several power-cycles. One follow-up bug found
     and fixed along the way: the watchdog's own timer must be *restarted*
     on every explicit fresh attempt (`start()`/`selectDevice()`), not left
     running on its original schedule — otherwise it can fire mid-attempt
     and interrupt a legitimately-slow-but-succeeding open, which looked
     like "takes a while to load" rather than a clean failure.
   - Also added a manual "Select Camera" picker (button + dropdown, backed
     by `MicroscopeSource.availableDevices()`/`selectDevice()`) as a
     user-facing fallback retry, independent of the automatic watchdog.

9. **Blindly auto-opening "any UVC-class device" can crash the whole app on
   an incompatible one — confirmed real, 2026-09-30, not theoretical.**
   Universal detection (Section 7 — matching by USB class 14 rather than
   the M13's specific VID/PID) is still the right call for the picker, but
   auto-*opening* the first UVC device found is not: an unrelated HDMI
   capture dongle (`Actions Micro`, vendor 7649/product 61717) that
   happened to also be plugged in got auto-opened instead of the M13, and
   its malformed UVC streaming descriptor
   (`ctrl_if.bEndpointAddress is null`) triggered a native crash deep in
   `libuvc`/`libusb` (`FORTIFY: pthread_mutex_lock called on a destroyed
   mutex`, sometimes a SIGSEGV instead — same code path, memory-corruption
   symptom varies) that kills the entire process. Confirmed as a known,
   currently-open, unfixed upstream bug:
   [ernestp/AndroidUSBCamera#10](https://github.com/ernestp/AndroidUSBCamera/issues/10)
   (same crash signature, different trigger — repeated resolution
   switching there vs. a bad descriptor here). Not patchable from app code
   (prebuilt native `.so`).
   - **Confirmed from the library's actual source**
     (`CameraFragment.onAttachDev`): `getDefaultCamera()` returning `null`
     does **not** mean "open nothing" to the library — it falls through to
     an unconditional `requestPermission(device)` for *any* newly-attached
     UVC device. Only a non-null return with a matching VID/PID correctly
     gates out non-matching devices. This inverts the naive assumption
     that "no preference" is the safe default.
   - **Fix, 2026-09-30**: `UsbDeviceMonitor` now persists a "trusted"
     device by VID/PID (`trustedDevice()`/`markTrusted()`, SharedPreferences-
     backed, survives app restarts). `getDefaultCamera()` only ever returns
     the trusted device or the one explicitly picked this session via
     "Select Camera" — never an arbitrary first-found UVC device. Trust is
     also auto-learned the moment a device reaches `onCameraState(OPENED)`
     (a device that crashes or errors on open never reaches this, so it
     can never accidentally become trusted).
   - **Residual gap — closed, 2026-09-30**: the trust mechanism alone
     didn't cover the untrusted-bootstrap window (nothing trusted yet +
     incompatible device attached at that exact moment = still auto-opened
     via the library's null-means-anything fallback, confirmed by
     reproducing the crash again with a freshly-installed build and no
     prior trust data). Real fix: `UsbDeviceMonitor` now maintains a small,
     evidence-based denylist (`KNOWN_INCOMPATIBLE_DEVICES`) of specific
     VID/PID pairs confirmed to crash the library on open — currently just
     the Actions Micro dongle above. `isUvcCamera()` excludes these
     entirely, from every candidate list (auto-pick *and* the "Select
     Camera" picker) — never just a preference, since letting the user
     pick one would still crash the app. With the dongle excluded from
     candidacy, `targetDevice()`'s fallback chain
     (`selectedDevice ?: trustedDevice() ?: currentUvcDevice()`) safely
     resolves to the M13 even on a bootstrap run with both devices
     attached, since `currentUvcDevice()` no longer sees the dongle as an
     option at all — `getDefaultCamera()` returns the M13 directly instead
     of falling through to the library's dangerous null-fallback path.
     Confirmed on real hardware: M13 and the capture dongle attached
     simultaneously, fresh install (no trust data), M13 opens and streams
     correctly, dongle's own attach event is safely ignored (no crash,
     15+s observed stable), and the dongle doesn't appear in the picker.
     This is a targeted, evidence-based exclusion (only devices actually
     confirmed to crash the app), not a reversion to hardcoding "only the
     M13" — any other new/unknown UVC device is still auto-detected
     normally per Section 7's universal design.
   - **Superseded, 2026-09-30**: the dongle is listed in the picker again
     (the goal is to stream from either device when chosen); the denylist
     now only blocks *blind* auto-open. A 1360x768 request for the dongle
     was tried and failed the same way as 1280x720
     (`uvc_stream_start_bandwidth: fail`, then the mutex crash). Only those
     two resolutions were tried, and the cause is not established — the
     `ctrl_if.bEndpointAddress is null` line refers to the VideoControl
     interface, not the video streaming endpoint. Open next test: does the
     dongle stream in another UVC app on the same tablet?
   - **Trust bug fixed in code, 2026-12-03 (not yet verified on
     hardware)**: `selectDevice()` saved a device as trusted before it had
     opened, so a crashing device would be auto-opened on every later
     launch. Trust is now saved only in `onCameraState(OPENED)`, for the
     device that actually opened (`self.getUsbDevice()`). An existing
     install may still hold a bad saved choice in
     `shared_prefs/usb_trust.xml`, which needs clearing once.
     (Checked 2026-12-03: the saved choice on the tablet was the M13, so
     nothing needed clearing.)
   - **Capture card analysis, 2026-12-03**: its VideoStreaming interface
     has one altsetting with a bulk IN endpoint (512 bytes); the M13's is
     isochronous. From reading `libuvc/src/main/jni/libuvc/src/stream.c`
     on master (not yet reproduced with instrumentation): a single
     altsetting takes the bulk branch; if `libusb_submit_transfer` fails,
     the fail path leaves earlier transfers in flight, and
     `uvc_stream_close` then destroys `cb_mutex` and frees the stream, so a
     late callback locks a destroyed mutex. This matches the observed
     crash. Why the submit returns an I/O error is still unknown. The
     `ctrl_if.bEndpointAddress is null` line is expected here, since the
     control interface has no endpoint.
   - **Trust fix revised and verified for the crash case, 2026-12-03**:
     saving in `onCameraState(OPENED)` was not enough, because OPENED fires
     before streaming starts and the crashing card got saved. Trust is now
     saved only after the camera has stayed open for 8s. Verified: after a
     capture card crash nothing is saved. Not yet verified: the M13 being
     saved after a successful 8s open.
   - **Blind auto-open gap is still open**: with only the capture card
     attached, the library still requested permission for it, despite the
     denylist, because `getDefaultCamera()` returned null. The earlier
     "closed" note only holds when another candidate is attached.

10. **Capture card crash: root cause found and fixed, 2026-12-03**
    (supersedes the theories and workarounds in item 9). The card uses bulk
    video transfers of 3,110,400 bytes each; queuing all 10 failed on the
    7th with `errno=12` (ENOMEM). The library's failed-start path then
    destroyed a mutex that pending transfers still used, crashing the app.
    - Fix in `libuvc/.../src/stream.c`: bulk queues are capped at 12 MB
      total (4 transfers for this card); a failed start now runs
      `uvc_stream_stop` to drain pending transfers; `uvc_stream_close`
      leaks the stream rather than free it with transfers outstanding; the
      failing submit is logged.
    - The auto-open denylist and the 1360x768 override were removed.
    - Verified on hardware with the capture card alone: it streams (shows
      the card's "No Signal" screen, no HDMI source connected), across two
      launches, one running 90s. **Not yet verified:** the M13 on this
      build, both devices together, switching between them, capture from the
      card, and a real HDMI source.
    - **Build:** `libuvc` is built from a clone of
      `ernestp/AndroidUSBCamera` tag 3.6.0 at `../../AndroidUSBCamera`
      (outside this folder, since ndk-build fails on spaces in paths):
      run `gradle -p <clone> :libuvc:assembleRelease` with Gradle 8.13,
      then build the app. NDK 28.1.13356709 is required (27.0.12077973 was
      also auto-installed). The change is saved in
      `patches/libuvc-bulk-streaming.patch`.
    - ~~Known gap: UI could show "streaming" with no video~~ closed by item
      12. The M13 was also confirmed streaming on this library build.

11. **Full screen view added, 2026-12-03** (`ui/MainActivity.kt`): a
    "Full Screen" button hides the system bars, toolbar and Capture button.
    Tapping shows Freeze / Capture / Exit Full Screen for 4s; Back also
    exits. Zoom resets on entering and leaving. Verified on hardware with
    the capture card: enter, overlay, exit by button and by Back, with no
    camera reopen. Not yet tried: pinch zoom, freeze and capture while in
    full screen.

12. **Resolution menu added, 2026-12-03.** The toolbar button shows the
    current size and lists what the open camera reports (no app-side cap).
    - Default is the largest MJPEG size in the camera's USB descriptors
      (`camera/UsbVideoModes.kt`), read before the first open. A pick is
      remembered per VID/PID (`camera/ResolutionStore.kt`), saved only after
      8s of real video.
    - "Streaming" is now reported only while frames arrive; otherwise "no
      video" (`SourceState.NoVideo`). Camera trust uses the same proof.
    - Freeze grabs at video resolution, not view size.
    - **Capture card lost video after restarts.** Leftover data from the old
      stream could look like a payload header with the error bit set, and
      `libuvc` answered with a clear-halt in the middle of the new stream; it
      also sent several while cancelling. Now exactly one is sent, after all
      transfers are drained (as Linux uvcvideo does). In `stream.c`, in the
      same patch file as item 10. Before: video lost within 9 switches in
      all four runs. After: runs of 12 and 6 switches kept video
      throughout.
    - Seen while broken: a snapshot taken with no new frames saved a stale
      frame from the previous size as garbage. Capture is now refused unless
      frames are flowing.
    - 4:3 sizes on the card squeeze a 16:9 HDMI picture (card behaviour).
    - M13 verified 2026-12-04: defaults to 1920x1080; six switches across
      all four sizes each left a moving picture; 1920x1080 snapshot clean.

13. **Frozen/black picture after unplugging, fixed 2026-12-04.** On detach,
    `libausbc`'s `CameraFragment` drops the camera without closing it, so
    its preview thread keeps the screen surface. The next camera's frames
    arrived (status "streaming") but every draw failed
    (`BufferQueueProducer ... already connected`). Likely also the old
    black screen on reconnect in item 8. `UvcPreviewFragment` now tracks
    cameras via `generateCamera` and closes them on
    `ACTION_USB_DEVICE_DETACHED`.
    - Verified without restarting the app: M13 -> card, card -> M13, and
      M13 -> same M13 all came up live at 1920x1080, no draw errors.
    - **Memory leak on M13 unplug, fixed 2026-12-04.** Each unplug took the
      item 10 "transfers still pending, leaking stream" path and kept about
      32 MB (two 16 MiB frame buffers): `uvc_stream_stop` returned early
      because a failed transfer had already cleared `running`, so nothing
      waited for the other transfers. In `stream.c`, stop now returns early
      only when no transfers are pending. After the replug test: no leak
      messages, 71.7 MB native allocated against 70.7 MB fresh.

14. **Replugged camera sometimes ignored, fixed 2026-12-04.** If Android had
    already granted permission when `USBMonitor` received the attach
    broadcast (a race), it skipped `onAttach` and went straight to connect.
    `CameraFragment` then had no camera object and ignored it, so nothing
    opened until the camera was picked from "Select Camera". That manual pick
    requested permission twice and one of the overlapping opens failed
    (`open failed:result=-99`) before a retry 8s later succeeded.
    `USBMonitor` now always reports the attach
    (`patches/libuvc-replug-attach.patch`). Verified on hardware: five M13
    replugs in one run each opened at 1920x1080 about 0.5s after the attach,
    no open failures or leak messages; afterwards the picture was live, with
    69.7 MB native allocated and 36 threads (70.7 MB and 36 fresh).

## 12. Suggested Build Order

1. ~~USB detection + permission flow + raw preview render~~ — **done,
   confirmed on real hardware ("Tab A6 Kids"-branded Blackview tablet,
   Android 15 — see Section 11 item 3) 2026-09-08**, including reconnect
   recovery (Section 11 item 8) and a manual device-picker fallback.
2. ~~Snapshot capture~~ (gallery view dropped, see Section 6) — **done,
   confirmed on real hardware 2026-09-08**. Capture via
   `CameraFragment.captureImage()` + `ICaptureCallBack` (confirmed
   signatures: `onBegin()`, `onError(error: String?)`,
   `onComplete(path: String?)`) writing to a temp cache file, then
   hand-rolled MediaStore insertion in `storage/MicroscopeStorage.kt` (not
   the library's own `MediaStoreUtils.saveMediaStore()` helper — that one
   doesn't expose control over the target relative path, and Section 9's
   exact naming convention needed that control). A small confirmation
   dialog (path + filename) replaces the originally-planned in-app gallery
   — cut as redundant with the system Gallery/Photos app, which already
   shows everything under `Pictures/MicroscopeViewer/` via MediaStore.
3. ~~Freeze frame + pinch zoom/pan~~ — **done, confirmed on real hardware
   2026-09-08**. Freeze is UI-level only: grabs a static `Bitmap` via
   `AspectRatioTextureView.bitmap` (it extends `TextureView`) and overlays
   it on the still-live preview, rather than pausing the actual UVC stream
   — no confirmed library API for that, and touching the open/close
   lifecycle risked reintroducing the Section 11 item 8 fragility. Capture
   while frozen saves that overlaid Bitmap directly (WYSIWYG — via a new
   `MicroscopeStorage.insertCapture(Bitmap, ...)` overload) rather than a
   fresh live frame, so what's on screen matches what gets saved. Pinch
   zoom/pan uses `detectTransformGestures` + `graphicsLayer` on a `Box`
   wrapping the `AndroidFragment`; confirmed the embedded native
   `TextureView` doesn't swallow the gesture (a real risk flagged going
   in). One bug found and fixed: pan offset needs clamping relative to
   current scale (max pan shrinks to 0 as scale→1) — without it, zooming
   out after panning left the content stuck off-center instead of
   re-centering.
4. ~~Exposure/brightness controls~~ — **resolved as not applicable,
   2026-09-08**: see Section 11 item 1. Confirmed non-functional on the
   M13; UI removed, plumbing kept for a possible future camera. Skip
   straight to step 5.
5. Video recording — **built 2026-12-04, tested on the capture card and
   the M13.**
   Record button (toolbar row and full screen) using `libausbc`'s H.264
   `captureVideoStart()`; silent MP4 (`AudioSource.NONE`) written to cache,
   then copied to `Pictures/MicroscopeViewer/<date>/<start time>.mp4`.
   Resolution and camera pickers are disabled while recording. Snapshots
   during recording are taken from the `TextureView`, because the library's
   encoder rewrites the shared NV21 buffers in place.
   - Verified: 1920×1080 H.264 files decode without errors, colors match a
     snapshot; snapshot while recording; repeated recordings; record and
     stop in full screen.
   - Leaving the app mid-recording first kept recording in the background.
     Fixed with `onStop()` in `UvcPreviewFragment`; verified twice with
     Home (file saved while in background, dialog shown on return).
   - The preview was choppy: on the bench tablet about 13 fps (capture
     card) and 18 fps (M13) at 1920×1080. Timers on the M13 (30 fps source)
     showed one thread spending 27 ms decoding MJPEG and 28 ms in scalar
     colour conversion per frame. Fixed 2026-12-06 with NEON converters and
     drawing straight into the window
     (`patches/libuvc-preview-performance.patch`; converters compared byte
     for byte with the C loops on the tablet). M13: 30 fps preview at all
     four resolutions, about 27 fps recorded at 1920×1080 (was 17). Capture
     card: about 25 fps preview (was 13) and 23 fps recorded (was 12) at
     1920×1080, and about 50 fps preview at lower resolutions (720p was 26);
     all ten resolutions correct.
   - Recorded video looks slightly more saturated than a snapshot of the
     same scene (the camera's full-range colour is probably read as limited
     range). Not changed.
   - M13, 2026-12-06: a 9.5 minute 1920×1080 recording (277 MB, about
     17 fps, no gaps over 0.5 s, no decode errors) was ended by unplugging
     the camera. The file was saved, no temp file was left, and the preview
     came back after replugging.
   - Not yet tested: unplugging the capture card mid-recording.
6. Session/project organization + overlays — **covered by the settings
   screen** (session folder, file name prefix, crosshair and grids).
7. Reconnect handling, settings screen, polish. Settings screen **built
   2026-12-06, tested on the capture card and the M13.**
   - View: theme (follow tablet, light, dark); overlay (off, crosshair, 3×3,
     fine grid) in four colors, on screen only; mirror and upside down, which
     apply to the picture, photos and videos (the NV21 frame is flipped in
     place before the encoder reads it); start in full screen. 90° rotation
     is not offered.
   - Grid coordinates (asked for 2026-12-06): off, letters across with
     numbers down, or the reverse. The grids fill the picture exactly (fine
     grid: 8 rows; 14 columns at 16:9, 10 at 4:3). A grid with coordinates
     follows pinch zoom, its labels staying at the visible edges; without
     them it sits still on the screen. Zoom following was checked with a
     temporary fixed zoom, not by pinching.
   - Fixed alongside: a zoomed picture spread over the top bar and hid the
     buttons (the preview area is now clipped).
   - Saving: session folder name and file name prefix, with autocorrect off
     (the keyboard turned "M13 test" into "M13 testi").
   - Camera: default resolution (replaces per-camera picks); camera to open
     first. Only one camera could be plugged in during testing, so choosing
     between two is untested; with the first-choice camera unplugged, the
     other one opens as usual.
   - Recording: Small, Standard, High scale the library's bit rate (set by
     reflection on `mVideoProcess`; the app isn't minified). At 1920×1080 on
     a still scene: about 31, 44 and 68 MB per minute on the capture card and
     32, 47 and 71 on the M13. Android enforces a minimum bit rate, so Small
     asks for 3.3 Mbps and gets 4.7.
   - Capture: dialog or brief message after saving; volume up takes a photo,
     volume down starts and stops recording.
   - The screen is a layer in the main window, not a Compose `Dialog`: a
     full-screen dialog's content doesn't shrink for the keyboard, which
     covered the text fields. The activity uses `adjustResize`.
   - Seen once: the first launch after installing an update (which kills the
     app mid-stream) showed no video from the capture card; restarting the
     app fixed it.

8. **Releases and polish (2026-12-06).** v0.2.0 (recording, settings, speed
   fix) and v0.2.1 are published, both debug-signed with the same key so each
   installs over the last. v0.2.1 adds the launcher icon (adaptive, with a
   themed monochrome layer; source art in `art/logo.png`), renames the app to
   "Microscope Cam Viewer" (the picture folder is still `MicroscopeViewer`),
   and shows "disconnected" when the app starts with nothing plugged in. The
   permission watchdog also acts on `Disconnected`, so a camera plugged in
   later is still opened. Tested on the capture card with the exact APK
   (no camera at launch, then plug in, photo, recording); not on the M13.
   A Play Store release would need a release signing key, a newer target SDK
   and a privacy policy, and users on debug-signed builds would have to
   uninstall first.
