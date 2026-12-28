<!-- SPDX-FileCopyrightText: 2026 AgentKamera Contributors -->
<!-- SPDX-License-Identifier: Apache-2.0 -->

# Kamera (`fam.agentcam.kamera`)

[![Kamera CI](https://github.com/BQGZZ/agentcam-kamera/actions/workflows/android-build.yml/badge.svg)](https://github.com/BQGZZ/agentcam-kamera/actions/workflows/android-build.yml)

An offline-by-default, Apache-2.0 Android camera built on Camera2 with dual DNG+JPG capture, exploring computational photography. Human-directed and co-developed with AI coding agents.

Kamera 是一款基于原生 Camera2 接口、默认离线运行的开源 Android 相机，支持 RAW（DNG）与 JPG 双格式拍摄，围绕色彩还原、可控后期与移动端多帧计算摄影进行工程实践。

## 项目目标

- **纯净、可控的拍摄底座**：不依赖厂商预设滤镜栈，默认关闭网络外联，不含统计埋点、付费解锁或闭源逆向提取的组件与色彩资产。
- **完整的 RAW 记录与色彩管线**：保留传感器原始信息与镜头校准数据，提供一致的取景与后期调色基础，兼顾即拍即用与专业二次调整。
- **端侧计算摄影探索**：在移动 GPU 与端侧推理硬件上探索多帧降噪、动态范围扩展与色彩科学算法，坚持以宽松许可证（Apache-2.0）进行合规净室实现。

## 工程构成

### 协作与质量保障

本工程由人类维护者把控方向与验收标准，AI 编码 Agent 分工协作实现：本地 Agent 负责底层原生图像处理、图形接口接入、CI 配置与真机调试；云端 Agent 负责算法原型、单元测试、许可证核查与文档维护。所有改动均经分支与 Pull Request 合入 `main`，自动化门禁（许可证黑名单检查、单元测试、多形态安装包构建）通过后方可合并，规范详见 [`AGENTS.md`](AGENTS.md)。

### 技术方向与模块结构

技术上采用 **Kotlin + 原生 C++ + OpenGL ES（含计算管线）** 的分层组合：上层负责交互、设备控制与数据管理，底层负责高通量图像像素处理与并行计算，界面预览与滤镜处理在 GPU 上完成。

仓库按职责拆分为八个模块：应用装配与硬件入口、拍摄与存储可靠性、色彩科学、拍摄辅助决策、通用设置、滤镜/配方扩展接口，以及取景界面与后期界面两个功能模块。详细架构图与数据流见 [`ARCHITECTURE.md`](ARCHITECTURE.md)。

### 平台与数据边界

面向 Android 11 及以上 64 位 ARM 设备，目标验证机型为 Nubia Z70 Ultra（骁龙 8 Elite 平台）。必需的运行时权限仅为相机权限，位置权限按需申请；网络能力默认被离线门禁拦截，仅在用户主动开启外部扩展服务时放行。

## 当前进度

当前处于早期 Alpha 阶段（`0.2.3-alpha`）：

- **基础拍摄链路已就绪**：已实现 Camera2 硬件控制、单帧 RAW+JPG 双格式同步记录与防丢原子落盘、RAW 解码显影、色彩矩阵校准与镜头几何修正、色调映射与 3D LUT 风格调色，以及实时取景预览和非破坏性后期调整界面。
- **端侧辅助与工程加固已合入**：已实现基于轻量端侧模型的人脸/景深分析与拍摄参数建议；近期完成了自动化测试与构建门禁修复、多帧暂存防覆盖保护，以及面向目标机型的硬件能力自检与报告导出功能（真机数据核验进行中 `⚠️`）。
- **多帧算法处于“参考就绪、待接入”阶段**：多帧连拍的参数配置与温控分档、按拜耳阵列规律的分块网格规划、降噪融合权重，以及高光区域色彩恢复算法，均已形成纯代码参考实现和配套单元测试，尚未接入 GPU 出片主链路。现阶段按下快门仍以单帧输出为主。

## 参考与引用

本工程坚持清晰的来源与许可证边界，完整清单与核查链接见 [`UPSTREAM_AUDIT.md`](UPSTREAM_AUDIT.md)、[`REUSE.toml`](REUSE.toml) 与 [`ROADMAP.md`](ROADMAP.md) 相关章节：

- **代码上游**：基于 Apache-2.0 开源项目 [`bjzhou/PhotonCamera`](https://github.com/bjzhou/PhotonCamera) 一次性派生并进行模块化重构，保留原贡献者版权。
- **原生与平台依赖**：随包使用 Adobe DNG 官方解码套件与开源 JPEG 编码库（均遵循各自原始许可证），其余界面、存储与端侧模型推理组件来自主流 Apache-2.0 生态。
- **算法思路来源**：多帧对齐合并、包围曝光、运动测光、多帧超分、局部色调映射与自动白平衡等方向参考了公开学术论文及宽松许可证（MIT / Apache-2.0）的算法思想，按净室原则独立实现，不复制限制性许可代码。
- **明确禁区**：严禁引入 GPL / AGPL / LGPL 传染协议代码、RAW 解码黑名单库、无许可证授权的源码与模型权重，以及逆向提取自商业相机的闭源二进制和色彩数据，CI 已配置自动拦截。

## 版本路线

后续迭代围绕“单帧打底 → 多帧计算摄影 → 画质与功耗平衡 → 专业模式上限”推进。各阶段详细定义与验收标准见 [`ROADMAP.md`](ROADMAP.md)（表中方向为概要概括，性能与画质指标均为设计目标而非实测结果）：

| 阶段 | 方向目标 | 当前状态 |
|---|---|---|
| `0.2.3-alpha` | 工程测试与构建加固、多帧写入保护、目标机型硬件能力摸底 | 代码已合入，真机核验收尾中 |
| `0.3.0-alpha` | 打通多帧拜耳域对齐合并与色度保持高光重建，启用 GPU 并行计算与全分辨率输出 | 参考算法就绪，待 GPU 接入 |
| `0.3.5-alpha` | 局部明暗对比度增强、预览与成片色彩高度一致、按机身发热余量动态调节计算负载 | 规划中 |
| `0.4.0-alpha` | 长短曝光包围融合、暗光长曝策略、多帧超分辨率、可后期调整的多帧 RAW 输出与 NPU 加速试点 | 规划中 |
| `0.5+` | 探索端侧轻量化学习式图像处理、广色域影像格式与自定义扩展生态 | 远期探索 |

## 构建与测试

需要 JDK 21、Android SDK 36、NDK 29 与 CMake 3.22。执行以下命令可运行单元测试并构建 Debug 与 Release 包：

```bash
./gradlew testDebugUnitTest :app:compileDebugAndroidTestKotlin :app:assembleDebug :app:assembleRelease --no-daemon
```

Debug 包带有独立的测试应用后缀（`fam.agentcam.kamera.debug`），可与正式版共存安装；Release 包默认启用代码压缩，正式签名需在本地单独配置。

## 文档与许可证

更多设计与过程文档见 [`AGENT_CHARTER.md`](AGENT_CHARTER.md)（托管最高纲领与产品定稿）、[`ARCHITECTURE.md`](ARCHITECTURE.md)（架构）、[`ROADMAP.md`](ROADMAP.md)（问题与路线）、[`UPSTREAM_AUDIT.md`](UPSTREAM_AUDIT.md)（上游审计）与 [`AGENTS.md`](AGENTS.md)（协作规范）。

项目自有代码与文档采用 [Apache License 2.0](LICENSE)（见 [`REUSE.toml`](REUSE.toml)）；上游与第三方组件遵循各自原始许可证。
