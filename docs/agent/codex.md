# 内置 Codex

已接入固定版本 0.180.0 的 ARM64/musl app-server 及配套 `codex-code-mode-host`；用户操作见 `docs-site/docs/guide/codex.md`。当前只支持本地 PRoot 和 API Key，不支持 ChatGPT 登录、远程 SSH、App 手动压缩与辅助模型调用。

## 运行时与自动分发

- 随 App 成套携带同版本 ARM64 `codex` 与 `codex-code-mode-host`，两个静态 ELF 均锁定 SHA-256；首次使用自动解包校验到版本化目录，整套校验成功才切换目录，缺失或损坏任一程序都会重装。用户无需安装 CLI 或 Node/npm。
- 两程序必须相邻放置，Codex 会自动发现并按需启动 host，以 gRPC/stdio 通信；`--code-mode-host` 是远程 URL 参数，不是本地可执行文件路径。启用 `features.code_mode` 与 `features.code_mode_host.enabled`，并锁定 `features.code_mode_host.disable_in_process_fallback = true`，不要使用已废弃的 `code_mode_host_grpc`。
- `app/src/_armAssets/codex/codex-arm64.bin` 由 Git LFS 跟踪；新克隆先执行 `git lfs install` / `git lfs pull`，不能把指针文件打进 APK。构建工作流 checkout 启用 `lfs: true`，GitCode 镜像先同步 LFS 对象再推引用；更新二进制后正常 `git add` / `git push`，不要将完整归档直接作为普通 Git blob 提交。
- 二进制通过 `app/src/_armAssets/` 随 `universal` / `armsolo` 打包；`x86solo` 不带 Codex，x86 设备禁用其入口。ARM64 限制仅针对新增 Codex 运行时，保留现有 App 的 x86_64 flavor。
- 选择适配内置 Alpine 的 ARM64 Linux/musl 产物，在本地 PRoot 内启动；不能把 Linux ELF 当 Android/bionic 程序直接执行。持久进程与双向 stdio 能力经 `feature/execution/domain` 端口及 Hilt 提供给 agent。
- 配置、凭据关联和 Codex 线程数据放 `ContainerInstaller.aicodeDir` 的独立子目录（容器内 `/root/.aicode/`）；不要放进升级会整体删除的 `rootfsDir`，容器重置后运行时须能重新下发。

## 原会话窗口与工作流

