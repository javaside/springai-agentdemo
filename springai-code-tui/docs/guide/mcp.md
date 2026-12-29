# MCP 配置（接入外部工具）

> [返回 code-tui 使用说明](../../README.md) · [权限规则](permissions.md) · [子任务工具范围](subagent.md)

先决定**哪些定义发给模型**（每个服务的 `exposure`），再决定**用什么方法搜索**（进程级检索策略）。只想节省首轮工具定义的开销？给工具多的服务设置 `"exposure": "deferred"` 即可，下面的 Embedding 配置可以跳过。


在**项目根**放 `.codetui/mcp.json`（或用户级 `~/.codetui/mcp.json`，两者按 server 名合并、项目级优先），列出要连接的 MCP server。启动时自动连接并把其工具交给智能体；**无此文件则不启用 MCP，一切照常**。

### Spring AI 官方工具发现与 Lucene

无需设置搜索策略或 Embedding。主回合和子任务统一使用官方工具发现与本地 Lucene 检索。至少有一个已连接、获准且需要按需发现的工具时，`/context` 与模型工具表中才会出现 `toolSearchTool`。本地权限规则和 Hooks 的名称仍为 `ToolSearch`。支持 `browser screenshot` 等多词查询和完整注册名定位。单独搜索完整服务名（如 `browser-use`、`browser_use` 或 `Browser Use`）只返回该服务的工具。如果服务名恰好也是其他工具的短名，服务名优先，可用完整注册名定位具体工具。

### 可选语义与混合检索

默认 `lucene`，不请求向量服务。只配置聊天模型或向量地址不会启用语义检索。要试用本地 Ollama，确保模型已安装、服务正在运行，启动前设置环境变量或写入 `config.env`，重启生效：

```properties
CODETUI_TOOL_SEARCH_STRATEGY=hybrid
CODETUI_EMBEDDING_PROVIDER=ollama
CODETUI_EMBEDDING_MODEL=Qwen3-Embedding:0.6b
CODETUI_EMBEDDING_BASE_URL=http://127.0.0.1:11434
CODETUI_EMBEDDING_TIMEOUT_SECONDS=15
CODETUI_EMBEDDING_FALLBACK=lucene
```

- `vector` 使用 Spring AI `VectorToolIndex`、`SimpleVectorStore`；`hybrid` 用 RRF 合并向量和 Lucene 排名。精确名和完整服务查询优先本地处理。两者仍只输出获准工具，最多五个。搜索入口仍为 `toolSearchTool`。
- `ollama` 自动追加 `/api/embed`。`openai-compatible` 必须指定 API 基址（含服务要求的版本路径，如 `/v1`），自动追加 `/embeddings`。需要鉴权时单独注入 `CODETUI_EMBEDDING_API_KEY`，不会借用聊天密钥。仅允许 HTTPS 或本机 HTTP，不跟随重定向。
- **数据范围**：首次非精确语义查询会把该派发已授权的延迟工具注册名、描述以及搜索词发送至所选服务。搜索词本身可能包含用户内容。向量缓存在进程内，最多 1024 条，主子复用计算结果但各自建立授权索引；不持久化。无需外部数据库。
- 向量请求预算 1–120 秒，默认 15 秒，包含首次分批建索引与查询；单次响应上限 4 MiB。服务失败时默认回退 Lucene；`strict` 则报告失败，不回退。失败后 30 秒内不再请求，下次语义查询重试。`/context` 和 `/mcp` 展示最近策略、缓存命中或降级原因，状态由主子任务共享。改回 `lucene` 并重启即可关闭向量请求。

### 如何确认配置生效

| 现象 | 检查方法 |
|---|---|
| `/context` 没有 `toolSearchTool` | 先看 `/mcp` 是否已连接，再确认有 `deferred` 工具未被拒绝。全是 `direct` 时没有入口是正常的。 |
| `hybrid（待首次语义查询）` | 尚未走向量分支。精确注册名、短名或完整服务名查询可能直接由本地处理。 |
| `hybrid → 降级 lucene` | 看状态中的 HTTP 状态码或超时提示，核实地址、模型和独立密钥。冷却结束后用非精确查询重试。 |
| 改了 `config.env` 但仍是 `lucene` | 重启进程。启动脚本按 `CODETUI_CONFIG`、安装目录 `bin/config.env`、`~/.codetui/config.env` 的顺序选一个文件，文件中启用的值会覆盖同名环境变量。 |

例如要做一次不执行目标操作的检查，可以说：「只用工具搜索查找 `browser screenshot`，列出匹配名称，不操作浏览器。」检索本身仍可能触发已配置的向量请求。检索状态的缓存命中数是文本向量复用次数，不是聊天模型的提示缓存命中率。

### 如何读懂工具统计

`/context` 的**工具定义**按当前配置估算。「常驻工具」包含可用的搜索入口 `toolSearchTool`；「按需加载工具池」列出全部候选，不随搜索命中逐项扣减，也不代表已加载量。

