<!-- SPDX-FileCopyrightText: 2026 AgentKamera Contributors -->
<!-- SPDX-License-Identifier: Apache-2.0 -->

# AGENTS.md — 双 Agent 协同开发规范（Antigravity × Kimi Claw）

本文件规定 **Antigravity** 与 **Kimi Claw** 在开源公开仓库 `BQGZZ/agentcam-kamera`（Apache-2.0）上并行协作的目录导航、合规红线、分支规则、分工边界与 PR 验收标准。任何 Agent 在修改代码前必须先读完本文件。

---

## 1. 仓库导航地图

| 文档 | 内容与用途 |
|---|---|
| [`README.md`](README.md) | 项目概述、`0.2.3-alpha` 基线、CI 状态徽章与同款构建命令 |
| [`ARCHITECTURE.md`](ARCHITECTURE.md) | 整体四层架构图、8 模块依赖图、预览/拍照双链路数据流、8 大相机技术域全景与迭代矩阵 |
| [`ROADMAP.md`](ROADMAP.md) | 23 项问题总账（`ALG-01`~`13` / `GAP-01`~`06` / `ENG-01`~`04`）、开源合规选型矩阵、骁龙 8 Elite 映射与验收标准 |
| [`AGENT_CHARTER.md`](AGENT_CHARTER.md) | **托管最高纲领与所有者拍板产品定稿**（托管凌驾一切、滤镜/色彩预设/配方/拍摄档位名词唯一口径、场景意图归托管与 C1/C2 快照定位、多图风格提炼与后加工分享生态、硬件断链与包体审计优先级、模式独立与存储阅览；产品方向与顺序冲突时以此为准） |
| [`UPSTREAM_AUDIT.md`](UPSTREAM_AUDIT.md) | 上游净室审计与保留的宽松许可组件清单 |
| [`REUSE.toml`](REUSE.toml) | Apache-2.0 与第三方 SPDX 许可元数据 |
| [`.github/workflows/android-build.yml`](.github/workflows/android-build.yml) | GitHub Actions 合规门禁、`androidTest` 编译、全模块单测、Debug + Release R8 构建与 `depth.tflite` 检查 |

---

## 2. Apache-2.0 合规与安全红线（不可违反）

1. **严禁引入任何 GPL / 闭源 / 遥测 / 计费组件**：禁止复制 Burst Photo（`hdr-plus-swift`）、`amonod/hdrplus-python`、`f0enix/motioncam`、`eszdman/PhotonCamera` 等 GPL 代码（仅可阅读论文与原理做净室重写）；禁止引入 CI 黑名单中的依赖与高危权限（`libraw`、`spektrafilm`、`fotufilm`、`bugly`、`billingclient`、`media3`、`APPLE_DEPTH_PRO_2`、`mgc_denoise_static`、`mgc_eis_reconstruction`、`libagc`、`libgcastartup`、`libLrAndroid`、`phocus_glsl`、`REQUEST_INSTALL_PACKAGES`、`MANAGE_EXTERNAL_STORAGE`）。
2. **MIT / Apache-2.0 / BSD 组件**：引入前必须逐文件确认许可证头，并同步更新 [`REUSE.toml`](REUSE.toml) 标注来源与版权。
3. **SPDX 文件头**：新增 Markdown / 独立文档文件需包含 Apache-2.0 SPDX 注释；新增源码遵循对应目录的 `REUSE.toml` 声明。
4. **零泄露原则**：禁止向仓库提交任何 API Key、Token、签名 keystore 或个人隐私数据；禁止绕过 `OfflineGateInterceptor` 添加非授权外联请求。
5. **诚实标注**：凡未在真机 **Nubia Z70 Ultra** 或上游源码最终核实的结论，必须在文档或 PR 中显式标注 `⚠️`。

---

## 3. Git 分支、Issue 与防冲突规则

1. **严禁直接 push 到 `main`**：所有改动必须从最新 `main` 拉出特性分支并通过 Pull Request 合并（`main` 已开启分支保护）。
2. **分支命名规范**：
   - Antigravity：`agy/<编号或主题>-<简述>`（例如 `agy/alg01-hdr-plus-lite`）
   - Kimi Claw：`kimi/<编号或主题>-<简述>`（例如 `kimi/eng01-cleanup-androidtest`）