- `agent/data/codex/` 实现协议与工作流，经 `CodexModule` 的 `BuiltinWorkflowRegistration` 注册为 `builtin:codex`；不要伪装成插件，也不要在 `AgentRunManager` 堆 Codex 分支。
- 采用 `codex app-server` 的 stdio JSON-RPC：`CodexSessionPool` 按完整 `SessionRef` 为每个会话独占进程并跨轮复用，同一会话串行使用连接，不同会话不共享事件队列。每个新进程只执行一次 `initialize` / `initialized`；每轮仍执行 `thread/start` 或 `thread/resume`，刷新提示词、模型和权限，再 `turn/start`。stdout 只读协议，stderr 单独记日志，不解析终端界面文字。
- 空闲 5 分钟自动关闭，最多保留 2 个空闲进程，超限按最近使用顺序回收；活动和等待中的会话不参与空闲回收。供应商、凭据、配置、工作区、后端实例/环境或实际容器与代理环境变化时，下次使用前重建。实际环境指纹由 execution 的 stdio 端口提供，只传摘要，不记录代理认证。
- 停止时发送 `turn/interrupt`，收到匹配线程与轮次的 `turn/completed` 后才允许复用；确认超时、断连或协议异常则丢弃连接，下一轮恢复已持久化线程，不自动重发已开始的请求。服务器回调和通知均校验线程与轮次；RPC 保留每线程最新累计用量，清理旧通知不会丢掉计费基线。
- `CodexClientIdentity` 从随包 `codex/runtime.json` 取版本；握手 `clientInfo.name` 固定 `codex_cli_rs`、不带 App title/version，受管 `http_headers` 同时锁定 `originator: codex_cli_rs` 和精确的 `User-Agent: codex_cli_rs/<运行时版本>`。配置仍用本地供应商键 `aicode`，不能把它当作对外客户端标识；HTTP 头通过 `-c` 覆盖项目配置。
- 复用原会话列表、聊天窗口和 `AgentEvent` 渲染/落库链路；将 Codex thread 标识经 `TurnPersistence.persistWorkflowState` 保存到 `ChatSession.workflowState`，由 `workflowId` 恢复工作流。流式输出、工具状态、审批、失败与取消均接回原有会话状态。调用耗时仍从 `turn/start` 前计时；Debug 日志 `Codex` 的 `reused`、`acquireMs`、`threadMs` 分别记录进程是否复用、连接获取（含冷启动/初始化或排队）与线程准备耗时，不能用原调用耗时替代完整启动耗时。
- `builtin:codex:` 前缀供应商仍存原供应商仓库（Key 经 Keystore），但不能交给 HTTP `ProviderFactory`。`SessionUseCase` / `ChatSessionDao` 将供应商切换原子路由到对应工作流；换供应商及编辑/回滚历史须清空线程状态，同供应商换模型保留线程。
- 原模型选择器和 `ReasoningEffortSelector` 沿用会话的 `providerId` / `model` / `reasoningEffort` / Fast 状态；请求与 UI 共用 `ModelMetadataSource` 和 `ReasoningResolver`，避免只更新显示或静默丢掉强度。
- Codex 能力来自受管 `models.json` / `model/list`；不能用普通 API 的在线目录覆盖。`ProviderSettingsStateHolder` 在不支持运行时的设备上隐藏 Codex；原 HTTP 连通性测试和专用模型配置不接 Codex。
- 空线程可能尚无 rollout；仅对明确的 `-32600 no rollout found` 恢复错误新建线程并重放 App 历史，其他错误不可静默重建。用量通知的 `total` 是跨 turn 累计值：按持久化基线做差，不能重复累加 `last`。
- 新协议 `dynamicTools` 的函数项必须带 `type = "function"`。部分新模型以 Responses `input.additional_tools` 而非顶层 `tools` 传递工具声明，第三方网关必须兼容随包版本的协议；不能用 `isolatedDynamicTools` 简单屏蔽原生工具，该模式会创建无法恢复的临时线程。Code Mode 的 JS `exec` 由随包 host 执行，内嵌动态工具回调仍须经过 App `ToolCallPipeline`，不能误当成原生 shell 或绕过权限。
- 原生命令、unified exec、JS REPL、多代理和插件被禁用；0.180.0 必须同时锁定 `agents.enabled = false` 和 `features.multi_agent_v2 = false`，仅关闭旧 `multi_agent` 不足以移除新版原生子代理；受管模型目录的 `apply_patch_tool_type` 必须为 null（仅关 feature 不足以移除 native patch）。动态工具经 `ToolCallPipeline` 复用审批、PLAN 限制和检查点，意外原生命令/文件审批一律拒绝。

## 多供应商与 config.toml

- `settings/presentation/codex/` 的独立 ViewModel 接设置路由，复用原供应商页的 `FloatingTabBar`、分组与输入组件；配置/模型分页，显式保存完整草稿，不往 `SettingsViewModel` 加 Codex 分支。
- 每个供应商有独立 `CODEX_HOME`，会话独占进程并跨轮复用；TOML 在新进程启动时原子写入，逐项附中文用途注释（即使系统为英文）；描述与设置页共用 `CodexConfigHelp` 和中英文资源。CLI `-c` 仅接收过滤掉空行和注释后的赋值，隔离并发配置草稿并防止项目配置重新启用原生命令。API Key 只通过 `env_key` 的进程环境变量注入，环境变量名不得覆盖运行时变量。读取模型目录必须使用未保存草稿的选项，且使用独立短连接，不进入会话连接池。
- 0.180.0 的 `approval_policy` 字符串仅支持 `on-request` / `never`，旧值 `untrusted` / `on-failure` 读取时迁移为 `on-request`；`web_search` 新增 `indexed`。新模型支持的 `max` / `ultra` / `persistent` 不得静默改成 `xhigh`。
- 配置页提供下列 TOML 键的可编辑选项；类型、枚举、默认值和可用性以随包 Codex 的 config schema 为准，保存前校验，不硬编码未经该版本支持的值。

