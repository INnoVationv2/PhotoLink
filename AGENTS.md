# AGENTS.md — SonyLink Development & Agent Handbook

## Project Overview

**SonyLink** is a minimalist, high-speed **Android** photo-viewing companion for the **Sony A7C II (`ILCE-7CM2`)**, built with **Kotlin + Jetpack Compose** (`minSdk = 29`, `targetSdk = 35`).
Its visual identity and engineering discipline are adapted from **Readest** (Dark Slate palette, Adwaita-inspired flat `1dp` hairline hierarchy, strict scope minimalism, and test-first verification).

## Common Commands

```bash
# Run unit tests (JVM + live socket FTP integration tests)
./gradlew testDebugUnitTest --console=plain

# Run Android Lint static analysis
./gradlew lintDebug --console=plain

# Build installable Debug APK
./gradlew assembleDebug --console=plain

# Build R8-shrunk Release APK (signed with debug key for personal device install)
./gradlew assembleRelease --console=plain

# Full pre-delivery verification gate (required before marking any task complete)
./gradlew lintDebug testDebugUnitTest assembleDebug --console=plain

# Install onto connected Android phone
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## Source Layout

| Directory | Purpose |
| :--- | :--- |
| `app/src/main/java/com/sonylink/core/model/` | Domain models (`PhotoItem`, `ExifInfo`, `ConnectionState`, `PhotoFingerprint`) |
| `app/src/main/java/com/sonylink/core/settings/` | User-configurable runtime options (`AppSettings`, `SettingsRepository`) |
| `app/src/main/java/com/sonylink/core/source/` | `CameraSource` abstraction & `ConnectionCoordinator` (single-camera mutual exclusion + power lifecycle) |
| `app/src/main/java/com/sonylink/data/usb/` | `UsbMtpSource` — wired USB-C MTP reader with `Mutex`-serialized transactions |
| `app/src/main/java/com/sonylink/data/ftp/` | `WifiDirectHotspotManager` (`192.168.49.1`) + `EmbeddedFtpServer` (`PASV`/`EPSV` atomic upload) + `WifiFtpSource` |
| `app/src/main/java/com/sonylink/data/cache/` | `CacheQuotaManager` — isolated `favorites/` vs `session_cache/` (2 GB rolling quota) |
| `app/src/main/java/com/sonylink/data/local/` | Room database (`FavoriteDao`, `CachedPhotoDao`), `PhotoRepository`, `GallerySaver` |
| `app/src/main/java/com/sonylink/data/exif/` | `ExifParser` — focal length, aperture, shutter, ISO, dimensions, ICC color space |
| `app/src/main/java/com/sonylink/service/` | `ConnectionKeepAliveService` — compliant `ForegroundService` active ONLY while connected |
| `app/src/main/java/com/sonylink/ui/theme/` | `SlateTheme` & `SlateModifiers` — Readest Dark Slate tokens and ripple-free primitives |
| `app/src/main/java/com/sonylink/ui/album/` | Album & Favorites grid screen, BoxedList setup sheet |
| `app/src/main/java/com/sonylink/ui/viewer/` | `PhotoViewerScreen` & `TiledHighResImage` (`BitmapRegionDecoder` 33MP tile zoom + wide color gamut) |
| `app/src/test/java/com/sonylink/` | JUnit unit & protocol integration tests |

## Agent Workspace & Rules

Project rules live under `.agents/rules/` and companion root docs:

- [LESSONS.md](LESSONS.md) — Read **before** modifying code: post-mortems of real bugs and the rule that prevents them.
- [DESIGN.md](DESIGN.md) — Readest Dark Slate UI/UX design system, surface tiers, action vocabulary, safe-area insets, and anti-patterns.
- [.agents/rules/test-first.md](.agents/rules/test-first.md) — Failing test first for bug fixes and matcher/protocol changes.
- [.agents/rules/verification.md](.agents/rules/verification.md) — Mandatory Gradle checks before completion.
- [.agents/rules/acceptance.md](.agents/rules/acceptance.md) — One goal per change, fix the class not the sample, honest hardware verification reporting.

## Implementation Scope (Minimalism Rule)

For every coding task, write the **minimum code** that solves the requested problem:

- **Do not add features beyond what was asked.** SonyLink is strictly an album viewer — never add remote shooting, live view, histograms, cloud sync, telemetry, or user accounts unless explicitly requested.
- **Do not add abstractions for single-use code.** Only maintain explicit extension seams (`CameraSource` for v1 `UsbMtpSource` / `WifiFtpSource` and v2 `SshPtpIpSource`).
- **Do not add configurability unless requested.** Sensible defaults beat settings sprawl.
- **Before finishing, ask:** *"Would a senior engineer say this is overcomplicated?"* If yes, simplify.

## Core Architectural Invariants

1. **Single-Camera Mutual Exclusion**: Once `USB_MTP` connects, immediately stop `EmbeddedFtpServer` and remove the Wi-Fi Direct hotspot group. Once `WIFI_FTP` connects, suppress automatic USB device probing until wireless disconnects.
2. **Compliant Power Lifecycle (No Black-Magic Keep-Alive)**:
   - Run the `1.5s` incremental polling loop **only** while the app is visible in the foreground.
   - Run `ConnectionKeepAliveService` **only** while actively connected; stop immediately on disconnect or after 3 minutes of camera-off idle in background.
   - Never scan BLE/Wi-Fi in the background when disconnected.
3. **JPEG-Only & Atomic Writes**: Filter out `.ARW` RAW, video, and `._*` AppleDouble files everywhere. Stream incoming files to `.part` first and atomically rename before emitting to UI.
4. **Dual-Zone Storage Safety**: `favorites/` must never be touched by automatic quota eviction or one-tap cache cleanup.

## Commit Hygiene & Attribution

- Keep each commit focused on **one goal** (do not bundle unrelated refactors, UI tweaks, and dependency bumps).
- Never commit `local.properties`, keystores, device serials, or personal network data.
- When committing changes written with an AI coding agent, end the commit message with:
  `Co-Authored-By: <agent> (<model>) <email>`