3. **1 个 Issue = 1 个 PR**：认领前在 Issue 留言标明负责方，避免两个 Agent 同时修改同一个 Issue 或同一批重叠文件。
4. **大文件改动约束**：未经用户显式授权，禁止整文件重写万行级 [`Camera2Controller.kt`](app/src/main/java/fam/agentcam/kamera/camera/Camera2Controller.kt) 或大规模重构无关模块；优先新增独立文件并做最小化接入。
5. **同步前先拉基线**：开分支前必须先 `git fetch origin main` 拉取最新 `main` 并确认没有冲突的开放 PR；合入 `main` 后再开启下一项关联任务。
6. **储备模块保护（防误删红线）**：`AGENT_CHARTER.md` §8.4 与 `ROADMAP.md` `ENG-07` 列出的 A 类储备模块——包括新托管核心（`HostTotalCorrector`、`ContinuousHostMachine`）、多帧/高光参考与黄金向量类、`ALG-09` GLES 脚手架（`GlesGpuScheduler`、`RawBurstFrame` 等）、多图风格提炼种子（`LutGenerator`、`LocalImageAnalyzer`）以及带 `src/test` 单测的参考工具类——即使当前主界面尚未调用也**严禁按“孤儿文件”删除**；执行孤儿清理前必须先对照保留清单。
7. **产品名词统一口径**：写代码或改 UI 文案时按 `AGENT_CHARTER.md` §1.2 执行，不再用“预设”同时指硬件档位与色彩配方；拍摄档位不含色彩参数、动态“防爆片”归托管。
8. **自动合并权限边界**：Kimi 已获仓库所有者授权——在其负责的 PR 满足 **CI 全绿、无 `.github/workflows/` 变更、完全符合本规范** 时，可直接以 **squash** 方式合并（配合仓库自动删除已合并分支）并在检查点向用户汇报，无需等待 Antigravity 代合。

---

## 4. 双 Agent 分工边界

| 负责方 | 擅长与推荐承担范围 | 原因与权限边界 |
|---|---|---|
| **Kimi Claw**（云端持续在线，省主线额度） | ① 纯 Kotlin 数据结构、算法参考实现、黄金测试向量与 JVM 单元测试<br/>② 无 workflow 改动的清理任务与文档同步<br/>③ 外部论文/仓库许可证核查与代码只读审查<br/>④ PR/CI 巡检，以及自身绿色合规 PR 的直接 squash 合并 | 云端沙盒不含 Android SDK/NDK 29，且 **GitHub OAuth token 固定不含 `workflow` scope（改 `.github/workflows/` 必报 `403 insufficient scopes`，不可分派 workflow 改动给 Kimi）** |
| **Antigravity**（本机已装 JDK 21 + SDK 36 + NDK 29） | ① **所有 `.github/workflows/` CI 配置文件改动（专属权限）**<br/>② C++ / JNI / NDK / Adobe DNG SDK / GLES 3.1 Compute Shader 研发<br/>③ 多帧合并、GPU 去马赛克、FP16 烘焙、ADPF 温控与 NPU 集成<br/>④ Debug/Release R8 编译、16KB ELF 对齐校验、真机标定与 APK 打包交付 | 持久化 VM + 完整 NDK 29 工具链 + `workflow` 写权限，重度原生编译与 CI 维护闭环效率最高 |

> 超大文件改动协议补充（2026-12-28 确认）：Kimi 云端 MCP 推送接口一次只能提交完整文件文本，无法安全整文件上传 480KB 的 `Camera2Controller.kt`（同时受第 3.4 条约束）。此类文件需要改动时，由 Kimi 交付经单测验证的独立模块 + 本地 `git apply --check` 实测通过的 `.patch` 补丁（附在 Issue 并传交接渠道），由本地 Antigravity 在最新 `main` 上套用补丁并提 PR，双方不得卡死等待。

> 注意：公开仓库使用标准 runner（`ubuntu-latest`）时 GitHub Actions 分钟免费，但 Free 账户的 Artifact 存储上限仍为 **500 MB**（且公开后日志与产物均对外可见），请勿反复推送无意义空提交或提交任何敏感数据。

---

## 5. 验证与 PR 验收标准（Definition of Done）

所有 PR 在请求合并前必须满足：

1. **合规门禁通过**：`.github/workflows/android-build.yml` 中的 `Compliance hygiene gate` 检查通过。
2. **CI 全绿**：`Build Debug APK, Run Unit Tests & Compliance Gate` 检查通过（含 `:app:compileDebugAndroidTestKotlin`）。
3. **本地/CI 命令参考**：
   ```bash
   ./gradlew testDebugUnitTest :app:compileDebugAndroidTestKotlin :app:assembleDebug :app:assembleRelease --no-daemon
   ```
4. **PR 描述必备字段**：
   - 关联 Issue 编号（如 `Closes #1`）与 `ROADMAP.md` 条目编号；
   - 修改文件清单与最小改动说明；
   - 已运行并通过的检查结果；
   - 明确列出仍需真机验证或未核实项（标注 `⚠️`）。
