<!-- SPDX-FileCopyrightText: 2026 AgentKamera Contributors -->
<!-- SPDX-License-Identifier: Apache-2.0 -->

# Kamera 整体系统架构与相机技术演进蓝图

本文档从工程架构与计算摄影两大维度，完整描述 **Kamera**（`fam.agentcam.kamera`，当前基线 `0.2.3-alpha` / `versionCode 5` / `main@bc0a4f61`；历史问题起点溯源 `0.2.2-alpha` / `2c74448`）的系统结构、实时预览与拍照出片双链路数据流、8 大核心相机技术域的底层原理与代码落点，以及从 `0.2.3-alpha` 到 `0.5+` 的清晰迭代路径。

- 配合文档：[`AGENT_CHARTER.md`](AGENT_CHARTER.md)（**托管最高纲领、名词口径、拍摄档位与优先级最高契约**）、[`ROADMAP.md`](ROADMAP.md)（问题总账、开源合规矩阵与里程碑验收标准）、[`AGENTS.md`](AGENTS.md)（双 Agent 协作规范）、[`UPSTREAM_AUDIT.md`](UPSTREAM_AUDIT.md)（上游净室审计）。
- 约定：标注 `⚠️` 的条目代表尚未在目标真机 **Nubia Z70 Ultra（SM8750 / Adreno 830 / Hexagon NPU / 35mm 可变光圈）** 或上游仓库最终核实。

---

## 1. 整体系统架构与多模块依赖图

### 1.1 全局四层系统架构图

```mermaid
flowchart TB
  subgraph L1["1. 交互与展示层 (Compose UI)"]
    FCU["feature-camera-ui (CameraUiComponents / LookStripAndStyleSheet / ProManualDialBar)"]
    FS["feature-studio (StudioScreen)"]
    CS["CameraScreen / SettingsScreen / StudioGalleryScreen"]
  end

  subgraph L2["2. 编排与智能决策层"]
    VM["KameraViewModel (状态机 / 快门 / 温控 / 陀螺仪)"]
    CA["core-agent (持续托管核心: HostTotalCorrector / ContinuousHostMachine / AgentHostModel + 旧单次 AgentTuneStateMachine / AmbientLightAnalyzer / MotionSafeShutterAdvisor)"]
    CST["core-settings (SettingsSchema / HardwareProfile 硬件参数快照 / OfflineGate)"]
    CP["core-plugin (PluginBundleManifest L1)"]
  end

  subgraph L3["3. 成像与异构算力层"]
    C2["Camera2 控制 (Camera2Controller / Camera2HardwareGateway / CameraDiscovery / LensApertureControl / UnifiedZoomCoordinator / RawZslFrameCache / MultiFrameConfig / MultiFrameBracketExposureEstimator)"]
    GL["实时 GPU 预览 (KameraGlViewfinder + core-color: OkLabMath / ColorRecipe / PbrNeutralToneShader / CuratedLookCatalog / LiveColorPipelineHook)"]
    NAT["Native C++ / JNI (native-lib.cpp + Adobe DNG SDK / raw_develop_native.cpp OpenMP / raw_packed_unpack.cpp / raw_float_texture_transfer_jni.cpp / libjpeg-turbo)"]
    COMP["GLES 3.1 Compute 脚手架 (闲置待接: RawFloatTextureTransfer / RawGlesProgram / GlesGpuScheduler / RawBurstFrame)"]
    ML["端侧 ML (BlazeFaceDetector CPU / DepthEstimator LiteRT GPU+XNNPACK)"]
  end

  subgraph L4["4. 零丢图存储与离线安全层"]
    CAP["core-capture (ReliableCapturePipeline / CapturePersistService shortService / ScopedMediaCaptureStore MediaStore IS_PENDING / AgentStudioDatabase / SessionGrouper)"]
    OFF["OfflineGateInterceptor (默认 0 字节外联熔断)"]
  end

  FCU --> VM
  FS --> VM
  CS --> VM
  VM --> CA
  VM --> CST
  VM --> CP
  VM --> C2
  VM --> GL
  VM --> ML
  VM --> CAP
  C2 --> GL
  C2 --> NAT
  C2 -. "0.3.0 接入" .-> COMP
  COMP -. "0.3.0/0.3.5 GPU 合并与去马赛克" .-> NAT
  NAT --> CAP
  GL --> CAP
  CST --> OFF
```

