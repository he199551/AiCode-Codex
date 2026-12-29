# 内置 Codex

内置 Codex 和配套 `codex-code-mode-host` 使用原来的聊天窗口、会话列表、工具卡片和附件选择器，不需要另装 CLI 或 Node.js。它是运行时，不包含模型额度；仍需接入支持 Responses API 的供应商。

## 使用前提

- 使用 ARM64 手机和包含 ARM 资源的安装包；x86_64 设备不提供 Codex 模型入口。
- 切换到本地容器工作区。首次使用会自动准备容器并解包、校验随包运行时，不需要手动下载安装。
- 远程 SSH 工作区暂不支持内置 Codex。

## 添加供应商

1. 打开「设置 → AI 配置 → Codex 供应商」，点击「添加 Codex 供应商」。
2. 填写名称、API Key 和 Base URL。地址应是服务的 API 根路径，例如 `https://api.openai.com/v1`，不要填写末尾的 `/responses`；中转服务也必须支持 Responses API。
3. 切换到底部「模型」页，每行输入一个模型 ID。也可点击「读取 Codex 模型目录」后，删除供应商不支持的模型；第一项作为该供应商的默认模型。
4. 按需修改 `config.toml` 选项，点击上方「保存」。返回编辑页而不保存会丢弃草稿，与普通 AI 供应商的自动保存不同。

可以添加多个供应商，分别启用、停用或左滑删除。每个供应商的配置和线程相互隔离；API Key 沿用 App 的加密凭据存储，不写入配置文件。

::: tip 目录不是连通性测试
「读取 Codex 模型目录」读取随包 Codex 版本报告的模型与能力，不代表当前供应商全部支持这些模型，也不会发送付费对话请求。要确认服务可用，请选中模型后发送一条消息。
:::

## 在原会话中使用

- 回到聊天页，点击原有模型选择按钮，选择对应 Codex 供应商和模型；不需要打开新聊天界面。
- 点击闪电按钮选择推理强度。已知模型只展示其支持的档位，会话中的选择会随请求发送并保存；服务不支持某档位时应调整模型或供应商设置。
- 用原来的 `+` 添加图片、普通文件或混合附件。图片发送给支持视觉输入的模型，其他文件保留文件名和路径，由工作区工具读取。
- 连续对话会复用本会话的 Codex 进程，减少重复启动和初始化的等待；不同会话的进程相互隔离。空闲 5 分钟后自动回收，最多保留 2 个空闲进程，回收后再次发送仍可从保存的线程继续。
- 点击停止会中断当前轮次；确认中断完成后可继续复用进程，未能确认或连接异常时会关闭进程，再次发送消息会恢复原线程。切换供应商、修改或回滚历史时，会使用 App 内保留的历史重建线程，避免沿用不匹配的上下文。
- 文件写入、命令执行、审批与 PLAN / BUILD / AUTO 仍走 App 的工具权限机制；Codex 不直接执行原生 shell 或补丁工具。

## 可编辑的配置

每个选项下方都有用途说明，注明取值含义及对 App 权限的影响；留空使用默认值。保存后下一轮生效，配置或凭据变化时会重建进程，会话里的模型和推理选择优先。App 自动生成的 `config.toml` 也逐项带中文注释，API Key 不写入其中；请通过设置页修改，不要手动覆盖。

| 选项 | 用途 |
| --- | --- |
| `model_reasoning_effort` | 默认推理强度，支持的枚举以页面为准 |
| `model_reasoning_summary`、`model_verbosity` | 推理摘要与输出详细度 |
| `model_context_window`、`model_auto_compact_token_limit` | 正整数；上下文窗口与自动压缩阈值 |
| `approval_policy`、`sandbox_mode` | Codex 的审批和沙箱偏好；不能替代或放宽 App 的工具权限 |
| `sandbox_workspace_write.network_access` | Codex 工作区沙箱的网络偏好 |
| `sandbox_workspace_write.writable_roots` | JSON 字符串数组形式的绝对路径，如 `["/tmp"]` |
| `web_search` | `disabled` / `cached` / `indexed` / `live`；默认关闭，启用前确认供应商支持搜索 |
| `model_providers.aicode.env_key` | 注入 API Key 的环境变量名，不能覆盖系统或运行时变量 |
| `model_providers.aicode.requires_openai_auth` | 使用自定义 API Key 时保持 `false`；App 暂不提供 ChatGPT 登录流程 |

供应商名称、Base URL 和模型列表分别生成对应的 TOML 配置；供应商标识和 `wire_api = "responses"` 由 App 管理。

## 限制与排障

- 当前随包版本为 Codex 0.180.0，与配套 Code Mode host 成套自动下发。两个程序均只打包 ARM64/musl 版本；升级时完整校验后切换，不能混用旧版 host。模型目录与配置选项按这一版本提供，不保证所有第三方网关都兼容。
- 对外请求使用 `originator: codex_cli_rs` 和 `User-Agent: codex_cli_rs/0.180.0`，版本随内置运行时更新，不使用 App 名称或版本；若仍返回 403，请将错误里的 request id 提供给供应商核对客户端准入及模型权限。
- Code Mode 通过 JavaScript 编排原有 App 工具，仍保留授权、PLAN 限制和检查点；无需额外安装 Node.js。host 不可用时会报错，不回退到进程内执行。
- `approval_policy` 仅提供 `on-request` / `never`；旧版 `untrusted` / `on-failure` 自动转为 `on-request`。模型支持时可选择 `max`、`ultra`、`persistent` 等推理档位。
- 报模型不存在或鉴权失败时，检查服务是否支持 Responses API、Base URL 是否包含服务要求的 API 前缀，以及该 Key 是否有对应模型权限。
- Codex 的自动上下文管理由运行时负责；App 的手动压缩、辅助模型调用和普通 HTTP 模型测试不用于 Codex。
- 容器初始化失败时先在容器设置中完成安装；提示仅支持本地时，切换工作区的执行后端后再发送。
