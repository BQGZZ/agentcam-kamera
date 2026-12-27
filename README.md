# Kamera (`fam.agentcam.kamera`)

An open-source, offline-first, Apache-2.0 Android Agent Camera engineered for transparent optical capture, atomic dual DNG+JPG storage, and controllable AI-assisted photography.

## Milestone 0A Baseline (Verified Green)

- **Package ID**: `fam.agentcam.kamera` (Debug: `fam.agentcam.kamera.debug`)
- **Min / Target SDK**: Android 11 (API 30) — Android 16 (API 36), `arm64-v8a` with **16KB ELF page-size alignment** (`-Wl,-z,max-page-size=16384`)
- **License**: Apache-2.0 (see [`LICENSE`](LICENSE), [`REUSE.toml`](REUSE.toml), and [`UPSTREAM_AUDIT.md`](UPSTREAM_AUDIT.md))
- **Permissions**: Single mandatory runtime permission (`CAMERA`), optional GPS (`ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION` only if toggled), zero storage/media/overlay/audio/projection/install permissions.
- **Offline Hard Fuse**: Default 0-byte outbound network gate (`OfflineGateInterceptor`) across all HTTP clients.
- **RAW Pipeline**: Standard Camera2 `DngCreator` + **Adobe DNG SDK** + **Khronos PBR Neutral** (Apache-2.0) tone mapper + zero-copy GLES 3.0 3D LUT viewfinder.
- **Storage**: Atomic Scoped Storage (`MediaStore` `IS_PENDING=1 -> 0`) dual JPG+DNG capture with stacked Studio cards and `ACTION_SEND` intake.
- **UI**: Decoupled two-layer viewfinder (Snap / Director + quick 3-toggle drawer), V4 Dual-Layer Settings (Normal 5-preset library + 5 switches / Pro 5 orthogonal sections), and hardware key bindings (including two-stage shutter `KEYCODE_FOCUS` / `KEYCODE_CAMERA`).

## Build & Test

Requires JDK 21, Android SDK (API 36), Build-Tools `36.0.0`, NDK `29.0.14206865`, and CMake `3.22.1`.

```bash
./gradlew :app:assembleDebug :app:testDebugUnitTest --no-daemon
```
