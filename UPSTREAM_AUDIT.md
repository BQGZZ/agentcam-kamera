# Upstream Provenance & Clean-Room Compliance Audit (`UPSTREAM_AUDIT.md`)

- **Project**: Kamera (`fam.agentcam.kamera`)
- **Upstream Base**: `bjzhou/PhotonCamera` @ commit `645f2f8` (Apache-2.0)
- **Fork Policy**: One-time clean-room fork (Milestone 0A), followed by 4-cut modular decoupling (Milestone 0B) and manual cherry-picking of clean upstream Camera2/driver patches only.

## 1. Non-Compliant / Out-of-Scope Components Removed

| Category | Removed Paths / Artifacts | Reason |
| --- | --- | --- |
| **GPL / Copyleft Native & Kotlin** | `cpp/spektrafilm/`, `cpp/LibRaw/`, `raw/RcdDemosaicAlgorithm.kt`, `raw/AgXToneAlgorithm.kt`, `Darktable*`, `Spektrafilm*` | GPL-3.0 / LGPL-2.1 / CDDL incompatible with Apache-2.0 clean-room baseline |
| **CC BY-SA 4.0 Spectral Film Data** | `cpp/fotufilm/`, `Fotufilm*`, `assets/films.json` | ShareAlike copyleft incompatibility & unused remote catalog |
| **Reverse-Engineered Closed-Source Binaries & Shaders** | `cpp/mgc_denoise_static/`, `cpp/mgc_eis_reconstruction*`, `cpp/mgc_strength_map_scaler.cpp`, `cpp/dng_hdrnet_pgtm_jni.cpp`, `cpp/sony_lens_correction.*`, `mgc/`, `Mgc*`, `GlesMgc*`, `assets/portrait_matte/` (extracted from `libgcastartup.so`), `OglBokeh*`/`BokehShaders*`/`LensBlur*` (`libLrAndroid.so`), `lut/FilmGrainShaders.kt`, `lut/ClarityShaders.kt` (`phocus_glsl`), `assets/noise_profiles/GC02M1_LMIPRO.c` (`libagc.so` ELF VA dump), `test/resources/noise_profiles/agc96_*.csv` | Closed-source reverse-engineered capsules, shaders, weights, and calibration tables |
| **Proprietary Vendor Color Assets & Fonts** | `assets/hncs/`, `assets/canon/`, `assets/lumix/`, `assets/leica/`, `assets/oppo_master/`, `assets/dcp/`, `assets/profiles/`, `assets/frames/`, `assets/fonts/DS-DIGIB.TTF` | Proprietary vendor ICC/DCP/XMP profiles and non-Apache freeware fonts |
| **Telemetry, Billing & Play Services** | Tencent Bugly, Google Play Billing (`billing/`), Google Play Asset Delivery / GMS / WorkManager transitives from LiteRT, `app/src/google/`, `app/src/default/`, `samsung`/`meitu` spoofed flavors, `app/debug.keystore` | Zero telemetry, zero VIP paywalls, zero proprietary Play Services, zero package spoofing |
| **Forbidden Permissions & Flows** | `phantom/`, `screencapture/`, `video/` (Media3 removed), `livephoto/`, `send/`, `frame/`, `REQUEST_INSTALL_PACKAGES`, `MANAGE_EXTERNAL_STORAGE`, `READ_MEDIA_*`, `RECORD_AUDIO`, `SYSTEM_ALERT_WINDOW`, `FOREGROUND_SERVICE_MEDIA_PROJECTION`, `FOREGROUND_SERVICE_DATA_SYNC`, `RECEIVE_BOOT_COMPLETED` | Single mandatory runtime permission (`CAMERA`); V1 photo-only baseline |
| **Non-Commercial ML Models** | `APPLE_DEPTH_PRO_2` (AMLR license) | Restricted to permissive Apache-2.0 / MIT on-device models (e.g. BlazeFace, Depth-Anything-3-Small) |
| **Legacy Monolith Shells** | `gallery/db/` (v57 Room), `GalleryManager.kt` (7.3K), `CameraViewModel.kt` (6.8K), `GalleryViewModel.kt` (5.8K), `SettingsScreen.kt` (7.3K), `RawDemosaicProcessor.kt` (8.6K), `LutRenderer.kt` (4.6K), `ui/camera/m3/` | Replaced with focused Milestone 0A clean-room implementations |

## 2. Permissive Components Retained

- **Android Camera2 Hardware Layer** (`Apache-2.0`): `Camera2Controller`, `CameraDiscovery`, `CameraWhiteBalanceCalibration`, `RawColorCalibrationPolicy`, `DngSdkColorSpec`, `Raw10FullReadout`, `RawWhiteLevelCorrection`, `ForwardMatrixPolicy`
- **Native Libraries**:
  - `app/src/main/cpp/dcp/dng_sdk` (**Adobe DNG SDK License**, `LicenseRef-Adobe-DNG-SDK`) — standard DNG decode & color spec
  - `app/src/main/cpp/libjpeg-turbo` (**BSD-3-Clause / IJG / Zlib**) — SIMD JPEG codec
  - `app/src/main/cpp/libultrahdr` (**Apache-2.0**) — Ultra HDR gainmap support
  - Clean JNI utilities (`native-lib.cpp`, `yuv_processor.cpp`, `direct_buffer_allocator.cpp`, `direct_buffer_pixel_packer.cpp`, `gles_pixel_buffer_transfer.cpp`, `dng_lossless_jpeg_encoder.cpp`, `raw_signal_stats_jni.cpp` `validateGainsNative` only)
- **On-Device ML Runtime & Assets** (`Apache-2.0`): LiteRT (`litert:2.3.2` with Play/GMS/WorkManager excluded), `assets/blaze_face_full_range.tflite`, clean `.plut` LUT presets (`assets/luts/`), shutter audio cues.

## 3. Clean-Room Additions (Milestone 0A)

- `OfflineGateInterceptor` (default-deny 0-byte outbound network fuse)
- `PbrNeutralToneShader` (Khronos PBR Neutral Apache-2.0 tone mapper)
- `RawDemosaicProcessor` (Adobe DNG SDK JNI + PBR Neutral sRGB developer)
- `ScopedMediaCaptureStore` (zero-permission `MediaStore IS_PENDING` atomic JPG+DNG writer + stacked Studio query)
- `SettingsSchema` (V4 Dual-Layer Settings + DataStore repository + 5 offline presets)
- `KameraGlViewfinder` (zero-copy GLES 3.0 OES preview + 3D LUT + `LiveColorPipelineHook` uniform slots)
- `KameraViewModel`, `CameraScreen`, `SettingsScreen`, `StudioGalleryScreen`, `MainActivity`
- `REUSE.toml` SPDX baseline + automated CI compliance gate

## 4. Verification Summary

- `./gradlew :app:assembleDebug` -> **BUILD SUCCESSFUL** (`fam.agentcam.kamera.debug`)
- `./gradlew :app:testDebugUnitTest` -> **131/131 PASSED** (0 failed, 0 skipped)
- `aapt2 dump permissions` -> Verified single mandatory runtime permission (`CAMERA`), optional GPS, zero Play/GMS/WorkManager/storage/audio/overlay/install permissions
- `llvm-readelf -l libmy-native-lib.so` -> Verified **16KB (`0x4000`) ELF LOAD alignment** across all 4 `LOAD` segments
- `app/src/main/assets` -> Reduced from **~68 MB to 6.6 MB** (90.3% reduction); `libmy-native-lib.so` = **3.8 MB**