| 配置分组 | TOML 键 |
| --- | --- |
| 供应商连接 | `model_provider`、`model_providers.<id>.name`、`model_providers.<id>.base_url`、`model_providers.<id>.env_key`、`model_providers.<id>.wire_api`、`model_providers.<id>.requires_openai_auth` |
| 模型与输出 | `model`、`model_reasoning_effort`、`model_reasoning_summary`、`model_verbosity` |
| 上下文 | `model_context_window`、`model_auto_compact_token_limit` |
| 审批与执行 | `approval_policy`、`sandbox_mode`、`sandbox_workspace_write.writable_roots`、`sandbox_workspace_write.network_access` |
| 搜索 | `web_search` |

- 所有新增界面遵循根 `CLAUDE.md` 的组件表，使用 `AppTextField`、`AppSwitch`、`AdaptiveModalBottomSheet`、`SettingsGroup` / `SettingsRow` 与主题 token；界面文案同步中英文资源。

## 图片、附件与验收

- 复用现有附件选择、草稿、队列和消息卡片；同时消费 `AgentContext.inputImages` 与 `WorkflowTurnContext.attachments` / `TurnAttachment`，不要只转发用户文本。
- 动态工具沿用 `contentItems` 以保留直接调用的图片块；0.180.0 在 Code Mode 中会把这些结果展平成含 data URL 的字符串。开发者指令须要求用 `image(url)` 转发图片、仅 `text()` 输出非图片文字，不能把 Base64 当正文或误按 MCP `.content` 解析。
- 图片映射到当前协议支持的 `localImage` / `image` 输入；普通附件先保存到 Codex 可访问的位置，再传文件路径或适当的文本提取结果，保留文件名/MIME 信息。Android `localPath`、容器 `containerPath` 与远程路径不能混用。
- 核对工作流的附件能力声明和入队校验；现有 `currentSessionUsesPluginAttachmentWorkflow()` 等分支仅识别插件，不能因此让 Codex 丢失附件、关闭选择器或发送后提前清理仍需读取的文件。
- 首次分发/升级/容器重置、供应商并发、模型/强度恢复与图片文件混合发送仍须做 ARM64 真机验收；PRoot 不是 Codex 沙箱。普通文本和历史图片在新建线程时重放，恢复已有线程时不得重复注入旧历史。

## 更新与验证

- `python3 scripts/sync-codex-runtime.py` 下载固定版本的两份上游归档并校验归档与二进制 SHA-256，再生成时间戳归零的成套 `.bin` 归档、runtime 元数据、禁 native patch 的模型目录、配置 schema、LICENSE / NOTICE；升级版本/校验和只改脚本后重新生成，勿手改生成资产。压缩包使用 `.bin` 后缀，避免 Android 资产管理器按 `.gz` 自动解压。
- 使用环境内已有程序时运行 `python3 scripts/sync-codex-runtime.py --binary <codex路径> --host-binary <host路径>`；仍校验脚本固定的两个二进制摘要，可用 `--models` / `--schema` / `--license` / `--notice` 指定离线资料。
- `python3 scripts/test-codex-runtime.py --check-assets` 在任意架构离线核对 ARM64 ELF、双层校验和、模型目录及许可，已接 CI / `scripts/check_all.py`。
- 在 ARM64 Linux 执行 `python3 scripts/test-codex-runtime.py`：自动解包并用本地 Responses SSE fixture 验证真实 CLI + host 的精确 HTTP 标识（含项目配置覆盖防护）、JS → App 动态工具/图片、推理、用量、同进程连续轮次与已加载线程恢复、跨进程恢复、中断后继续和失败；不需要真实 Key，不访问真实供应商。测试临时目录放仓库父目录（新版 CLI 不允许在系统临时目录创建 helper aliases），并清理继承的代理变量，避免本地 fixture 请求经过外部代理。
- 聚焦 Kotlin：`./gradlew :app:testUniversalDebugUnitTest --tests 'com.aicode.feature.agent.data.codex.*' --tests 'com.aicode.feature.agent.domain.workflow.AgentWorkflowRegistryTest' --tests 'com.aicode.feature.agent.data.local.dao.ChatSessionWorkspaceRefTest'`；架构检查和冒烟编译命令见根文件。

协议和配置以随包二进制为准：用 `codex app-server generate-json-schema --experimental --out <目录>` 核对协议；查阅官方 [App Server](https://developers.openai.com/codex/app-server) 与 [Configuration Reference](https://developers.openai.com/codex/config-reference)，不要按最新在线示例猜测固定版本的字段。