**上一回合 · 主 Agent 按需工具**只统计该回合的按需工具池，不含子任务。模型请求数按交给主模型的逻辑请求计，底层 L1 重发不另计。「个」按完整注册名在回合内去重，「次」按执行尝试累计。例如 A 调两次、B 调一次，显示「已调用 2 个（共 3 次）」，并按首次调用顺序列出各工具名称和次数。搜索入口单独计次，不混入目标调用。明细不含参数、返回值或搜索词。

| 指标 | 含义 |
|---|---|
| 命中 | 搜索返回的名称中，属于该回合候选池的工具。 |
| 已加载 | 完整定义至少出现在一次主模型请求中。搜索后若回合中止，命中的工具可能还没加载。 |
| 已调用 | 通过审批和适用的前置检查后实际尝试执行的工具，失败重试分别计次。异常次数仅指回调抛出的运行时异常，不推断文本结果是否代表业务成功。 |
| 未加载 | 工具池总数减去已加载工具数，包括命中但尚未加载的工具。 |

**工具定义成本**对比相同数量的主模型逻辑请求，只计算按需工具池及搜索入口，不含其他常驻工具。

- **全量加载累计**：逐次累加当时全部获准候选的定义成本，不用当前工具池反推历史。
- **按需加载累计**：逐次累加实际加载的候选定义和搜索入口。即使该次没调用搜索，携带的入口也计入。
- **累计少发 / 多发**：两项累计值之差，比例以全量累计为分母，保留一位小数。全量为零时不显示比例。
- **单次加载峰值**：单次请求中已加载的候选定义总量的最大值，不含搜索入口，不能拿它直接计算累计节省。

这些 token 只按工具名称、说明和参数 schema 估算。对照的是相同请求次数下每次都带全量定义的情形，不衡量搜索额外引入的轮次和消息开销，不能据此推算账单。工具定义不计入上下文占用、状态栏百分比或压缩阈值。

主回合正常结束、报错或取消后才更新统计并显示结束状态；新回合进行中仍显示上一回合。若该回合没有按需候选，结束后不再显示旧统计；分词失败时保留工具计数，显示「工具定义成本估算不可用」。`/clear` 或切换会话会清空回合统计，恢复会话也不会从日志重建。

### 按需发现工具

每个 stdio 或 HTTP 服务可选 `exposure`。未显式选择预设且没有用户工具配置时保留旧版省略即直接加载的行为。显式选择预设后，省略项跟随预设。试用通用搜索可创建 `~/.codetui/tools.json`，重启后用 `/tools` 查规则、`/context` 查成本：

```json
{"toolSearch":{"enabled":true,"strategy":"lucene","maxResults":5},"tools":{"Grep":"deferred"}}
```

启用此配置后，未指定加载方式的 MCP 服务默认按需，需始终直接加载的服务请显式设置 `"exposure":"direct"`。关闭搜索不会把明确要求 `deferred` 的工具直接暴露。以下示例中，文件工具直接提供，浏览器工具按需发现：

- `direct`（省略时默认）：每回合直接提供完整定义。
- `deferred`：有可搜索的工具时提供 `toolSearchTool`。模型用服务名、工具名或说明中的片段（如 `screenshot`）查找，每次最多命中 5 个，精确工具名优先。下一次模型请求才加入命中定义，仍按原名调用和审批。每次新回合、子任务各自重新发现；白名单点名的获准工具直接提供，deny 优先。
- `hidden`：不提供、不参与搜索，白名单也不能恢复。它不会阻止启动进程或连接服务；要停止连接请用 `enabled: false`。

填错策略会忽略该服务，不回退为直接暴露。修改后执行 `/reload`，新回合使用新配置。`/context` 的「按需加载工具池」会反映新配置，上一回合统计不会随之重算。搜索会增加交互轮次，常用的小工具集可保留 `direct`。

```json
{
  "mcpServers": {
    "filesystem": {
      "command": "npx",
      "args": ["-y", "@modelcontextprotocol/server-filesystem", "/tmp"]
    },
    "chrome-devtools": {
      "command": "npx",
      "args": ["chrome-devtools-mcp@latest"],
      "exposure": "deferred",
      "env": { "FOO": "bar" },
      "enabled": true,
      "timeoutMs": 20000
    }
  }
}
```

stdio 字段：`command`（必填，可执行命令）、`args`（可选，参数数组）、`env`（可选，追加环境变量）、`enabled`（可选，默认 `true`；设 `false` 停用该条——也可在程序内用 `/mcp` 面板切换，切换会回写此字段）、`timeoutMs`（可选，连接/初始化超时，默认 20000）。`enabled` 与 `timeoutMs` 两种传输通用。

连接**远程 server**（Streamable HTTP）写 `type: "http"`：

```json
{
  "mcpServers": {
    "context7": {
      "type": "http",
      "url": "https://mcp.context7.com/mcp",
      "headers": { "Authorization": "Bearer ${CONTEXT7_API_KEY}" },
      "timeoutMs": 30000
    }
  }
}
```

