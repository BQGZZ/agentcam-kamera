<!-- SPDX-FileCopyrightText: 2026 AgentKamera Contributors -->
<!-- SPDX-License-Identifier: Apache-2.0 -->

# Kamera 问题总账、算法选型与演进路线图

本文档汇总自上一个版本（`0.2.2-alpha`，commit `2c74448`）以来通过代码审计、竞品/视频功能对照、论文与开源调研以及硬件能力分析所确认的全部问题、待修复项与分阶段路线图，用于指导后续 `0.2.3-alpha → 0.3.0-alpha → 0.3.5-alpha → 0.4.0-alpha → 0.5+` 的迭代实施。

- **文档导航**：整体系统结构图与 8 大相机技术域迭代蓝图见 [`ARCHITECTURE.md`](ARCHITECTURE.md)；Antigravity × Kimi Claw 双 Agent 协作与分支规范见 [`AGENTS.md`](AGENTS.md)；上游净室审计见 [`UPSTREAM_AUDIT.md`](UPSTREAM_AUDIT.md)。

> **2026-12-28 路线与最高纲领修订（优先阅读）**：仓库所有者已确认 **托管凌驾于一切之上的 Agent-First 纲领**（滤镜均量 → 预设修正量 → 托管再判断与总量纠正）、普通/专业双模式托管层级、H2B 持续托管与手调分项退出、H3C 不弹窗全量摘要、模式独立设置与“文件统一存放 / 软件内阅览区分”规则。完整契约与修订后的执行顺序见 [`AGENT_CHARTER.md`](AGENT_CHARTER.md)。本文 §6 版本顺序与早期交接单 Step 4.2–4.4 中与之冲突的安排（例如先解禁 2048/2800 再做 GPU 烘焙、直接在将退出的 CPU Stage3 热路径替换高光截断等）由 `AGENT_CHARTER.md` 的修订顺序取代。

---

## 0. 基线与目标平台

- **代码基线**：`main@2c74448`（`versionName = "0.2.2-alpha"`，`versionCode = 4`，Apache-2.0 协议）。
- **多模块结构**：`:app`、`:core-agent`、`:core-capture`、`:core-color`、`:core-plugin`、`:core-settings`、`:feature-camera-ui`、`:feature-studio`。
- **目标验证机型**：**Nubia Z70 Ultra（努比亚 Z70U）** — Snapdragon 8 Elite（SM8750）、Adreno 830 GPU、Hexagon NPU、LPDDR5X 内存、35mm 可变光圈主摄。
- **信息可信度约定**：凡标注 `⚠️` 的条目表示尚未在真机或上游仓库最终核实；进入对应里程碑编码或发版前必须实测确认。本文档中的耗时预算与增益数字均为经验估计或目标值，非 Z70U 实测结果。

---

## 1. 自 0.2.2-alpha 以来发现的问题与待修复总清单（共 23 项）

### 1.1 影像算法与成像管线缺陷（`ALG-01` ~ `ALG-13`）