### 1.2 8 个 Gradle 模块依赖关系图

依赖关系依据仓库各模块 `build.gradle.kts` 实测绘制，`:core-settings` 与 `:core-color` 为零内部依赖的底层基础库，`:app` 负责最终装配。

```mermaid
flowchart LR
  APP[":app"]
  FCU[":feature-camera-ui"]
  FS[":feature-studio"]
  CA[":core-agent"]
  CCAP[":core-capture"]
  CP[":core-plugin"]
  CCOL[":core-color"]
  CS[":core-settings"]

  APP --> FCU
  APP --> FS
  APP --> CA
  APP --> CCAP
  APP --> CP
  APP --> CCOL
  APP --> CS

  FCU --> CS
  FCU --> CCOL
  FCU --> CA
  FCU --> CCAP

  FS --> CS
  FS --> CCOL
  FS --> CA
  FS --> CCAP

  CA --> CCOL
  CA --> CS

  CCAP --> CCOL
  CCAP --> CS

  CP --> CCOL
  CP --> CS
```

---

## 2. 实时预览与拍照出片双链路数据流图

### 2.1 实时取景与导演辅助分析链路

预览流保持零拷贝 SurfaceTexture 直通 GPU，分析任务通过离屏小 FBO 按需非阻塞取帧，避免拖慢取景帧率。

```mermaid
flowchart LR
  OES["Camera2 SurfaceTexture OES"] --> VF["KameraGlViewfinder (GLES 3.0 零拷贝预览)"]
  VF --> SH["Unified Shader (3D LUT + ColorRecipe + Focus Peaking + 2x3 网格)"]
  SH --> DISP["屏幕显示"]
  VF --> FBO["离屏小 FBO (非阻塞按需分析帧)"]
  FBO --> L1["L1 确定性规则 (<1ms: 64-bin 亮度直方图 / OkLabMath 怪光软衰减 / MotionSafeShutterAdvisor 陀螺仪安全快门)"]
  FBO --> L2A["L2a BlazeFaceDetector (CPU 2 线程人脸与眼部质量)"]
  FBO --> L2B["L2b DepthEstimator (DA3-Small LiteRT GPU+XNNPACK)"]
  L2B --> ADV["DepthApertureAdvisor (驱动 Z70U 可变光圈建议)"]
  L1 --> VM["KameraViewModel (UI 状态与 LiveColorPipelineState)"]
  L2A --> VM
  ADV --> VM
```

### 2.2 拍照成像链路对比（当前单帧基线 vs `0.3.0→0.4.0` 计算摄影目标）

```mermaid
flowchart LR
  subgraph NOW["当前单帧基线 (0.2.3-alpha 主路径仍单帧)"]
    N1["单帧快门 PhotoCaptureOptions()"] --> N2["DngCreator 落盘 Staging"]
    N2 --> N3["CPU 串行 Adobe Stage3 (gDngSdkMutex)"]
    N3 --> N4["raw_develop_native.cpp 6-Stage (2048px 截断 / 硬高光裁切 / 全局 PBR Neutral / 单帧空域降噪)"]
    N4 --> N5["Kotlin 单线程 8-bit bakeBitmap"]
    N5 --> N6["MediaStore IS_PENDING 原子落盘"]
  end

  subgraph TGT["目标 0.3.0 -> 0.4.0 管线 (ZSL + GPU Compute + 温控闭环)"]
    T1["ZSL 多帧 RAW 环形缓冲 (+ 专业包围长帧)"] --> T2["GPU Bayer 分块对齐 + 鲁棒合并 (Wiener / 按像素)"]
    T2 --> T3["色度保持高光重建"]
    T3 --> T4["GPU 去马赛克 1 次 (专业模式可选 MFSR)"]
    T4 --> T5["局部色调映射 (Exposure Fusion / Fast LLF)"]
    T5 --> T6["GPU FP16 统一烘焙 (LUT + Recipe + 统一颗粒)"]
    T6 --> T7["全分辨率 JPG/HEIF + 合成线性 DNG"]
  end
```

---

## 3. 相机 8 大核心技术域全景与迭代路径

### 3.1 色彩科学体系（Color Science / AWB / LUT / Recipe / WYSIWYG）

