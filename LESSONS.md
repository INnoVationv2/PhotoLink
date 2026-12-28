# Lessons from Development & Reviews

Read this file before changing code. Each entry records a real defect or near-miss, the general rule that prevents the entire class of bug, and the evidence.

---

## Concurrency & Streaming

**Subscribe to hot `SharedFlow(replay = 0)` streams *before* starting the producer socket or issuing client I/O.**
- **Evidence**: In `WifiFtpSource.start()`, calling `ftpServer.start()` before launching `ftpServer.receivedPhotos.collect` left a window where an immediate camera upload could emit before the collector subscribed; in `SonyLinkCoreTest`, scheduling `async { server.receivedPhotos.first() }` on single-threaded `runBlocking` without awaiting `onSubscription` caused the blocking FTP test client to finish `STOR` before collection started.
- **Fix**: Start collectors (and await `onSubscription` in tests) prior to opening server sockets.
- **Seen**: 1× (2026-12-28).

**Serialize all Android `MtpDevice` USB operations behind a single `Mutex`.**
- **Evidence**: Android's native `MtpDevice` shares one USB bulk endpoint per session; overlapping a `1.5s` foreground `getObjectHandles`/`getThumbnail` poll with a multi-megabyte `importFile` original download corrupts PTP transaction IDs and stalls the USB handle.
- **Fix**: All `MtpDevice` calls in `UsbMtpSource` execute inside `usbMutex.withLock`.
- **Seen**: 1× (2026-12-28).

**Never discover incoming wireless photos by polling a directory on a timer.**
- **Evidence**: A 10–15 MB A7C II JPEG takes ~0.8–1.2s over Wi-Fi; a 1.5s folder scanner will inevitably open half-written files (corrupted gray lower half + broken EXIF).
- **Fix**: Stream uploads to `.part` temp files, `fsync` + atomic `renameTo` on `STOR` completion, and emit completion events directly from `EmbeddedFtpServer`.
- **Seen**: 1× (2026-12-28).

---

## Android Permissions & Lint

**Always declare and request `ACCESS_COARSE_LOCATION` alongside `ACCESS_FINE_LOCATION` for API <= 32.**
- **Evidence**: Android Lint (`CoarseFineLocation`) flagged `AndroidManifest.xml` where only `ACCESS_FINE_LOCATION` (`maxSdkVersion="32"`) was declared for legacy Wi-Fi Direct group creation. On Android 12 (API 31–32), requesting `ACCESS_FINE_LOCATION` alone causes the OS to ignore the permission prompt entirely.
- **Fix**: Pair `ACCESS_FINE_LOCATION` and `ACCESS_COARSE_LOCATION` in both `AndroidManifest.xml` and runtime permission requests (`MainActivity`).
- **Seen**: 1× (2026-12-28).

---

## UI & Form Factors

**Apply horizontal `safeDrawing` / `displayCutout` insets to all top and bottom bars, not just vertical `statusBars` / `navigationBars`.**
- **Evidence**: Camera photos are predominantly `3:2` landscape; rotating an Android phone to landscape moves the front camera punch-hole and 3-button navigation bar to the left/right edges, obscuring top-left Back buttons and trailing status controls if only vertical insets are applied.
- **Fix**: Pair vertical bar insets with `WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)`.
- **Seen**: 1× (2026-12-28).
