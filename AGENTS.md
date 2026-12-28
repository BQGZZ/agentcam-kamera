<!-- SPDX-FileCopyrightText: 2026 AgentKamera Contributors -->
<!-- SPDX-License-Identifier: Apache-2.0 -->

# AGENTS.md — 双 Agent 协同开发规范（Antigravity × Kimi Claw）

本文件规定 **Antigravity** 与 **Kimi Claw** 在私有仓库 `BQGZZ/agentcam-kamera` 上并行协作的目录导航、合规红线、分支规则、分工边界与 PR 验收标准。任何 Agent 在修改代码前必须先读完本文件。

---

## 1. 仓库导航地图

| 文档 | 内容与用途 |
|---|---|
| [`README.md`](README.md) | 项目概述、`0.2.2-alpha` 基线与 CI 同款构建命令 |
| [`ARCHITECTURE.md`](ARCHITECTURE.md) | 整体四层架构图、8 模块依赖图、预览/拍照双链路数据流、8 大相机技术域全景与迭代矩阵 |
| [`ROADMAP.md`](ROADMAP.md) | 23 项问题总账（`ALG-01`~`13` / `GAP-01`~`06` / `ENG-01`~`04`）、开源合规选型矩阵、骁龙 8 Elite 映射与验收标准 |
| [`UPSTREAM_AUDIT.md`](UPSTREAM_AUDIT.md) | 上游净室审计与保留的宽松许可组件清单 |
| [`REUSE.toml`](REUSE.toml) | Apache-2.0 与第三方 SPDX 许可元数据 |
| [`.github/workflows/android-build.yml`](.github/workflows/android-build.yml) | GitHub Actions 合规门禁、全模块单测、Debug + Release R8 构建与 `depth.tflite` 检查 |

---

## 2. Apache-2.0 合规与安全红线（不可违反）

1. **严禁引入任何 GPL / 闭源 / 遥测 / 计费组件**：禁止复制 Burst Photo（`hdr-plus-swift`）、`amonod/hdrplus-python`、`f0enix/motioncam`、`eszdman/PhotonCamera` 等 GPL 代码（仅可阅读论文与原理做净室重写）；禁止引入 CI 黑名单中的依赖与高危权限（`libraw`、`spektrafilm`、`fotufilm`、`bugly`、`billingclient`、`media3`、`APPLE_DEPTH_PRO_2`、`mgc_denoise_static`、`mgc_eis_reconstruction`、`libagc`、`libgcastartup`、`libLrAndroid`、`phocus_glsl`、`REQUEST_INSTALL_PACKAGES`、`MANAGE_EXTERNAL_STORAGE`）。
2. **MIT / Apache-2.0 / BSD 组件**：引入前必须逐文件确认许可证头，并同步更新 [`REUSE.toml`](REUSE.toml) 标注来源与版权。
3. **SPDX 文件头**：新增 Markdown / 独立文档文件需包含 Apache-2.0 SPDX 注释；新增源码遵循对应目录的 `REUSE.toml` 声明。
4. **零泄露原则**：禁止向仓库提交任何 API Key、Token、签名 keystore 或个人隐私数据；禁止绕过 `OfflineGateInterceptor` 添加非授权外联请求。
5. **诚实标注**：凡未在真机 **Nubia Z70 Ultra** 或上游源码最终核实的结论，必须在文档或 PR 中显式标注 `⚠️`。

---

## 3. Git 分支、Issue 与防冲突规则

1. **严禁直接 push 到 `main`**：所有改动必须从最新 `main` 拉出特性分支并通过 Pull Request 合并。
2. **分支命名规范**：
   - Antigravity：`agy/<编号或主题>-<简述>`（例如 `agy/alg01-hdr-plus-lite`）
   - Kimi Claw：`kimi/<编号或主题>-<简述>`（例如 `kimi/eng01-cleanup-androidtest`）
3. **1 个 Issue = 1 个 PR**：认领前在 Issue 留言标明负责方，避免两个 Agent 同时修改同一个 Issue 或同一批重叠文件。
4. **大文件改动约束**：未经用户显式授权，禁止整文件重写万行级 [`Camera2Controller.kt`](app/src/main/java/fam/agentcam/kamera/camera/Camera2Controller.kt) 或大规模重构无关模块；优先新增独立文件并做最小化接入。
5. **同步前先拉基线**：开分支前先 `git fetch origin main` 并确认没有冲突的开放 PR；合入 `main` 后再开启下一项关联任务。

---

## 4. 双 Agent 分工边界

| 负责方 | 擅长与推荐承担范围 | 原因 |
|---|---|---|
| **Kimi Claw**（云端持续在线，省主线额度） | ① 纯 Kotlin 数据结构、单元测试与工具类<br/>② 测试/孤儿文件清理（如 `ENG-01`/`ENG-02`）与 CI 配置文件微调<br/>③ 外部论文/仓库许可证核查与文档同步（如 `ROADMAP.md` §7 `⚠️` 项）<br/>④ PR/CI 巡检与汇报 | 云端沙盒不含 Android SDK/NDK 29，适合改完直接提 PR 交给 GitHub Actions 自动验证 |
| **Antigravity**（本机已装 JDK 21 + SDK 36 + NDK 29） | ① C++ / JNI / NDK / Adobe DNG SDK / GLES 3.1 Compute Shader 研发<br/>② 多帧合并、GPU 去马赛克、FP16 烘焙、ADPF 温控与 NPU 集成<br/>③ 审阅/集成/合并 Kimi Claw 的 PR<br/>④ Debug/Release R8 编译、16KB ELF 对齐校验与 APK 打包交付 | 持久化 VM + 完整 NDK 工具链，重度原生编译与调试闭环效率最高 |

> 注意：私人仓库个人免费计划的 GitHub Actions 额度为每月 2,000 Linux 分钟（以 GitHub 账单页为准），请勿反复推送无意义的空提交触发 CI。

---

## 5. 验证与 PR 验收标准（Definition of Done）

所有 PR 在请求合并前必须满足：

1. **合规门禁通过**：`.github/workflows/android-build.yml` 中的 `Compliance hygiene gate` 检查通过。
2. **CI 全绿**：`Build Debug APK, Run Unit Tests & Compliance Gate` 检查通过（若改动涉及 `androidTest`，同步确保 `compileDebugAndroidTestKotlin` 通过）。
3. **本地/CI 命令参考**：
   ```bash
   ./gradlew testDebugUnitTest :app:assembleDebug :app:assembleRelease --no-daemon
   ```
4. **PR 描述必备字段**：
   - 关联 Issue 编号（如 `Closes #1`）与 `ROADMAP.md` 条目编号；
   - 修改文件清单与最小改动说明；
   - 已运行并通过的检查结果；
   - 明确列出仍需真机验证或未核实项（标注 `⚠️`）。
