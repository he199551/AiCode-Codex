# CLAUDE.md

<!-- 只放每次会话通用的规则与索引，控制在 80 行内。模块细则和多步流程放 docs/agent/，在索引表登记。已由脚本或 CI 检查的内容不在这里重复细节。 -->

## 基本约定

- 永远用中文回复。改文件用文件工具，不要用 `cat`、`sed`、`echo >`。
- 项目用 Kotlin + Compose + Hilt + Coroutines/Flow，模块有 `:app`、`:terminal-emulator`、`:terminal-view`。`AIEditorApp` 初始化应用；进程级 `AgentRunManager` 经 `AgentWorkflowRegistry` 分发会话工作流，切换页面不应终止任务。
- 页面入口只放导航、生命周期和状态接线；独立页面、弹层和渲染放对应功能组件。同一个状态只在一个地方持有。
- 文件超过 1,500 行时，新增逻辑先确认该不该放这里，但不为了凑行数硬拆。
- 新增工具、消息卡片、设置分区、Provider 字段、插件贡献、Hook 事件时，新建文件并在注册表登记。不要往 `AIAgentViewModel`、`SettingsViewModel`、`AgentRunManager`、`PluginHookDispatcher` 里加分支。
- `targetSdk` 锁定 28（`minSdk` 26），不要升级。原因见 `app/build.gradle.kts` 的 `defaultConfig` 注释。
- 安装包 ID：debug / release 均为 `com.ai`，Beta 为 `com.ai.beta`；源码 namespace 保持 `com.aicode`，不要批量重命名类包或序列化类型名。

UI 组件一律用项目封装好的，都在 `app/src/main/java/com/aicode/core/ui/`：

| 用途 | 用这个 | 不要用 |
| --- | --- | --- |
| 输入框 | `AppTextField.kt`（配色 `appTextFieldColors()` / `dialogTextFieldColors()`） | 原生 `TextField`、自包 `OutlinedTextField` |
| 开关 | `AppSwitch.kt` | M3 `Switch` |
| 模态底栏 | `AdaptiveModalBottomSheet.kt`（长表单加 `.imePadding()`） | `ModalBottomSheet` |
| 分组卡片和列表行 | `SettingsGroupComponents.kt` 里的 `SettingsGroup` / `SettingsRow` | 自拼卡片 |
| 左滑删除 | `SwipeToDeleteRow.kt` | 自己实现 |
| 右侧抽屉 | `EndModalDrawer.kt` | `ModalNavigationDrawer` |

颜色和尺寸用 `core/theme/AIEditorTheme.kt` 的 `Spacing`、`Radius` 和 `MaterialTheme.semanticColors`，不要写死数值。

## 构建与验证

源码构建前先安装 Git LFS，在仓库根执行 `git lfs install` 和 `git lfs pull`；Codex `.bin` 不能是 LFS 指针文件。使用 JDK 17、Android SDK 36 / Build Tools 35.0.1 和 Gradle Wrapper（版本见 `gradle/wrapper/gradle-wrapper.properties`）。改 `.kt`、`.gradle.kts` 或 `AndroidManifest.xml` 后跑冒烟编译；推送前按 CI 顺序跑脚本检查 → 冒烟编译 → 单测。只改文档不用跑；插件检查见 `docs/agent/plugins.md`。

| 用途 | 命令 |
| --- | --- |
| 冒烟编译 | `./gradlew :app:assembleUniversalDebug` |
| 单元测试 | `./gradlew :app:testUniversalDebugUnitTest` |
| 单类验证（以架构边界为例） | `./gradlew :app:testUniversalDebugUnitTest --tests 'com.aicode.ArchitectureRulesTest'` |
| 推送前脚本检查（含迁移、插件对账） | `python3 scripts/check_all.py` |

不要直接跑 `assembleDebug`、`test`、`build` 这类聚合任务，它们会把三个 flavor 全编一遍。

出包后将安装包移动到当前工作区根目录，不要只留在 Gradle 输出目录；工作区根目录以会话环境为准，可能是仓库的父目录。

## 规则速查

- 跨层、跨 feature 依赖通过 domain 端口加 Hilt 绑定。边界由 `ArchitectureRulesTest` 随单测检查，细节见 `docs/agent/architecture.md`。
- 已发布的迁移文件不要改，迁移编号保持连续并同步 `SCHEMA_VERSION`。改 schema 前先读 `docs/agent/database.md`。
- 界面文案同时写进 `values/strings.xml` 和 `values-en/strings.xml`，用 `stringResource` 引用，不要在 `.kt` 里写中文。
- 改工具签名或 agent 行为时核对 `app/src/main/assets/prompts/`：只写行为规则，参数细节以 schema 为准、接口细节查文档，不往提示词堆功能说明（细则见 `docs/agent/assets-sync.md`）。改功能或 UI，同步改 `docs-site/docs/`。
- 改插件清单、`host.*`、hook 或页面桥，必须同步 SDK 和文档。细则见 `docs/agent/plugins.md`。
- 内置供应商只改 `data/providers.json`，不要改 `assets/` 下的快照。`container-images.json` 和 `plugin-packages/*.zip` 由脚本生成，不要手改。
- 内置 Codex 经 `BuiltinWorkflowRegistration` 接原会话，不是插件或 HTTP Provider；维护前读 `docs/agent/codex.md`。仅成套分发同版 ARM64/musl `codex` 与 `codex-code-mode-host`（同目录自动发现），保留 x86 flavor；供应商、模型/推理选择、图片附件与 UI 继续复用现有链路。

- Codex 对外标识保持 `originator: codex_cli_rs` 与 `User-Agent: codex_cli_rs/<随包版本>`，握手版本取自 `codex/runtime.json`，不要换成 App 名称或版本；本地供应商键 `aicode` 不属于请求标识。

## 索引

做下面这些事之前，先读对应文档：

| 要做什么 | 先读 |
| --- | --- |
| 跨模块改动、不确定代码放哪 | `docs/agent/architecture.md` |
| 内置 Codex 的运行时分发、供应商或附件适配 | `docs/agent/codex.md` |
| 改插件接口、hook、清单或 `plugins/` 代码 | `docs/agent/plugins.md` |
| 改数据库表结构或迁移 | `docs/agent/database.md` |
| 写用户文档、改提示词或预设数据 | `docs/agent/assets-sync.md` |
| 合并 PR、评估 Issue | `docs/agent/pr-and-issue.md` |
| 发版、打 Tag、hotfix、release 打包 | `docs/agent/release.md` |

## Git

- 提交用 `<type>(<scope>): <subject>`，subject 结尾不加句号；允许的 type 见 `.githooks/commit-msg`，不绕过校验。
- 正式版/RC 由 `v*` Tag 触发；`main` 的代码推送触发 Beta 构建，纯文档等忽略路径跳过（见 `.github/workflows/beta.yml`）。
- 新功能和重构开 `feat/xxx` 或 `refactor/xxx` 分支，验证后合回 `main`。
- 日常 bug 修复、补单测、改文档或文案直接提交 `main`。
- 预览版热修复从对应的 RC Tag 拉 `hotfix/xxx`。