- **完整色彩空间变换链**：
  `Sensor RAW (CFA)` → 黑/白电平线性化 & LSC GainMap → `Camera RGB` → [`RawColorCalibrationPolicy`](app/src/main/java/fam/agentcam/kamera/raw/RawColorCalibrationPolicy.kt) + [`ForwardMatrixPolicy`](app/src/main/java/fam/agentcam/kamera/raw/ForwardMatrixPolicy.kt) + [`DngSdkColorSpec`](app/src/main/java/fam/agentcam/kamera/raw/DngSdkColorSpec.kt)（ColorMatrix1/2、ForwardMatrix1/2、CameraCalibration1/2、AnalogBalance、CameraNeutral 双光源插值）→ `XYZ (D50/D65)` → `Linear sRGB` → 色调映射（[`PbrNeutralToneShader`](core-color/src/main/java/fam/agentcam/kamera/core/color/PbrNeutralToneShader.kt) / 后续 LTM）→ `sRGB OETF` → 风格层（[`OkLabMath`](core-color/src/main/java/fam/agentcam/kamera/core/color/OkLabMath.kt) 1ms 怪光识别与动态软衰减 + `.plut`/`.cube` 3D LUT 三线性插值 + [`ColorRecipe`](core-color/src/main/java/fam/agentcam/kamera/core/color/ColorRecipe.kt) 色温/色调/反差/高光/阴影/饱和/褪色/颗粒 + `baseLutId`）→ `socialSrgbGuard` 防偏色防压损导出。