- **两种传输**：`type` 省略即 `"stdio"`（本地子进程，`npx` / `uvx` 一类）；远程 server 写 `"http"` 或 `"streamable-http"`（两种拼写都认）。`"sse"`（旧标准，官方已 deprecated）**暂未支持**，配了会记 WARN 并跳过。

一个带鉴权的真实例子——智谱 GLM Coding Plan 的联网搜索 MCP（Streamable HTTP + Bearer header；提供 `webSearchPrime` 工具，按套餐积分计费，与标准 Web Search API 的账户余额互不相通）：

```json
{
  "mcpServers": {
    "web-search-prime": {
      "type": "http",
      "url": "https://open.bigmodel.cn/api/mcp/web_search_prime/mcp",
      "headers": { "Authorization": "Bearer ${ZHIPU_CODING_PLAN_API_KEY}" },
      "timeoutMs": 30000
    }
  }
}
```

注意 key 必须是 **Coding Plan 套餐 key**（个人版在「个人编程套餐 > 套餐概览」新建，团队版用团队专属 key），不是平台标准 API key——两把 key 不通用。工具注入名为 `mcp__web_search_prime__webSearchPrime`。

- **`url`**（http 类型必填）：写完整端点地址，内部会拆成 baseUri + endpoint 两段。必须是 `http`/`https` 绝对地址，否则记 WARN 并跳过。
- **`headers`**（可选）：其**值**支持 `${ENV_VAR}` 插值——token 留在环境变量里，配置文件只写引用，便于多机共用同一份 `mcp.json`。不含 `${}` 的字面值照常可用。**引用了未定义的环境变量 → 整条 server 跳过并记 WARN**，而不是带着字面量 `${TOKEN}` 去请求（那只会换来一个看不懂的 401）。
- **工具命名**：发现的工具以 `mcp__<server>__<工具名>` 注入（如 `mcp__filesystem__read_file`），既避免与内置工具/多 server 间撞名，也便于在工具活动行一眼看出出处。段内非法字符会被归一。
- **优雅降级**：某个 server 连不上（命令不存在、启动失败、超时）只记一条 WARN 并进「连接失败」态（`/mcp` 面板可见失败原因、可重试启用），**不影响其他 server、不崩启动**；`mcp.json` 缺失或 JSON 非法同样视为「未启用 MCP」。
- **可用范围**：MCP 工具对**主 agent 与子 agent**（`Task` / `ParallelTasks`）都可用。
- **运行期管理（`/mcp`）**：空闲时输入 `/mcp` 打开面板，列出两层配置的全部 server（含 `enabled:false` 与连接失败项，标注来源层/状态/工具数，Tab 展开工具清单）。Enter 切换启用/禁用：**即时生效**（禁用立刻摘除工具并后台关连接；启用后台连接、成功即注入）且**回写**该条目所属层 `mcp.json` 的 `enabled` 字段（重启后保留；回写失败降级为「仅本次运行生效」并提示）。面板内按 `r` **重载配置文件**（见下）。
- **改配置文件即时生效（`/reload` 或面板 `r` 键）**：重读两层 `mcp.json` 并按 server 名 diff——**新增**条目入表并连接、**删除**条目摘工具移除、**同名参数变更**（`command`/`args`/`url` 等）断旧连按新配置重连、**未变**的原样保留（已连接的**不闪断**）；手改 `enabled` 同样生效（以文件为准）。完成后打一行摘要「新增 X · 移除 Y · 重连 Z」，新起连接在后台进行、完成后工具自动可用。仅空闲可做（回合中摘工具会撞在飞调用），忙碌时技能部分照常、MCP 部分跳过并提示。
- **生命周期**：启动时**在后台**并行连接 enabled 项（`init` 立即返回，不挡 TUI 渲染；连接期间 `/mcp` 面板显示「连接中…」、状态栏显示 `⟳ MCP 连接中 N`，全部结束后对话区落一行「已发现 N 个工具」）；运行期经 `/mcp` 启停、经 `/reload` / 面板 `r` 键重载配置——**改 `mcp.json` 不再需要重启**；`/exit` 时有界清理子进程（≤2s，绝不拖慢退出，见「已知限制」的残留说明）。
- **后台连接的丢弃守卫**：连接结果写回时会复查三件事——进程是否已 `close`（是则当场关掉刚连上的 client，否则它就成了没人认领的孤儿子进程）、该 server 是否已被 `/mcp` 禁用（是则丢弃，否则迟到的写回会把用户明确关掉的东西悄悄复活）、该条目是否已被 reload 替换/移除（是则丢弃，否则旧配置的产物会冒充新配置的）。都有变异验证钉着。
- **前置**：stdio server 多为 Node 包，需本机有 `node` / `npx`（或对应运行时）。
- **安全**：MCP server 是你在 `mcp.json` 里显式声明的外部子进程，拥有该进程自身的权限（如 filesystem server 能读写你授权的目录）。它与下方「安全声明」同理**非沙箱**——只连接你信任的 server，别把敏感信息交给来路不明的 server。

