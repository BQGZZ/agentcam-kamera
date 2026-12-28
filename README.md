<!-- SPDX-FileCopyrightText: 2026 AgentKamera Contributors -->
<!-- SPDX-License-Identifier: Apache-2.0 -->

# Kamera (`fam.agentcam.kamera`)

[![Kamera CI](https://github.com/BQGZZ/agentcam-kamera/actions/workflows/android-build.yml/badge.svg)](https://github.com/BQGZZ/agentcam-kamera/actions/workflows/android-build.yml)

An open-source, offline-first, Apache-2.0 Android Agent Camera engineered for transparent optical capture, atomic dual DNG+JPG storage, and controllable AI-assisted photography.

## Current Baseline: 0.2.3-alpha (Verified Green)

- **Version / Commit**: `0.2.3-alpha` (`versionCode = 5`, `main@f3e9468`)
- **Evolution**: `0.2.0` multi-module decoupling (`:core-*` / `:feature-*`) -> `0.2.1` C++ RAW dewarp/optical-fix/denoise pipeline & Lab diagnostics -> `0.2.2` full P0/P1/P2 audit remediation (Release R8 safety, `qDNGThreadSafe=1`, foreground persist hardening, staging recovery, hygiene cleanup) -> `0.2.3` `androidTest` CI gate (`ENG-01/02`), hardware capability JSON probe (`GAP-06`), multi-frame staging guard (`ALG-02`), external OSS license verification, plus `0.3.0` pure-Kotlin reference & JVM unit tests (`ALG-04` highlight reconstruction, `ALG-01` HDR+ Lite config / Bayer tile planner / Wiener merge reference)
- **Package ID**: `fam.agentcam.kamera` (Debug: `fam.agentcam.kamera.debug`)
- **Min / Target SDK**: Android 11 (API 30) — Android 16 (API 36), `arm64-v8a` with **16KB ELF page-size alignment** (`-Wl,-z,max-page-size=16384`)
- **License**: Apache-2.0 (see [`LICENSE`](LICENSE), [`REUSE.toml`](REUSE.toml), and [`UPSTREAM_AUDIT.md`](UPSTREAM_AUDIT.md))
- **Permissions**: Single mandatory runtime permission (`CAMERA`), optional GPS (`ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION` only if toggled), zero storage/media/overlay/audio/projection/install permissions.
- **Offline Hard Fuse**: Default 0-byte outbound network gate (`OfflineGateInterceptor`) across all HTTP clients.
- **RAW Pipeline**: Standard Camera2 `DngCreator` + **Adobe DNG SDK** + **Khronos PBR Neutral** (Apache-2.0) tone mapper + zero-copy GLES 3.0 3D LUT viewfinder.
- **Storage**: Atomic Scoped Storage (`MediaStore` `IS_PENDING=1 -> 0`) dual JPG+DNG capture with stacked Studio cards and `ACTION_SEND` intake.
- **UI**: Decoupled two-layer viewfinder (Snap / Director + quick 3-toggle drawer), V4 Dual-Layer Settings (Normal 5-preset library + 5 switches / Pro 5 orthogonal sections), and hardware key bindings (including two-stage shutter `KEYCODE_FOCUS` / `KEYCODE_CAMERA`).

## Architecture, Roadmap & Collaboration

- [`ARCHITECTURE.md`](ARCHITECTURE.md) — 4-layer system architecture diagrams, 8-module dependency graph, preview/capture data flows, and evolution paths across all 8 camera technical domains (`0.2.2` -> `0.5+`).
- [`ROADMAP.md`](ROADMAP.md) — Full issue ledger (`ALG-01`~`13`, `GAP-01`~`06`, `ENG-01`~`04`), Apache-2.0 compliant paper/open-source matrix, Snap/Director tiered pipeline, Snapdragon 8 Elite acceleration mapping, and staged roadmap (`0.2.3-alpha` -> `0.5+`).
- [`AGENTS.md`](AGENTS.md) — Dual-agent collaboration rules (Antigravity x Kimi Claw), branch naming, Apache-2.0 compliance gates, and PR DoD.
- [`UPSTREAM_AUDIT.md`](UPSTREAM_AUDIT.md) — Upstream clean-room audit record and retained permissive components.

## Build & Test

Requires JDK 21, Android SDK (API 36), Build-Tools `36.0.0`, NDK `29.0.14206865`, and CMake `3.22.1`.

```bash
./gradlew testDebugUnitTest :app:compileDebugAndroidTestKotlin :app:assembleDebug :app:assembleRelease --no-daemon
```