- **白平衡链路**：[`CameraWhiteBalanceCalibration`](app/src/main/java/fam/agentcam/kamera/camera/CameraWhiteBalanceCalibration.kt)（开尔文色温 ↔ RGGB 增益表）+ HAL `CameraNeutral` / `AsShotNeutral`。
- **现有代码落点**：`core-color` 全模块、[`KameraGlViewfinder.kt`](app/src/main/java/fam/agentcam/kamera/ui/camera/KameraGlViewfinder.kt#L150-L230)、[`LiveColorPipelineHook.kt`](core-color/src/main/java/fam/agentcam/kamera/core/color/LiveColorPipelineHook.kt#L100-L165)、[`native-lib.cpp`](app/src/main/cpp/native-lib.cpp#L628)。
- **当前单帧基线边界（0.2.3-alpha）**：
  1. 成片调色烘焙 `bakeBitmap` 为 Kotlin 单线程逐像素 8-bit `ARGB_8888` 循环（`ALG-07`），易色带且拖慢全分辨率导出；
  2. 预览（`vScreenUv * 512.0` 颗粒）与成片（像素坐标 `x, y` 颗粒）走两套代码（`ALG-12`），WYSIWYG 一致性缺少像素级回归校验；
  3. 仅依赖 HAL AWB（`ALG-11`），混合光源或单一主色场景容易偏色。
- **迭代路径**：
  - `0.2.3`：保持色彩基线稳定，记录 Z70U 各摄 ColorMatrix / ForwardMatrix 实测元数据。
  - `0.3.0`：淘汰 Kotlin 8-bit `bakeBitmap`，升级为 **GPU FP16 统一烘焙**，仅在编码前量化一次。
  - `0.3.5`：预览与成片复用同一套 GLSL Shader 与颗粒公式，建立像素级 WYSIWYG 回归测试。
  - `0.4.0`：核实 `google/ffcc` 许可证 `⚠️` 后，评估接入轻量 FFCC / Integral FFCC 多光源 AWB 精修（专业模式手动 K 值优先、允许关闭）。
  - `0.5+`：评估 Display P3 / UltraHDR 广色域增益图导出选项。

### 3.2 光学、镜头几何与硬件控制（Optics & Lens Geometry）

- **现有代码落点**：[`LensApertureControl.kt`](app/src/main/java/fam/agentcam/kamera/camera/LensApertureControl.kt)（标准光圈读取 + 小米私有适配；Z70U 私有光圈接口待探针 `AGT-HW-01`）、[`UnifiedZoomCoordinator.kt`](app/src/main/java/fam/agentcam/kamera/camera/UnifiedZoomCoordinator.kt)（连续多摄变焦）、[`OpticalLensGeometry.kt`](app/src/main/java/fam/agentcam/kamera/raw/OpticalLensGeometry.kt)、[`Camera2Controller.kt`](app/src/main/java/fam/agentcam/kamera/camera/Camera2Controller.kt#L5492-L5502)（`SHADING_MODE_HIGH_QUALITY` + `STATISTICS_LENS_SHADING_MAP_MODE_ON`）、[`raw_develop_native.cpp`](app/src/main/cpp/raw_develop_native.cpp)（Stage 1/2 Brown-Conrady 畸变矫正 2×2 超采样 / 面积箱滤波 binning、Stage 4 超广角死角裁切与限幅暗角增益 `≤1.22×`）。
- **当前单帧基线边界（0.2.3-alpha）**：畸变/暗角采样仍在 CPU OpenMP 显影阶段执行，与 GPU 路径未打通；Z70U 标准 `LENS_INFO_AVAILABLE_APERTURES` 仅报单值（logcat `fixed=1.59, available=[]`）导致 `availableApertures` 为空、光圈写入被跳过，私有 vendor 光圈通道待探针打通（`AGT-HW-01` ⚠️）。
- **迭代路径**：
  - `0.2.3`：实测探测 Z70U 各焦段光圈列表、RAW 尺寸、CFA 排列与主动裁切框（`GAP-06`）。
  - `0.3.5`：将畸变/暗角/GainMap 采样融合进 GPU 显影 Pass，减少多重重采样模糊。
  - `0.4.0`：多摄焦段联动 MFSR 与超广角独立光学标定档。

### 3.3 曝光、测光、ZSL 与多帧采集（Exposure, Metering & Burst Acquisition）

- **现有代码落点**：[`MotionSafeShutterAdvisor.kt`](core-agent/src/main/java/fam/agentcam/kamera/core/agent/MotionSafeShutterAdvisor.kt)（L1 陀螺仪安全快门）、[`RawZslFrameCache.kt`](app/src/main/java/fam/agentcam/kamera/camera/RawZslFrameCache.kt)、[`MultiFrameConfig.kt`](app/src/main/java/fam/agentcam/kamera/camera/MultiFrameConfig.kt)、[`MultiFrameExposurePlanner.kt`](app/src/main/java/fam/agentcam/kamera/camera/MultiFrameExposurePlanner.kt)、[`MultiFrameBracketExposureEstimator.kt`](app/src/main/java/fam/agentcam/kamera/camera/MultiFrameBracketExposureEstimator.kt)、[`HdrBracketConfig.kt`](app/src/main/java/fam/agentcam/kamera/camera/HdrBracketConfig.kt)、[`BurstGyroRecorder.kt`](app/src/main/java/fam/agentcam/kamera/camera/BurstGyroRecorder.kt)、[`GyroExposureWindow.kt`](app/src/main/java/fam/agentcam/kamera/camera/GyroExposureWindow.kt)、[`Camera2Controller.kt`](app/src/main/java/fam/agentcam/kamera/camera/Camera2Controller.kt#L9672)。
- **当前单帧基线边界（0.2.3-alpha）**：快门入口 [`KameraViewModel.kt`](app/src/main/java/fam/agentcam/kamera/viewmodel/KameraViewModel.kt#L1457-L1466) 固定传 `PhotoCaptureOptions()` 单帧；多帧同路径覆盖已加前置防覆盖保护（PR #5 已合入），正式先合并后单次落盘待接入（`ALG-02`）；无运动测光夜景与星空模式（`GAP-03`）。
- **迭代路径**：
  - `0.2.3`：探测 Z70U ZSL 缓冲深度与 `REPROCESSING` / Low Light Boost AE 支持度 `⚠️`；多帧防覆盖前置保护已合入（PR #5），持续托管接管快门上限与防糊策略。
  - `0.3.0`：串联快门前 ZSL 环形缓冲，按 `S1B/S2A` 普通模式默认单帧极速（仅极暗光自动多帧或手动开启）并先合并后落盘；专业模式质感多帧默认合并（可选 `−1 EV` 短帧保高光）。
  - `0.4.0`：专业模式上线 HDR+ Bracketing（短帧+快门后长帧）、Night Sight 陀螺仪+帧差运动测光夜景，以及设备支持时启用 Android 15 Low Light Boost AE `⚠️`。

### 3.4 RAW 解码、Bayer 对齐合并、去马赛克与多帧超分（RAW Pipeline, Merge & MFSR）

- **现有代码落点**：[`Raw10FullReadout.kt`](app/src/main/java/fam/agentcam/kamera/raw/Raw10FullReadout.kt)、[`raw_packed_unpack.cpp`](app/src/main/cpp/raw_packed_unpack.cpp)、[`RawDemosaicProcessor.kt`](app/src/main/java/fam/agentcam/kamera/raw/RawDemosaicProcessor.kt#L70)、[`native-lib.cpp`](app/src/main/cpp/native-lib.cpp#L55)（全局 `gDngSdkMutex` + Adobe DNG SDK Stage 3），以及完全闲置的 GLES 3.1 Compute 脚手架（[`RawFloatTextureTransfer.kt`](app/src/main/java/fam/agentcam/kamera/raw/RawFloatTextureTransfer.kt)、[`RawGlesProgram.kt`](app/src/main/java/fam/agentcam/kamera/raw/RawGlesProgram.kt)、[`GlesGpuScheduler.kt`](app/src/main/java/fam/agentcam/kamera/processor/GlesGpuScheduler.kt)、[`RawBurstFrame.kt`](app/src/main/java/fam/agentcam/kamera/processor/RawBurstFrame.kt)）。
- **当前单帧基线边界（0.2.3-alpha）**：无对齐合并（`ALG-01`）；RAW 伴随 JPG 硬截断 `2048px`、Studio 导出硬截断 `2800px`（`ALG-03`）；CPU 串行 Adobe Stage 3 成为 50MP 瓶颈（`ALG-08`）。
- **迭代路径**：
  - `0.3.0`：先落地 GPU FP16 统一烘焙，再解除 `1600`/`2048`/`2800` 硬截断输出全分辨率（禁止在 CPU 8-bit 烘焙下直接解禁）；同步激活现有 GLES 3.1 Compute 脚手架实现 **HDR+ Lite**（Bayer 域分块金字塔对齐 + 鲁棒合并，只去马赛克一次）。
  - `0.3.5`：以 GPU 去马赛克（Halide `camera_pipe` / clean-room GLES）接管默认拍照热路径，Adobe Stage 3 退居外部 DNG 导入兼容路径。
  - `0.4.0`：将 **Handheld MFSR**（Wronski MIT）核心 kernel 移植到 GLSL/Vulkan 供专业模式启用；导出合并后的高信噪比线性 DNG（“计算 RAW”）。
  - `0.5+`：评估 MAI 2026 级移动端学习式 ISP（5MP RAW→RGB `<100 ms` on Adreno 8 Elite Gen5）。

### 3.5 高光重建与局部色调映射（Highlight Reconstruction & LTM）

- **现有代码落点**：[`raw_develop_native.cpp`](app/src/main/cpp/raw_develop_native.cpp#L28-L61)（`pbrNeutralToneMap`）、[`#L400-L402`](app/src/main/cpp/raw_develop_native.cpp#L400-L402)、[`#L453-L455`](app/src/main/cpp/raw_develop_native.cpp#L453-L455)（硬裁切 `std::min`）。
- **当前单帧基线边界（0.2.3-alpha）**：高光无重建（`ALG-04`），色调映射仅全局 PBR Neutral（`ALG-05`）。
- **迭代路径**：
  - `0.3.0`：按通道饱和掩码实现色度保持的高光重建（clean-room opposed-inpaint 思路）。
  - `0.3.5`：在 GPU 实现 **Exposure Fusion**（Mertens）金字塔融合，作为普通模式默认自然局部色调。
  - `0.4.0`：在专业模式引入 **Fast Local Laplacian**（Halide MIT），开放局部对比度/细节/阴影提亮滑杆，并评估 `google/hdrnet`（Apache-2.0）。

### 3.6 降噪、热像素抑制与锐化（Denoise, Hot-Pixel & Sharpening）

- **现有代码落点**：[`DngNoiseProfile.kt`](app/src/main/java/fam/agentcam/kamera/raw/DngNoiseProfile.kt)、[`NoisePolynomialFit.kt`](app/src/main/java/fam/agentcam/kamera/raw/NoisePolynomialFit.kt)、[`raw_develop_native.cpp`](app/src/main/cpp/raw_develop_native.cpp#L465)（Stage 3 3×3 热像素抑制）、[`#L624`](app/src/main/cpp/raw_develop_native.cpp#L624)（Stage 6 ISO 标定可分离交叉双边降噪 + 噪声门控微锐化）。
- **当前单帧基线边界（0.2.3-alpha）**：完全依赖单帧空域滤波（`ALG-06`），暗光细节保留与彩噪抑制难以兼顾。
- **迭代路径**：
  - `0.3.0`：多帧 Bayer 域时域合并承担主降噪（N=6 时理论约 `+7.8 dB` SNR 提升），空域双边滤波退为轻量收尾。
  - `0.4.0`：结合 HDR+ Bracketing 做按像素空间鲁棒合并，抑制运动鬼影。
  - `0.5+`：在验证许可证与真机标定数据集后，评估 NTIRE 2026（≤5M 参数）与 MAI 2026 级移动端学习式降噪/残差精修。

### 3.7 端侧导演 AI 与骁龙 8 Elite 异构算力/温控调度

- **现有代码落点**：[`AgentHostModel.kt`](core-agent/src/main/java/fam/agentcam/kamera/core/agent/AgentHostModel.kt)、[`HostTotalCorrector.kt`](core-agent/src/main/java/fam/agentcam/kamera/core/agent/HostTotalCorrector.kt)、[`ContinuousHostMachine.kt`](core-agent/src/main/java/fam/agentcam/kamera/core/agent/ContinuousHostMachine.kt)（新持续托管核心地基，待接 ViewModel）、[`AgentTuneStateMachine.kt`](core-agent/src/main/java/fam/agentcam/kamera/core/agent/AgentTuneStateMachine.kt)（旧单次托管状态机，将被持续托管取代）、[`AmbientLightAnalyzer.kt`](core-agent/src/main/java/fam/agentcam/kamera/core/agent/AmbientLightAnalyzer.kt)、[`FaceFrameQualityScorer.kt`](core-agent/src/main/java/fam/agentcam/kamera/core/agent/FaceFrameQualityScorer.kt)、[`DepthApertureAdvisor.kt`](core-agent/src/main/java/fam/agentcam/kamera/core/agent/DepthApertureAdvisor.kt)、[`BlazeFaceDetector.kt`](app/src/main/java/fam/agentcam/kamera/ml/BlazeFaceDetector.kt#L66)、[`DepthEstimator.kt`](app/src/main/java/fam/agentcam/kamera/ml/DepthEstimator.kt#L115)、[`KameraViewModel.kt`](app/src/main/java/fam/agentcam/kamera/viewmodel/KameraViewModel.kt#L420-L428)。
- **当前单帧基线边界（0.2.3-alpha）**：无 Hexagon NPU 接入（`ALG-10`）；温控仅监听 `OnThermalStatusChangedListener` 暂停预览 AI，未做拍摄预算平滑降级（`ALG-13`）。
- **迭代路径**：
  - `0.2.3`：探测 Z70U `getThermalHeadroom` / `AThermalHeadroomThreshold` 实测返回值 `⚠️`。
  - `0.3.0`：重计算（对齐、合并、烘焙）迁移至 **Adreno 830 GPU**，降低 CPU 超大核长期满载发热，普通模式优先 12MP binning 或分块流式合并以控制 LPDDR5X 带宽。
  - `0.3.5`：接入 ADPF `getThermalHeadroom` + `PerformanceHint` 实现动态帧数/金字塔层数降级闭环。
  - `0.4.0`：以 [`DepthEstimator`](app/src/main/java/fam/agentcam/kamera/ml/DepthEstimator.kt) 试点接入 **LiteRT QNN NPU**（int8 权重 / int16 激活，仅跑小模型避免长时间满载过热）。

### 3.8 零丢图存储、Studio 非破坏性版本栈、插件与安全合规底座

- **现有代码落点**：[`OfflineGate.kt`](core-settings/src/main/java/fam/agentcam/kamera/core/settings/OfflineGate.kt)、[`ReliableCapturePipeline.kt`](core-capture/src/main/java/fam/agentcam/kamera/core/capture/ReliableCapturePipeline.kt)、[`CapturePersistService.kt`](core-capture/src/main/java/fam/agentcam/kamera/core/capture/CapturePersistService.kt)、[`ScopedMediaCaptureStore.kt`](core-capture/src/main/java/fam/agentcam/kamera/core/capture/ScopedMediaCaptureStore.kt)、[`AgentStudioDatabase.kt`](core-capture/src/main/java/fam/agentcam/kamera/core/capture/AgentStudioDatabase.kt)、[`SessionGrouper.kt`](core-capture/src/main/java/fam/agentcam/kamera/core/capture/SessionGrouper.kt)、[`PluginBundleManifest.kt`](core-plugin/src/main/java/fam/agentcam/kamera/core/plugin/PluginBundleManifest.kt)、[`REUSE.toml`](REUSE.toml)。
- **当前单帧基线边界（0.2.3-alpha）**：`androidTest` 曾遗留过期损坏测试且 CI 未编译（`ENG-01`，已在 `0.2.3` 清理）；孤儿文件 `BokehPassTiming.kt`（`ENG-02`，已在 `0.2.3` 清理）；Studio 导出上限 `2800px`。
- **迭代路径**：
  - `0.2.3`：`androidTest` 编译门禁、孤儿 `BokehPassTiming.kt` 清理与多帧防覆盖保护已合入；按 `AGENT_CHARTER.md` 推进模式独立设置、S3A/S1B 默认值与死资源/多语言包体治理。
  - `0.3.0`：多帧先合并再单次原子落盘；Studio 解除 `2800px` 导出截断并切 GPU FP16 烘焙。
  - `0.4.0`：合成线性 DNG 入版本栈（只读原片 → 计算 DNG / 无损调色版 / 社交明亮副本）。
  - `0.5+`：开放 L2 声明式插件插槽（受沙盒约束的自定义 GLSL Shader）。

---

## 4. 跨技术域版本演进总矩阵

| 技术域 | 当前单帧基线（0.2.3-alpha） | `0.2.3`（清障与探测） | `0.3.0`（计算底座与 GPU） | `0.3.5`（质感与温控闭环） | `0.4.0`（专业上限与 NPU） | `0.5+`（神经计算前沿） |
|---|---|---|---|---|---|---|
| **色彩科学 / AWB / WYSIWYG** | DNG 双矩阵 + PBR Neutral + Kotlin 8-bit 烘焙；双路径漂移 | 导出 Z70U 矩阵元数据 | GPU FP16 统一烘焙 | 预览/成片同 Shader 与颗粒回归测试 | FFCC 类轻量 AWB 精修 `⚠️` | Display P3 / UltraHDR 增益图 |
| **光学与镜头几何** | Brown-Conrady + 暗角限幅（CPU） | 实测光圈/CFA/裁切框 | 保持全分辨率几何一致 | 畸变/暗角融入 GPU 显影 Pass | 多摄焦段联动 MFSR 与独立标定 | 自动镜片特性适配 |
| **曝光 / ZSL / 采集** | 单帧快门；多帧壳未接 | 探测 ZSL/LLB/Reprocess；防覆盖保护已合入 | ZSL 环形缓冲（普通 S1B 单帧 / S2A 极暗多帧，专业质感多帧默认） | ADPF 联动帧数动态调度 | HDR+ Bracketing + 运动测光夜景 | 星空/光绘长序列调度 |
| **RAW / 合并 / 去马赛克 / MFSR** | Adobe Stage3 CPU 串行；2048/2800 截断 | 单测门禁稳固 | GLES HDR+ Lite + 全分辨率输出 | GPU 去马赛克接管热路径 | Handheld MFSR + 计算线性 DNG | MAI 2026 学习式 ISP |
| **高光重建 / LTM** | 硬裁切 `std::min`；仅全局 PBR Neutral | 准备饱和测试图集 | 色度保持高光重建 | GPU Exposure Fusion（专业质感默认，普通自然通透） | Fast LLF 滑杆 + HDRNet 评估 | 学习式局部增强 |
| **降噪 / 热像素 / 锐化** | 热像素 + 单帧空域交叉双边 | — | 多帧时域主降噪 + 轻量收尾 | 随 GPU 管线融合 | 按像素空间鲁棒防鬼影合并 | NTIRE 2026 ≤5M 残差精修 |
| **端侧 AI / SoC / 温控** | BlazeFace CPU + DA3 GPU/CPU；粗温控 | 探测 ADPF Headroom 曲线 | Adreno 830 Compute + 内存分档 | ADPF Headroom + PerformanceHint 闭环 | LiteRT QNN NPU 试点（小模型） | 多模态/低功耗持续协同 |
| **存储 / Studio / 工程卫生** | 零丢图 IS_PENDING；单帧出片 | 清坏测试/孤儿文件 + Lab JSON | 合并后单次落盘 + 全分辨率导出 | 回归基准与性能看板 | 计算 RAW 入版本栈 | L2 自定义 GLSL 插件插槽 |
