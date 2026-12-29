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

**Key viewer state (`baseImage`, `scale`, `offset`, `pointerInput`) on stable `photoId`, never on mutable `imagePath`.**
- **Evidence**: When USB MTP upgrades a photo from its `160×120` thumbnail to the full 33MP JPEG, `imagePath` changes from `thumbs/<id>.jpg` to `originals/<id>_DSCxxxx.JPG`. Keying `remember`/`DisposableEffect`/`pointerInput` on `imagePath` clears the displayed bitmap (black flash), resets zoom/pan, and cancels active touch gestures mid-drag.
- **Fix**: Key state and gesture modifiers on `photoId`, keep the previous `baseImage` displayed until the new overview finishes decoding off the main thread, and pass latest callbacks through `rememberUpdatedState`.
- **Seen**: 1× (2026-12-29).

**Validate JPEG SOI/EOI markers, write thumbnails atomically, and version Coil cache keys by `(id, name, length, lastModified)`.**
- **Evidence**: Unplugging a USB cable mid-scan left an empty/truncated thumbnail file in `thumbs/` and caused Coil to keep rendering a gray box even after replugging and viewing the full original until the app restarted.
- **Fix**: Reject truncated/0-byte thumbnail buffers with `CacheQuotaManager.isValidJpegBytes`/`isValidJpegFile`, write thumbnails via `.part` + `fsync` + atomic rename, self-heal invalid thumbnails during `syncIncremental()` and `downloadOriginal()`, fall back to valid `originalPath`, and include file length/timestamp in Coil's memory/disk cache keys.
- **Seen**: 1× (2026-12-29).

**Always add an explicit Room `Migration` when introducing a new table instead of relying on `fallbackToDestructiveMigration()`.**
- **Evidence**: Bumping `SonyLinkDatabase` from v1 to v2 to add `deleted_photos` without `MIGRATION_1_2` would drop and recreate the database on APK upgrade, wiping all saved `favorites`.
- **Fix**: Register `MIGRATION_1_2` creating `deleted_photos` cleanly with `addMigrations(MIGRATION_1_2)`.
- **Seen**: 1× (2026-12-29).
