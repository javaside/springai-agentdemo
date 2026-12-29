# MCP 配置（接入外部工具）

[返回使用说明](../../README.md) · [工具搜索](tool-search.md) · [Agent 预设](agent-presets.md) · [权限规则](permissions.md) · [子任务工具范围](subagent.md)

MCP 负责连接外部服务。只想按需加载 `Grep` 等内置工具时，不必安装 MCP 服务，直接看[工具搜索入门](tool-search.md)。

在项目根放 `.codetui/mcp.json`，或在用户目录放 `~/.codetui/mcp.json`。两层按服务名合并，项目级同名条目优先。没有文件时不启用 MCP。只连接可信服务：本地子进程拥有自身的系统权限，远端服务会接收你传给它的内容。参见[安全说明](security.md)。

## 按需发现工具

每个 stdio 或 HTTP 服务可设置 `exposure`。它控制模型何时看到工具定义，不控制连接时机。

| `exposure` | 行为 |
| --- | --- |
| 省略 | 未显式选择预设且没有 `~/.codetui/tools.json` 时沿用旧版直接加载；启用工具配置后默认按需，显式选择预设后遵循预设偏好 |
| `direct` | 直接提供完整定义，适合常用服务 |
| `deferred` | 按需搜索；命中后下一次模型请求才能调用。子任务白名单明确点名的获准工具直接提供 |
| `hidden` | 对模型隐藏且不可搜索。若还要停止连接，设置 `enabled: false` |

填错加载方式会忽略该服务，不回退为直接暴露。单工具规则、隐藏与拒绝的优先级见[哪条规则生效](tool-search.md#哪条规则生效)。

## 本地服务：stdio

下面的文件服务直接加载，浏览器服务按需发现。先安装 Node.js 与 `npx`，并将 `/tmp` 换成你希望授权的目录。

```json
{
  "mcpServers": {
    "filesystem": {
      "command": "npx",
      "args": ["-y", "@modelcontextprotocol/server-filesystem", "/tmp"],
      "exposure": "direct"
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

省略 `type` 即 `stdio`。`command` 必填，`args` 是可选的参数数组，`env` 是追加给子进程的环境变量。两种传输都支持 `enabled`（默认 `true`）和 `timeoutMs`（连接和初始化超时，默认 20000 毫秒）。

## 远程服务：Streamable HTTP

`type` 使用 `http` 或 `streamable-http`。`url` 必须为完整的 HTTP 或 HTTPS 端点，内部拆成基址和端点路径。旧 `sse` 类型暂不支持，加载时会警告并跳过。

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

`headers` 可选。值支持 `${ENV_VAR}`，将凭据留在环境变量中；若引用未定义的环境变量，会跳过整个服务并记录警告。不要把密钥写入配置或提交到仓库。

智谱 GLM Coding Plan 联网搜索示例（使用套餐密钥，不是标准 API 密钥）：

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

注册名格式为 `mcp__<服务>__<工具名>`。名称可能经过规范化，例如 `mcp__web_search_prime__webSearchPrime`。使用 `/tools` 核对实际注册名。主 Agent 和子任务都能使用各自获准的 MCP 工具。

## 如何确认配置生效

1. 空闲时执行 `/reload`，或在 `/mcp` 面板按 `r` 只重载 MCP。修改 `tools.json` 或 `config.env` 则需重启。
2. 在 `/mcp` 查看服务来源、状态和工具数。等待后台连接成功，按 Tab 展开工具。连接失败时检查命令、运行时、地址或环境变量；单个服务失败不会阻止其他服务连接。
3. 用 `/tools` 查常驻和按需清单。若浏览器工具在按需池，可以说：「只用工具搜索查找 browser screenshot，列出匹配名称，不操作浏览器。」用 `/context` 核对命中和调用次数。

### Spring AI 官方工具发现与 Lucene

默认用本地 Lucene，不需要向量模型。服务名查询、工具短名与完整注册名的区别见[工具搜索配置](tool-search.md#同时配置内置和-mcp-工具)。

### 可选语义与混合检索

选择 `vector` 或 `hybrid` 前，请阅读[向量服务配置与数据边界](tool-search.md#选择检索方式)。这属于工具搜索配置，不是 MCP 服务连接参数。

### 如何读懂工具统计

`/context` 的当前估算与上一主回合统计口径不同。详见[命中、已加载、已调用与累计成本](tool-search.md#如何读懂工具统计)。

## 服务启停与重载

- 启动时并行连接已启用的服务，不阻塞界面。面板会显示连接中、连接失败和已禁用的服务。
- 在 `/mcp` 按 Enter 启停服务。禁用时立即移除工具并后台关闭连接；启用时连接成功后提供工具。`enabled` 写回条目来源文件，失败时提示仅本次生效。
- 重载按服务名比较配置，新增的连接、删除的移除、参数变化的重连，未变的保留。手改 `enabled` 也会生效。若只需重载 MCP，可用面板 `r` 避免其他配置错误影响本次操作。
- 后台连接结果返回时会检查进程是否关闭、服务是否禁用及条目是否被替换，过期连接不会重新注入。服务同名替换后，旧工具回调不能直接转给新服务执行。
- 退出时清理子进程有 2 秒等待上限，慢进程可能短暂残留。`hidden` 不是停用服务的替代方式。