| 编号 | 优先级 | 问题描述 | 代码位置与符号 | 实际影响 | 修复方向 | 目标版本 |
|---|---|---|---|---|---|---|
| `ALG-01` | **P0** | 快门路径固定单帧；多帧开关/配置/包围虽已建壳，但缺少对齐与合并引擎 | [`KameraViewModel.kt`](app/src/main/java/fam/agentcam/kamera/viewmodel/KameraViewModel.kt#L1457-L1466) 传入默认 `PhotoCaptureOptions()`；多帧壳位于 [`CameraState.kt`](app/src/main/java/fam/agentcam/kamera/camera/CameraState.kt#L480-L544)、[`MultiFrameConfig.kt`](app/src/main/java/fam/agentcam/kamera/camera/MultiFrameConfig.kt)、[`Camera2Controller.kt`](app/src/main/java/fam/agentcam/kamera/camera/Camera2Controller.kt#L9672)；HDR+ Lite 参考见 [`HdrPlusLiteConfig.kt`](app/src/main/java/fam/agentcam/kamera/camera/HdrPlusLiteConfig.kt)、[`BayerTileGridPlanner.kt`](app/src/main/java/fam/agentcam/kamera/camera/BayerTileGridPlanner.kt)、[`WienerMergeReference.kt`](app/src/main/java/fam/agentcam/kamera/camera/WienerMergeReference.kt) | 噪声与动态范围停留在单帧水平，是与 GCam 的最大核心差距 | **已交付 HDR+ Lite 纯 Kotlin 配置模型、Bayer 2×2 相位分块规划与 Wiener 收缩/融合权重参考及黄金 JVM 单测（本 PR 交付）**；后续 GLES 3.1 Compute Shader 移植接入 ZSL 并实现 Bayer 域对齐合并 | `0.3.0-alpha`（配置与参考完成，待 GPU 接入与真机标定） |
| `ALG-02` | **P0** | 多帧写盘同路径覆盖 Bug：`handleCapturedPhoto` 循环将每帧写入同一 `$stem.jpg` / `$stem.dng` | [`KameraViewModel.kt`](app/src/main/java/fam/agentcam/kamera/viewmodel/KameraViewModel.kt#L1505-L1598)、[`MultiFrameStagingGuard.kt`](app/src/main/java/fam/agentcam/kamera/camera/MultiFrameStagingGuard.kt) | 若直接启用多帧拍摄，最终磁盘上只会保留最后一帧，形成“假多帧” | **已完成 `0.2.3-alpha` 前置防覆盖保护（非首帧按 `_f01` 等索引暂存且不覆写主帧）**；正式管线将在 `0.3.0-alpha` 改为先合并再写出单一结果 JPG/DNG | `0.2.3-alpha`（前置保护已完成）+ `0.3.0-alpha`（先合并后落盘） |
| `ALG-03` | **P0** | RAW 伴随成片与 Studio 导出分辨率被硬截断 | 拍后 RAW-only 伴随 JPG 硬编码 `maxEdge = 2048`（约 3MP，[`KameraViewModel.kt`](app/src/main/java/fam/agentcam/kamera/viewmodel/KameraViewModel.kt#L1625-L1633)）；`exportStudioRedeveloped` 与 `exportStudioBrightSocialCopy` 硬编码 `maxEdge = 2800`（约 5.8MP，[`KameraViewModel.kt`](app/src/main/java/fam/agentcam/kamera/viewmodel/KameraViewModel.kt#L1835)、[`#L1898`](app/src/main/java/fam/agentcam/kamera/viewmodel/KameraViewModel.kt#L1898)） | 50MP 传感器无法输出全分辨率成片，严重损失解析力 | 解除 2048/2800 硬上限，切换为全分辨率输出并将显影与调色迁移至 GPU | `0.3.0-alpha` |
| `ALG-04` | **P1** | 高光硬裁切，缺乏高光重建 | [`raw_develop_native.cpp`](app/src/main/cpp/raw_develop_native.cpp#L400-L402)、[`#L453-L455`](app/src/main/cpp/raw_develop_native.cpp#L453-L455)（`std::min(cam, cwR/cwG/cwB)`）；纯 Kotlin 参考实现 [`HighlightReconstruction.kt`](core-color/src/main/java/fam/agentcam/kamera/core/color/HighlightReconstruction.kt) | 天空、霓虹灯牌等局部饱和通道被硬截断，易出现偏色或过渡断层 | **已交付纯 Kotlin 色度保持高光重建参考实现与黄金 JVM 单测（:core-color，本 PR 交付）**；后续 C++/GLES 3.1 Compute 移植并逐像素数值对齐，配合多帧欠曝/包围融合 | `0.3.0-alpha`（参考实现完成，待 C++/GPU 落地与真机验证） |
| `ALG-05` | **P1** | 仅包含全局色调映射（Khronos PBR Neutral），缺少局部色调映射（LTM） | [`raw_develop_native.cpp`](app/src/main/cpp/raw_develop_native.cpp#L28-L61)、[`#L598-L620`](app/src/main/cpp/raw_develop_native.cpp#L598-L620) | 大光比与逆光场景难以兼顾高光保留与暗部提亮，缺少“HDR 质感” | 在 GPU 实现 Exposure Fusion（默认模式）与 Fast Local Laplacian（专业模式可选强度滑杆） | `0.3.5-alpha` |
| `ALG-06` | **P1** | 仅使用单帧空域可分离交叉双边降噪 | [`raw_develop_native.cpp`](app/src/main/cpp/raw_develop_native.cpp#L624) | 暗光下在“涂抹丢失细节”与“残留彩噪”之间两难 | 由 Bayer 域多帧时域合并承担主降噪，空域滤波退为轻量收尾 | `0.3.0-alpha` |
| `ALG-07` | **P1** | 调色烘焙为 Kotlin 单线程逐像素循环，且为 8-bit `ARGB_8888` 进出 | [`LiveColorPipelineHook.kt`](core-color/src/main/java/fam/agentcam/kamera/core/color/LiveColorPipelineHook.kt#L100-L165) `bakeBitmap` | 全分辨率处理极慢；LUT + Recipe + 曲线叠加后易产生 8-bit 色带 | 迁移为 GPU Shader + FP16 中间缓冲，仅在最终编码前量化一次 | `0.3.0-alpha` |
| `ALG-08` | **P1** | DNG 解码与去马赛克依赖 CPU 串行 Adobe DNG SDK Stage3 | [`native-lib.cpp`](app/src/main/cpp/native-lib.cpp#L55)、[`#L523`](app/src/main/cpp/native-lib.cpp#L523)、[`#L550`](app/src/main/cpp/native-lib.cpp#L550)（全局 `gDngSdkMutex`）与 [`RawDemosaicProcessor.kt`](app/src/main/java/fam/agentcam/kamera/raw/RawDemosaicProcessor.kt#L70)、[`#L106`](app/src/main/java/fam/agentcam/kamera/raw/RawDemosaicProcessor.kt#L106)（`developLock`） | 50MP 解码/去马赛克成为最大延迟热点，连拍严重排队 | 改为“Bayer 合并 → GPU 去马赛克一次”；Adobe Stage3 退为外部导入 DNG 的兼容路径 | `0.3.5-alpha` |
| `ALG-09` | **P1** | 已有完整的 GLES 3.1 Compute / Burst 基础设施完全闲置未接入 | [`RawFloatTextureTransfer.kt`](app/src/main/java/fam/agentcam/kamera/raw/RawFloatTextureTransfer.kt)、[`raw_float_texture_transfer_jni.cpp`](app/src/main/cpp/raw_float_texture_transfer_jni.cpp)、[`RawGlesProgram.kt`](app/src/main/java/fam/agentcam/kamera/raw/RawGlesProgram.kt)、[`GlesComputeWorkGroup.kt`](app/src/main/java/fam/agentcam/kamera/processor/GlesComputeWorkGroup.kt)、[`GlesGpuCompletion.kt`](app/src/main/java/fam/agentcam/kamera/processor/GlesGpuCompletion.kt)、[`GlesGpuScheduler.kt`](app/src/main/java/fam/agentcam/kamera/processor/GlesGpuScheduler.kt)、[`GlesPixelBufferTransfer.kt`](app/src/main/java/fam/agentcam/kamera/processor/GlesPixelBufferTransfer.kt)、[`RawBurstFrame.kt`](app/src/main/java/fam/agentcam/kamera/processor/RawBurstFrame.kt)、[`CaptureProcessingQueue.kt`](app/src/main/java/fam/agentcam/kamera/processor/CaptureProcessingQueue.kt) | Adreno 830 长期闲置，计算全压在 CPU 上导致高耗时与高发热 | 直接以该套脚手架为起点接入 GPU 对齐、合并、去马赛克与 FP16 烘焙管线 | `0.3.0-alpha` |
| `ALG-10` | **P2** | 未启用 Hexagon NPU | [`DepthEstimator.kt`](app/src/main/java/fam/agentcam/kamera/ml/DepthEstimator.kt#L115) 仅使用 LiteRT GPU + CPU XNNPACK 回退；[`BlazeFaceDetector.kt`](app/src/main/java/fam/agentcam/kamera/ml/BlazeFaceDetector.kt#L66) 固定 CPU `setNumThreads(2)` | 端侧推理能效比低，占 CPU/GPU 散热预算 | 接入 LiteRT Qualcomm AI Engine Direct (QNN) accelerator（int8 权重 / int16 激活），先在 `DepthEstimator` 试点 | `0.4.0-alpha` |
| `ALG-11` | **P2** | AWB 仅依赖 HAL 提供的 `CameraNeutral` / `AsShotNeutral` | [`native-lib.cpp`](app/src/main/cpp/native-lib.cpp#L628) | 混合光源或单一主色场景易出现白平衡偏差 | 在确认许可证后增加轻量 FFCC 类 AWB 精修层（专业模式允许关闭或手动 K 值优先） | `0.4.0-alpha` |
| `ALG-12` | **P1** | 预览与成片 WYSIWYG 存在双路径漂移且缺少回归校验 | 预览走 ISP OES/YUV + GLES Shader（颗粒使用 `vScreenUv * 512.0`，[`KameraGlViewfinder.kt`](app/src/main/java/fam/agentcam/kamera/ui/camera/KameraGlViewfinder.kt#L187-L209)）；RAW 伴随图走 Adobe Stage3 + PBR Neutral + CPU `bakeBitmap`（颗粒使用像素坐标 `x,y`，[`LiveColorPipelineHook.kt`](core-color/src/main/java/fam/agentcam/kamera/core/color/LiveColorPipelineHook.kt#L152)） | 两条实现路径之间存在色差、反差与颗粒密度不一致风险 | 统一调色与颗粒公式为同一套 GPU Shader，并补齐像素级 WYSIWYG 回归测试 | `0.3.5-alpha` |
| `ALG-13` | **P2** | 温控仅粗粒度暂停预览 AI，未接入 ADPF 动态拍照预算调度 | [`KameraViewModel.kt`](app/src/main/java/fam/agentcam/kamera/viewmodel/KameraViewModel.kt#L420-L428)、[`#L534`](app/src/main/java/fam/agentcam/kamera/viewmodel/KameraViewModel.kt#L534)（仅 `PowerManager.OnThermalStatusChangedListener`，`>= THERMAL_STATUS_MODERATE`） | 无法根据热余量动态调整多帧帧数、分辨率与 GPU/NPU 并发，连拍易触发系统强降频 | 接入 ADPF `getThermalHeadroom`、`AThermalHeadroomThreshold` 与 `PerformanceHint` 实现平滑降级闭环 | `0.3.5-alpha` |

### 1.2 功能深度与体验差距（对照 GCam / B 站视频 `BV1Xc411e7wr` 核实）（`GAP-01` ~ `GAP-06`）

| 编号 | 优先级 | 问题描述 | 关联代码位置 | 实际影响 | 修复方向 | 目标版本 |
|---|---|---|---|---|---|---|
| `GAP-01` | **P0** | 缺少开箱即用的 ZSL 多帧计算摄影底座 | 同 `ALG-01` | 普通模式“随手拍即高画质”体验与 GCam 存在代差 | 快门前 ZSL 环形缓冲 + 4–8 帧 Bayer 域对齐/合并（HDR+ Lite） | `0.3.0-alpha` |
| `GAP-02` | **P1** | 缺少长短曝光包围融合（HDR+ with Bracketing） | [`Camera2Controller.kt`](app/src/main/java/fam/agentcam/kamera/camera/Camera2Controller.kt#L9672)、[`MultiFrameBracketExposureEstimator.kt`](app/src/main/java/fam/agentcam/kamera/camera/MultiFrameBracketExposureEstimator.kt) | 极端逆光/暗部信噪比与动态范围上限受限于单一短曝光 | 在专业模式实现 ZSL 短帧 + 快门后长帧的空间鲁棒合并 | `0.4.0-alpha` |
| `GAP-03` | **P1** | 缺少真夜景模式（Night Sight 级运动测光）与星空/光绘模式 | 已有陀螺仪监听 [`KameraViewModel.kt`](app/src/main/java/fam/agentcam/kamera/viewmodel/KameraViewModel.kt#L430-L439)，无测光与夜景管线 | 极暗光场景可用性远逊 GCam | 复用陀螺仪 + 帧差实现运动测光，自适应帧数与单帧曝光时间 | `0.4.0-alpha` |
| `GAP-04` | **P2** | 缺少多帧超分辨率（Handheld MFSR / Super Res Zoom） | 全仓库未实现 | 数码变焦与高细节静态场景解析力上限不足 | 移植 Wronski Handheld MFSR（MIT）kernel 到 GLSL/Vulkan，作为专业模式可选项 | `0.4.0-alpha` |
| `GAP-05` | **P2** | 缺少“计算 RAW”（多帧合成线性 DNG）与专业模式算法强度滑杆 | 现有输出仅为单帧 `DngCreator` DNG | 摄影进阶用户无法在 Lightroom 等软件中二次处理多帧低噪点线性底片，也无法微调合并/局部反差/高光恢复强度 | 输出合并后的线性 DNG，并在专业面板开放合并强度、局部对比度、阴影与高光恢复滑杆 | `0.4.0-alpha` |
| `GAP-06` | **P2** | 缺少面向 Z70U / 骁龙平台的设备硬件能力自检与基准探测面板 | [`DeviceHardwareProbeReport.kt`](app/src/main/java/fam/agentcam/kamera/camera/DeviceHardwareProbeReport.kt)、[`DeviceHardwareProbeCollector.kt`](app/src/main/java/fam/agentcam/kamera/camera/DeviceHardwareProbeCollector.kt)、[`CameraInfoDialog.kt`](app/src/main/java/fam/agentcam/kamera/ui/components/CameraInfoDialog.kt) | 无法直接拿到 Z70U 实测 RAW 规格、ZSL 深度、REPROCESSING、Low Light Boost AE、ADPF Headroom | **已在 `0.2.3-alpha` Lab 硬件弹窗中实现一键探测与 Downloads JSON 导出（待真机实测回传 JSON）** | `0.2.3-alpha`（代码已完成，待真机实测） |

### 1.3 工程卫生、构建测试与发布遗留项（`ENG-01` ~ `ENG-04`）

| 编号 | 优先级 | 问题描述 | 代码位置与符号 | 实际影响 | 修复方向 | 目标版本 |
|---|---|---|---|---|---|---|
| `ENG-01` | **P1** | `app/src/androidTest/` 中 4 个仪器测试文件引用了已在 `0A`/`0.2.2` 删除的类，且 CI 未编译 `androidTest` 导致静默损坏 | 已删除 `OglBokehProcessorShaderTest.kt`、`GlesYuvStackerShaderTest.kt`、`Jpeg444ExportEncoderTest.kt`、`RawDefaultCropOverrideTest.kt`（保留有效的 `IszLensConfig` 用例迁移至 [`IszLensConfigTest.kt`](app/src/test/java/fam/agentcam/kamera/camera/IszLensConfigTest.kt)）；CI 见 [`.github/workflows/android-build.yml`](.github/workflows/android-build.yml) | 一旦运行 `connectedAndroidTest` 或 `compileDebugAndroidTestKotlin` 即会编译失败 | **已通过 PR #4 合并至 `main`（CI 全绿）** | 已完成 |
| `ENG-02` | **P2** | 无引用孤儿源码文件 | 已删除 `BokehPassTiming.kt` | 增加维护噪音 | **已通过 PR #4 合并至 `main`** | 已完成 |
| `ENG-03` | **P2** | `README.md` 仍停留在 Milestone 0A 描述，未同步 `0.2.2-alpha` 现状与 `ROADMAP.md` 入口 | [`README.md`](README.md) | 文档与仓库实际版本状态脱节 | **已完成** | 已完成 |
| `ENG-04` | **P2** | 本地 `main` 分支（至 `2c74448`）尚未推送至远程 GitHub 仓库 | 本地 git 仓库 | 远端未同步、CI 工作流未在 GitHub 端触发 | **已推送至私有仓库 `BQGZZ/agentcam-kamera` 且 CI 绿灯** | 已完成 |

---

## 2. 已有可复用基础设施盘点（避免重复造轮子）

以下模块经代码核实已存在且符合 Apache-2.0 合规要求，后续阶段应直接在其上构建：

- **多帧状态与曝光包围壳**：[`CameraState.kt`](app/src/main/java/fam/agentcam/kamera/camera/CameraState.kt#L480-L544)（`isMultiFrameEnabled`、`isJpgMaxEnabled`、`isRawMaxEnabled` 等）、[`MultiFrameConfig.kt`](app/src/main/java/fam/agentcam/kamera/camera/MultiFrameConfig.kt)、[`MultiFrameBracketExposureEstimator.kt`](app/src/main/java/fam/agentcam/kamera/camera/MultiFrameBracketExposureEstimator.kt)、[`Camera2Controller.kt`](app/src/main/java/fam/agentcam/kamera/camera/Camera2Controller.kt#L9672)（`performHdrBracketCapture`）。
- **RAW LSC / GainMap 硬件元数据**：[`Camera2Controller.kt`](app/src/main/java/fam/agentcam/kamera/camera/Camera2Controller.kt#L5492)、[`#L5499-L5502`](app/src/main/java/fam/agentcam/kamera/camera/Camera2Controller.kt#L5499-L5502) 已开启 `SHADING_MODE_HIGH_QUALITY` 与 `STATISTICS_LENS_SHADING_MAP_MODE_ON`，确保 `DngCreator` 写入 GainMap。
- **光学畸变矫正、暗角补偿与热像素抑制**：[`OpticalLensGeometry.kt`](app/src/main/java/fam/agentcam/kamera/raw/OpticalLensGeometry.kt) + [`raw_develop_native.cpp`](app/src/main/cpp/raw_develop_native.cpp)（Stage 1/2 Brown-Conrady dewarp 与面积箱滤波 binning、Stage 3 3×3 热像素抑制、Stage 4 超广角死角裁切与限幅暗角增益）。
- **GLES 3.1 Compute / Burst 脚手架**：`RawFloatTextureTransfer`、`raw_float_texture_transfer_jni.cpp`、`RawGlesProgram`、`GlesComputeWorkGroup`、`GlesGpuCompletion`、`GlesGpuScheduler`、`GlesPixelBufferTransfer`、`RawBurstFrame`、`CaptureProcessingQueue`（路径见 `ALG-09`）。
- **陀螺仪监听与基础温控回调**：[`KameraViewModel.kt`](app/src/main/java/fam/agentcam/kamera/viewmodel/KameraViewModel.kt#L420-L439)（`registerThermalListener`、`registerGyro`）。
- **零丢图原子落盘底座**：Staging 暂存 + [`CapturePersistService.kt`](core-capture/src/main/java/fam/agentcam/kamera/core/capture/CapturePersistService.kt) + [`ScopedMediaCaptureStore.kt`](core-capture/src/main/java/fam/agentcam/kamera/core/capture/ScopedMediaCaptureStore.kt)（`MediaStore IS_PENDING` 原子提交）。

---

## 3. 最新论文、开源方案与 Apache-2.0 合规选型矩阵

> **合规铁律**：本仓库为 **Apache-2.0** 协议（见 [`REUSE.toml`](REUSE.toml) 与 [`.github/workflows/android-build.yml`](.github/workflows/android-build.yml) 合规门禁）。**MIT / Apache-2.0 / BSD 代码可经审查后直接移植集成；GPL（含 GPL-3.0）代码严禁复制，仅允许阅读论文与算法原理做净室重写（clean-room）。**

| 方案 | 年份 / 出处 | 核心增益 | 参考代码与许可证 | Android 可编译 / 部署性 | 决策 |
|---|---|---|---|---|---|
| **HDR+ Burst**（Hasinoff） | SIGGRAPH Asia 2016 | Bayer 域分块金字塔对齐 + 频域 Wiener 合并，只去马赛克一次 | `timothybrooks/hdr-plus`（**MIT**，依赖 LibRaw）；`martin-marek/hdr-plus-pytorch`（**MIT**） | Halide 可 AOT 生成 ARM/OpenCL/Vulkan；需将 LibRaw 替换为自有 DNG 输入 | ✅ 可移植核心算法与代码（禁引 LibRaw） |
| **IPOL HDR+ 复现** | IPOL 2021（art/336） | 参数完整、可复现的 HDR+ 数学基准 | IPOL 附带源码包（[code.tgz](https://www.ipol.im/pub/art/2021/336/code.tgz)）内各 `.py` 文件头部声明 **AGPL-3.0-or-later**（包内无独立 LICENSE 文件），页面 BibTeX 元数据 `license` 同为 AGPL-3.0-or-later（[原始说明页](https://www.ipol.im/pub/art/2021/336/)）；同作者同源仓 [`amonod/hdrplus-python`](https://github.com/amonod/hdrplus-python) 附完整 [LICENSE](https://github.com/amonod/hdrplus-python/blob/main/LICENSE)（**AGPL-3.0**）。源码头另注明算法可能关联专利 US9077913B2（标注仅供科研验证） | 纯 Python（16 个文件，无 C++；NumPy/OpenCV 等） | ❌ **不可用（严禁复制代码）**：AGPL-3.0 强传染协议，与 Apache-2.0 闭源/商业分发不兼容，按 GPL/AGPL 禁区处理；另须注意其专利声明。仅可按论文数学原理做净室重写并自查专利风险 |
| **HDR+ with Bracketing** | Google 2021 | 快门前 ZSL 短帧 + 快门后 1 张长帧；按像素空间鲁棒合并，速度提升约 40% | 无官方代码 | 自行实现 GLES/Vulkan Shader | ✅ 净室实现（专业模式） |
| **Night Sight**（Liba） | SIGGRAPH Asia 2019（arXiv:1910.11336） | 运动测光（陀螺仪 + 帧差）自适应帧数与曝光，0.3 lux 级暗光可用 | 无官方代码 | 自行实现 | ✅ 净室实现（专业模式） |
| **Handheld MFSR**（Wronski） | SIGGRAPH 2019；IPOL 2023（art/460） | 利用手部微抖做多帧超分并替代去马赛克，带来约 2× 细节潜力 | [`Jamy-L/Handheld-Multi-Frame-Super-Resolution`](https://github.com/Jamy-L/Handheld-Multi-Frame-Super-Resolution)（IPOL art/460 非官方复现）：GitHub [LICENSE](https://github.com/Jamy-L/Handheld-Multi-Frame-Super-Resolution/blob/main/LICENSE) 与 IPOL 源码包 [460-main.zip](https://www.ipol.im/pub/art/2023/460/460-main.zip) 内根目录 `LICENSE` 原文均为 **MIT**（Copyright (c) 2023 Jamy Lafenetre） | 参考代码为 Python/Numba；`requirements.txt` 与 `utils_dng.py` 使用 `rawpy`（LibRaw 封装，本仓黑名单）；需将核心 kernel 改写为 GLSL/Vulkan | ✅ **核心算法 kernel 可直接移植**：保留 MIT 版权与许可声明并同步 `REUSE.toml`。注意：只可移植 kernel 数学与对齐/融合逻辑，严禁搬运 `rawpy`/LibRaw 读取层；`colour-demosaicing` 等第三方 Python 依赖许可不随本仓 MIT 自动覆盖，需另行核查 |
| **HDRNet**（Gharbi） | SIGGRAPH 2017 | 双边网格低分辨率推理、全分辨率 slicing 应用，极适合移动端局部增强 | `google/hdrnet`（**Apache-2.0**） | Shader slicing 轻量；小网络可跑 NPU | ✅ 可直接使用 |
| **Fast Local Laplacian / Halide `local_laplacian` & `camera_pipe`** | Aubry 2014 / Halide apps | 无光晕局部色调增强与完整 RAW→RGB 参考管线 | Halide（**MIT**） | Halide AOT 生成 ARM/Vulkan/OpenCL | ✅ 可直接使用 |
| **Exposure Fusion**（Mertens） | 2007 | 成本最低的多虚拟曝光金字塔局部色调映射 | 公开算法 | GLSL 金字塔着色器 | ✅ 普通模式 LTM 首选 |
| **FFCC**（Barron，Google） | CVPR 2017 | 毫秒级频域卷积全局 AWB（UV 直方图 + 傅里叶卷积） | [`google/ffcc`](https://github.com/google/ffcc)（已归档仓库）：[LICENSE](https://github.com/google/ffcc/blob/master/LICENSE) 原文为 **Apache License 2.0**；核心 `.m` 源码（如 [`Train.m`](https://github.com/google/ffcc/blob/master/Train.m)）逐文件带 `Copyright 2017 Google Inc.` Apache-2.0 头（抽查 `internal`/`scripts` 等 40 个 `.m` 文件均含 Apache 头） | 官方代码是 **MATLAB 训练/调参工具箱**（非可直接编进 Android 的 Kotlin/C++ 库）；训练依赖外部 `minFunc`（Mark Schmidt，不在仓内、不受本仓 LICENSE 覆盖）；推理只需 UV 直方图构建与频域卷积/查表 | ✅ **核心算法源码可直接移植**（按 Apache-2.0 保留版权/许可头并同步 `REUSE.toml`，移植推理算法需改写为 Kotlin/C++/GLSL）；外部 `minFunc` 训练库及仓内 `.mat`/数据集样本许可不在此结论内，禁止打包进 APK |
| **Integral FFCC（IFFCC）**（Wenjun Wei 等） | CVPR 2025（arXiv:2502.03494） | 积分 UV 直方图 + 并行傅里叶卷积估计多光源空间平滑光照图 | **未找到官方公开代码仓库**：arXiv 摘要页与官方论文 PDF（[arXiv:2502.03494](https://arxiv.org/abs/2502.03494)）均未给出代码链接；GitHub 检索无作者官方 IFFCC 仓（`google/integral-ffcc` 返回 404）。注：作者为 Wenjun Wei、Yanlin Qian 等，并非 Barron/Google 官方出品，无官方 LICENSE 可核查 | 论文数学（积分直方图 + FFT 卷积）可独立推导并用 Kotlin/C++/GLSL 实现 | ⚠️ **仅可净室参考**：官方代码未发布，代码许可证仍无法核实；仅允许按公开论文原理独立实现，不得搬运许可证不明的第三方复现代码 |
| **NTIRE 2026 Efficient Burst HDR & Restoration** | CVPRW 2026 | 9 帧错位多曝光 RAW 合成，预算 ≤5M 参数 / ≤100 GFLOPs @768×1536；前列方案如 Tysl（第 1 名，41.556 dB，2.32M）、DeepTrans（第 2 名，41.554 dB，3.51M）、CoGRaM（第 3 名 **SimonLarsen** 队方案，1.89M，置信度合并） | ① 起始工具包 [`Eve-ctr/RawFusion`](https://github.com/Eve-ctr/RawFusion)（官方报告唯一给出的代码链接）：全树核查 **无 LICENSE 文件**（GitHub `license` 为 null），[README](https://github.com/Eve-ctr/RawFusion/blob/main/README.md) 无许可授权且规定训练数据集不得外传或另作他用，源码无开源许可头；② 报告未给 Tysl / DeepTrans / CoGRaM 代码链接（PDF 全文仅出现 RawFusion 仓库链接）；自述为 DeepTrans 团队代码的公开仓 [`gzzzzzz781/NTIRE2026-DeepTrans`](https://github.com/gzzzzzz781/NTIRE2026-DeepTrans)（含 `Model_03_RawNet.py`）经全树核查同样 **无 LICENSE**、无源码头声明；③ 未找到 Tysl 官方模型代码仓或 SimonLarsen 2026 CoGRaM 代码仓（作者名下仅有 2025 旧提交仓 `SimonLarsen/ntire2025_rawfusion_submission` 且无 LICENSE） | 模型架构本身为 PyTorch 神经网络，参数量适合评估 NPU int8 量化部署，但无许可代码/权重不可直接打包 | ❌ **现有公开代码不可直接复制**：RawFusion、公开 DeepTrans 仓等因无 LICENSE（法律上默认保留全部版权）不可复制源码、脚本或权重；竞赛训练数据集另受“禁止共享/另作他用”限制，不得用于自训商业模型。仅可按[官方报告](https://openaccess.thecvf.com/content/CVPR2026W/NTIRE/papers/Park_NTIRE_2026_Challenge_on_Efficient_Burst_HDR_and_Restoration_Datasets_CVPRW_2026_paper.pdf)描述净室设计并自行准备合规数据训练。⚠️ Tysl 官方源码及 DeepTrans / CoGRaM 预训练权重未见带许可证的公开发布，若未来单独放出需重审 LICENSE 与第三方骨干（HiT-SR / RapidFlow 等）授权 |
| **MAI 2026 移动端系列挑战** | arXiv:2611.05008（Learned ISP）/ 2611.00974（FullHD 降噪）/ 2611.05024（RGB 增强）/ 2611.00963（NPU 4K SR） | 学习式 ISP 在骁龙 8 Elite Gen5 Adreno / 天玑 9500 上 5MP RAW→RGB **<100 ms**；另有 FullHD 降噪、RGB 照片增强与 NPU 4K SR | 四篇官方报告（[2611.05008](https://arxiv.org/abs/2611.05008)、[2611.00974](https://arxiv.org/abs/2611.00974)、[2611.05024](https://arxiv.org/abs/2611.05024)、[2611.00963](https://arxiv.org/abs/2611.00963)）与 [MAI 2026 官网](https://ai-benchmark.com/workshops/mai/2026/)仅给出模型转换脚本仓 [`aiff22/MAI-2025-Workshop`](https://github.com/aiff22/MAI-2025-Workshop)，未给出各队模型代码仓库。已核查该脚本仓（仅 README + 3 个转换脚本）**无 LICENSE**，且 [`pytorch_to_tflite.py`](https://github.com/aiff22/MAI-2025-Workshop/blob/main/pytorch_to_tflite.py) 头部明确声明 `Copyright 2025 by Andrey Ignatov. All Rights Reserved.` | 参赛模型面向 LiteRT / TFLite 移动端推理设计，但官方报告未提供各队模型工程与 LICENSE | ⚠️ **仅可净室参考网络架构与训练思路并自行训练**：转换脚本明确 All Rights Reserved 且无开源 LICENSE，❌ 严禁复制；各队 MAI 2026 模型源码与权重未见官方开源发布，许可证无法核实。自研训练时不得使用授权不明的挑战数据集（如 UltraISP、DPED 等）充当商用闭源训练集，需先单独确认数据集许可 |
| **bjzhou/PhotonCamera** | 开源社区 | Android 多帧叠加工程实践 | **Apache-2.0**（但需警惕其历史混合目录，参考前人工审查） | Android 原生 | ✅ 可借鉴工程思路 |
| **GPL / AGPL 禁区清单** | — | Burst Photo（`hdr-plus-swift`）、`amonod/hdrplus-python`（IPOL 2021/336 同源，已核实为 AGPL-3.0）、`f0enix/motioncam`、`eszdman/PhotonCamera` | **GPL / AGPL-3.0** | — | ❌ 严禁复制代码，仅作原理阅读（AGPL-3.0 传染力更强，同样严格禁用） |

---

## 4. 普通模式（Snap）与专业模式（Director）分级增益架构

核心原则：**快门立即返回、预览零卡顿、后台流水线处理、ADPF 温控闭环动态调节帧数与分辨率**。

```mermaid
flowchart LR
  ZSL["ZSL RAW 环形缓冲（快门前采集）"] --> SEL["参考帧选择（锐度 + 陀螺仪）"]
  SEL --> ALN["GPU Bayer 分块金字塔对齐"]
  ALN --> MRG["GPU 鲁棒合并（Wiener / 按像素）"]
  MRG --> HL["高光重建（色度保持）"]
  HL --> DEM["GPU 去马赛克 1 次（专业可选 MFSR）"]
  DEM --> LTM["局部色调映射（Exposure Fusion / Fast LLF）"]
  LTM --> BAKE["GPU FP16 烘焙（统一 LUT + Recipe）"]
  BAKE --> OUT["全分辨率 JPG/HEIF + 合成线性 DNG"]
```

| 维度 | 普通模式（Snap：“拍了就好看”） | 专业模式（Director：“可控、上限更高”） |
|---|---|---|
| **帧数策略** | 4–8 张 ZSL 短帧（同曝光，欠曝约 −1 EV 保高光） | 6–15 张短帧 + 1–3 张快门后长帧（HDR+ with Bracketing） |
| **对齐与合并** | HDR+ 分块对齐 + 频域 Wiener 合并 | 同左 + 按像素空间鲁棒权重（抑制运动鬼影），开放合并强度调节 |
| **去马赛克 / 超分** | GPU 去马赛克（Halide `camera_pipe` 风格） | 可选 **Handheld MFSR**（Wronski），追求 2× 细节或更锐利全分辨率 |
| **高光处理** | 自动色度保持高光重建 | 高光重建 + 长短帧融合，可调强度 |
| **局部色调映射** | Exposure Fusion 自动融合，偏自然克制 | Fast LLF，提供局部对比度、细节与阴影提亮滑杆，可关闭 |
| **白平衡** | HAL AWB + 轻量 AWB 精修（待 `ALG-11` 落地） | 手动 K 值优先，可选关闭精修 |
| **暗光 / 夜景** | Android 15 Low Light Boost AE（若设备支持 `⚠️`）+ 多帧 | **夜景模式**：陀螺仪 + 帧差运动测光决定帧数与单帧曝光（Night Sight 级） |
| **输出格式** | 全分辨率 JPG / HEIF | + **合成后的线性 DNG**（“计算 RAW”），便于 Lightroom 二次精修 |
| **耗时目标（`⚠️` 需真机实测）** | 快门 <100 ms 返回；后台出图 ≤1 s | 后台 1–3 s；夜景允许更长但必须显示进度 |
| **预期画质增益（经验估计）** | 噪声约按 √N 下降（N=6 时理论上约 +7.8 dB SNR）；动态范围 +1~2 EV；伴随成片从 3MP 恢复至 12/50MP | 动态范围 +2~3 EV；极暗光可用性大幅提升；MFSR 带来可感知细节增益 |

---

## 5. 骁龙 8 Elite（Z70U）硬件加速与控温降耗映射

| 硬件单元 | 承担任务 | 提速 / 降温机制 | 落地路径 |
|---|---|---|---|
| **Adreno 830 GPU**（GLES 3.1 Compute / Vulkan） | 对齐、合并、去马赛克、局部色调映射、LUT/Recipe FP16 烘焙 | 高度数据并行任务能效远优于 CPU，消除 Kotlin 单线程循环与 CPU Adobe Stage3 瓶颈 | 先复用已有 `RawFloatTextureTransfer` / `RawGlesProgram`；中期引入 Halide AOT 生成 Vulkan/OpenCL |
| **Hexagon NPU**（LiteRT QNN Accelerator） | **仅运行小模型**：深度估计、人脸/分割、轻量 AWB、未来小参数残差精修 | 官方资料称较 CPU 最高可达百倍级加速、较 GPU 约 10×（取决于算子）；推荐 int8 权重 / int16 激活。注意避免持续满载大模型（公开报告显示 8 Elite NPU 长时间运行 VLM 可达 107°C / 机身 69°C 并触发降频） | AOT 编译 + 可选 Play on-device AI / 离线包分发；由 `DepthEstimator` 率先试点迁移 |
| **ISP / HAL** | 3A、镜头阴影校正（LSC）、ZSL 环形缓冲、硬件 JPEG/HEIF 编码 | 固定功能硬件单元，几乎不占用 CPU/GPU 算力与热预算 | 复用现有 ZSL/LSC；`⚠️` 在 Z70U 上探测 `REPROCESSING` 与 YUV/PRIVATE 重处理能力 |
| **Low Light Boost AE**（Android 15） | 极暗光取景与预览亮度提升 | 由 HAL 内部完成，无需应用侧额外逐帧提亮 | `CONTROL_AE_MODE_ON_LOW_LIGHT_BOOST_BRIGHTNESS_PRIORITY`（`⚠️` 需探测设备支持） |
| **ADPF 温控与性能提示** | 热余量闭环调度器 | 在热余量下降时平滑缩减帧数（8→4→单帧+空域降噪）、关闭 MFSR、降低 LTM 金字塔层数，避免撞温度墙断崖式卡顿 | 接入 `getThermalHeadroom`、`AThermalHeadroomThreshold`（NDK）与 `PerformanceHint` |
| **LPDDR5X 内存** | Burst 帧缓冲 | 50MP RAW16 单帧约 100 MB，8 帧约 800 MB；合理分档可控制内存带宽与能耗 | 普通模式优先使用 binning 12MP RAW 或分块流式合并；50MP 全量合并默认仅在专业模式按需启用 |

**比 GCam 更快更凉的 4 条架构原则：**
1. **Bayer 域先合并、只去马赛克一次**：避免“逐帧去马赛克后再合并”，总计算量降至约 1/N。
2. **利用快门前 ZSL 环形缓冲**：按下快门即刻截取已有短帧，消除“按下干等 5 秒”。
3. **GPU / NPU 异构卸载**：CPU 仅承担轻量调度与状态机，避免超大核长期满载发热。
4. **ADPF 热余量闭环**：以动态预算替代写死的重算管线，持续连拍仍保持机身可控温度。

---

## 6. 分阶段版本路线图与验收标准（DoD）

| 阶段 / 版本 | 核心交付项 | 对应问题编号 | 验收标准（Definition of Done） |
|---|---|---|---|
| **Phase 0：`0.2.3-alpha`**<br/>前置探测与工程清障 | ① 修复/清理 3 个损坏的 `androidTest` 并在 CI 增加 `compileDebugAndroidTestKotlin`；② 清理孤儿文件 `BokehPassTiming.kt`；③ `handleCapturedPhoto` 增加多帧路径防覆盖前置保护；④ Lab 诊断页新增 Z70U 硬件能力自检与 JSON 导出（RAW 尺寸/CFA、ZSL、REPROCESSING、Low Light Boost AE、ADPF Headroom、各阶段耗时） | `ENG-01`、`ENG-02`、`GAP-06`、`ALG-02`（前置保护） | 全模块单测、`assembleDebug`、`assembleRelease`（R8）、合规门禁全绿；`compileDebugAndroidTestKotlin` 通过（无损坏用例）；真机导出一份完整的 Z70U 硬件能力报告 JSON |
| **Phase 1：`0.3.0-alpha`**<br/>计算摄影底座与 GPU 主管线 | ① 接入已有 GLES 3.1 Compute / Burst 脚手架实现 **HDR+ Lite**（ZSL 4–6 帧，Bayer 分块对齐 + Wiener 合并，先合并后写盘）；② 解除 2048 / 2800 硬截断输出全分辨率；③ GPU FP16 烘焙替代 Kotlin 单线程 8-bit `bakeBitmap`；④ 色度保持高光重建；⑤ 降噪职责迁移为多帧时域为主 | `ALG-01`、`ALG-02`、`ALG-03`、`ALG-04`、`ALG-06`、`ALG-07`、`ALG-09`、`GAP-01` | 普通模式默认 4–6 帧 ZSL 合并跑通且快门立即返回、后台出图；RAW 伴随 JPG 与 Studio 导出不再硬截断于 2048/2800；无 Kotlin 逐像素主循环；高光测试图无硬平顶偏色；零丢图 + 合规门禁全绿 |
| **Phase 2：`0.3.5-alpha`**<br/>LTM、GPU 去马赛克、WYSIWYG 与温控闭环 | ① GPU Exposure Fusion 局部色调映射（默认模式）；② GPU 去马赛克替代热路径中的 Adobe Stage3 CPU 串行互斥锁；③ 统一预览与成片的调色及颗粒 Shader 公式并新增像素级回归测试；④ 接入 ADPF `getThermalHeadroom` + `PerformanceHint` 自动减帧降级 | `ALG-05`、`ALG-08`、`ALG-12`、`ALG-13` | 逆光样张亮/暗部同步改善且无明显光晕；Adobe `gDngSdkMutex` 退出默认拍照热路径；预览与成片 WYSIWYG 回归误差在设定阈值内；模拟/真机热余量下降可触发帧数与金字塔层数自动降级 |
| **Phase 3：`0.4.0-alpha`**<br/>专业模式深度增益 + Hexagon NPU | ① HDR+ with Bracketing 长短曝光包围融合；② Night Sight 级运动测光夜景（陀螺仪 + 帧差）；③ Handheld MFSR（Wronski MIT 移植 GLSL/Vulkan）；④ 合成线性 DNG（计算 RAW）与 Fast LLF 专业调节滑杆；⑤ `DepthEstimator` 试点接入 LiteRT QNN NPU；⑥ 核实许可后的轻量 AWB 精修 | `GAP-02`、`GAP-03`、`GAP-04`、`GAP-05`、`ALG-10`、`ALG-11` | 专业模式全套进阶开关可用且可关闭/回退；合成线性 DNG 可被外部标准软件正常打开；NPU 路径实测能效优于 CPU/GPU 回退；引入任何新第三方代码均通过许可证与 `REUSE.toml` 审查 |
| **Phase 4：`0.5+`**<br/>轻量化神经计算摄影前沿 | 评估并试点 NTIRE 2026 ≤5M 参数级多帧 RAW 残差精修模型与 MAI 2026 级移动端学习式 ISP / 降噪 | 画质上限探索 | 完成 Z70U 传感器标定数据采集、量化精度验证与长时发热压力测试 |

---

## 7. 待真机验证项与风险登记簿（`⚠️`）

| 风险 / 未核实项 | 影响范围 | 缓解与验证方式 |
|---|---|---|
| Z70U 的 `RAW_SENSOR` 实际输出规格：是 50MP Quad-Bayer 还是 HAL binning 后的 12.5MP？Bayer CFA 排列及黑/白电平表现如何？ | `ALG-01`、`ALG-03`、内存预算 | 在 `0.2.3-alpha` 诊断面板中读取 `CameraCharacteristics` 与真实 DNG 样本确认 |
| Z70U Camera2 ZSL 环形缓冲实际深度及连续 RAW 采集掉帧/带宽表现 | `GAP-01`、`ALG-01` | 真机压力测试 4/6/8/12 帧 burst，统计丢帧率与快门响应延迟 |
| Z70U 是否支持 `REQUEST_AVAILABLE_CAPABILITIES_YUV_REPROCESSING` / `PRIVATE_REPROCESSING` 与 Android 15 `CONTROL_AE_MODE_ON_LOW_LIGHT_BOOST_BRIGHTNESS_PRIORITY` | §4 暗光模式、§5 ISP 卸载 | 在 `0.2.3-alpha` 硬件探测报告中显式输出布尔能力与可用范围 |
| ADPF `getThermalHeadroom` / `AThermalHeadroomThreshold` 在 Z70U 固件上的返回值有效性、波动与温控响应曲线 | `ALG-13` | 真机连续抓拍 30–60 张记录温度余量与降级动作日志 |
| 50MP × N 帧的内存峰值（约 100 MB/帧）与分阶段真实端到端耗时 | `0.3.0-alpha` 稳定性与耗时目标 | 区分 12MP 普通模式与 50MP 专业模式分块流式合并；上线前以实测耗时替换本文目标估值 |
| 外部开源代码许可证已核实项（原始 LICENSE / 源码包链接见 §3）：`google/ffcc` 核心 `.m` 源码为 Apache-2.0（不含外部 minFunc 与数据集）；IPOL art/460 / `Jamy-L/Handheld-Multi-Frame-Super-Resolution` 为 MIT；IPOL art/336 与 `amonod/hdrplus-python` 为 **AGPL-3.0-or-later / AGPL-3.0**（附 US9077913B2 专利提示）；`Eve-ctr/RawFusion`、公开 `NTIRE2026-DeepTrans`、`aiff22/MAI-2025-Workshop` 均无 LICENSE（后者明确 All Rights Reserved） | `ALG-11`（FFCC）、`GAP-04`（MFSR）、`0.4.0-alpha` / `0.5+` 合规选型 | 已核实部分的许可边界已明确：FFCC / MIT kernel 移植时须保留原始版权头与许可文本并同步 `REUSE.toml`；AGPL/GPL、无 LICENSE（默认保留版权）代码一律不复制；`rawpy`（LibRaw）严禁作为依赖引入，仅可移植核心算法数学 |
| ⚠️ 仍无法核实许可证的外部代码：Integral FFCC（arXiv:2502.03494，Wenjun Wei 等）官方代码未公开；MAI 2026 四赛道（2611.05008 / 2611.00974 / 2611.05024 / 2611.00963）各队模型源码与权重未在官方报告/官网给出开源仓库；NTIRE 2026 Tysl 官方模型代码及 DeepTrans / CoGRaM 权重无已核实公开许可 | `ALG-11`、`0.4.0-alpha`、`0.5+` | 官方代码未发布则无 LICENSE 可核：仅允许依据公开论文数学与网络结构做净室重写（clean-room）并自行准备有授权的数据训练；若未来官方发布代码，须在引入前取得原始 LICENSE 原文并逐文件核查版权头，未获宽松许可前不得并入仓库 |
| 开发环境离线编译 `androidTest` 时曾遇到 Maven Central `429 Too Many Requests` | `ENG-01` 验证 | 错峰重试或依赖 Gradle 本地缓存/CI 端执行完整 `compileDebugAndroidTestKotlin` |
