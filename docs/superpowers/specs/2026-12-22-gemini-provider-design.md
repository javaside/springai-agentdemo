# code-tui 接入 Google Gemini（内置 provider）+ Spring AI 2.1.1 升级 —— 设计

> 日期：2026-12-22　状态：用户已确认（同日；一个分支两个提交，真机由用户提供 key 与代理/中转）
> 范围：仅 `springai-code-tui`（其余五个教学模块不动）

## 1. 意图与目标

用户想在 code-tui 的 `/model` 里直接选 Google Gemini，与现有五家（DeepSeek / 智谱 / 通义 / Anthropic / OpenAI /
OpenCode Go）同等待遇：运行时切换、按项目记忆、思考档位、图片输入、上下文窗口统计与自动压缩、瞬态重试。

**目标**

1. 新增 provider `gemini`，默认模型 `gemini-3.8-flash`（日常编码），`gemini-4-carbon` 放第二位（最难任务）。
2. 思考档位、视觉名单、窗口表、重试判据四条链路对 `gemini` 同样成立。
3. 顺带把 `spring-ai.version` 升到 2.1.1（用户指示；Gemini 模块直接取 GA 版）。

**非目标**

- 不走 Gemini 的 OpenAI 兼容端点（见 §3 淘汰理由）。
- 不接 Vertex AI / Gemini Enterprise（只要 API key 这一条路）。
- 不暴露 Gemini 4 的 `xhigh` 档：Spring AI 2.1.1 的 `GoogleGenAiThinkingLevel` 只有
  `MINIMAL/LOW/MEDIUM/HIGH`（javap 核对），没有透传原生 `thinkingConfig` 的口子。
- 不接 Google Search grounding、cached content、结构化输出专用参数。
- 不改版本号 / CHANGELOG / release-notes（发版时再处理）。

**反目标（做成了也算失败）**

- 其他五家的行为发生任何变化（升级提交必须单独、全量测试全绿）。
- Gemini 流的阻塞迭代跑到 TUI 渲染线程上。
- 4xx（401/403/400）被当成瞬态错误重试。

## 2. 已核准的事实依据

> 全部为 2026-12-22 实测或官方文档原文；未验证的推测不写进设计。

### 2.1 Spring AI 2.1.1

| 事实 | 证据 |
| --- | --- |
| 2.1.1 已发布（2026-12-17） | `curl repo1.maven.org/.../spring-ai-bom/maven-metadata.xml` 列出 `2.1.1`；`spring-ai-google-genai` 同日有 `2.1.1` |
| `spring-ai-anthropic` 2.1.1 把 `anthropic-java-core` 从 3.8.0 升到 **3.18.0** | 两版 pom 对照：2.1.0 `anthropic-java-core 3.8.0`；2.1.1 `anthropic-java-core 3.18.0`（release note #7580「Upgrade Anthropic Java SDK to 3.18.0」） |
| `spring-ai-openai` 2.1.1 仍是 `openai-java-core 4.101.0` | 同上方法，两版一致 → `openai-java-client-okhttp` 不动 |
| `AnthropicProvider` 用到的 SDK 类在 3.18.0 签名未变 | javap：`Timeout$Builder.connect/read/write/request(Duration)`、`AnthropicOkHttpClient$Builder.apiKey/timeout/baseUrl`、`Model.of(String)`、`OutputConfig$Effort.of(String)` 均在 |
| `spring-ai-anthropic` / `spring-ai-openai` 2.1.0→2.1.1 非 aot/autoconfigure 类的 public/protected 成员无差异 | 脚本逐类 `javap -p` diff，输出为空 |
| release note 无 breaking change；与本项目相关的修复：「Gemini streaming finish reason is stop on every chunk」#7453、session「Keep the session context on an empty stream」#7513 | https://github.com/spring-projects/spring-ai/releases/tag/v2.1.1 |

### 2.2 spring-ai-google-genai 2.1.1（GA jar，javap + sources）

- 构建：`GoogleGenAiChatModel.builder().genAiClient(Client).options(GoogleGenAiChatOptions).build()`
  （另有 `toolCallingManager / retryTemplate / observationRegistry` 可选项；`build()` 不传 toolCallingManager 时自建默认）。
- 选项：`GoogleGenAiChatOptions.builder().model(String)`（继承自 `DefaultToolCallingChatOptions.Builder<B>`，链式返回具体 builder）、
  `.thinkingLevel(GoogleGenAiThinkingLevel)`、`.thinkingBudget(Integer)`、`.includeThoughts(Boolean)`。
- 构造器默认 `model = gemini-2.5-flash`（已被 Google 弃用并自动改路由）→ **每请求必须显式传 model**。
- 模块内置 `THINKING_LEVEL_SUPPORT_BY_MODEL` 校验表：表内模型（`gemini-3.5-flash`、`gemini-3.6-flash`、
  `gemini-3-flash-preview` 等）传不支持的档位会抛 `IllegalArgumentException`；**表外模型（`gemini-3.8-flash`、Gemini 4 全系）不校验，交给 API**。
- thought signature：模型返回的签名以 `OpaquePayload(GOOGLE_PROVIDER, "thought_signature")` 挂在 part 上，下一轮回放给 Gemini
  （`withThoughtSignature` → `Part.Builder.thoughtSignature`）——这是选原生模块而非兼容层的关键理由。
- **流式是阻塞的**：`internalStream` 在 `Flux.deferContextual` 里同步调用 `genAiClient.models.generateContentStream(...)`，
  再 `Flux.fromIterable(responseStream)`，没有 `subscribeOn`；`ResponseStream` 实现 `AutoCloseable` 但模块在取消时不 close。
- 错误：`getContentResponse` / `internalStream` 把异常包成 `RuntimeException("Failed to generate content", e)`，
  cause 保留 SDK 的 `com.google.genai.errors.ApiException`（有 `code()`）。模块级 `RetryUtils.DEFAULT_RETRY_TEMPLATE`
  只对 `TransientAiException` / `ResourceAccessException` 重试 → 包成 RuntimeException 后**不会**在模块层重试，由 code-tui 的 `RetryPolicy` 接管。
- **上游缺陷（真机发现）**：模块回放 assistant 的 functionCall 时带 `id`（`toFunctionCall`，`GoogleGenAiChatModel.java:442`），
  但把 `ToolResponseMessage` 映射成 `functionResponse` 时只写 name + response、**丢掉 id**（同文件 304-312 行）。Google 契约要求
  functionResponse 回带 functionCall.id；严格执行的上游报 `400 invalid Gemini function call history: ... missing functionResponse.id`
  ——工具调用后的第二轮必挂。模块内没有可插拔的转换点，由 code-tui 在自建 OkHttpClient 上加应用层拦截器补（§4.2）。
- 依赖（Central pom）：`com.google.genai:google-genai:2.7.0`、`jsonschema-generator:5.0.0`、`spring-ai-model`、`spring-ai-retry`、`spring-context-support 7.1.1`。

### 2.3 google-genai SDK 2.7.0（javap + sources）

- `Client.builder().apiKey(String).clientOptions(ClientOptions).httpOptions(HttpOptions).build()`。
- `ClientOptions.builder().customHttpClient(OkHttpClient)`、`.proxyOptions(ProxyOptions)`、`.maxConnections...`。
- `HttpOptions.builder().baseUrl(String).apiVersion(String).timeout(Integer ms)`；默认
  `baseUrl=https://generativelanguage.googleapis.com`、**`apiVersion=v1`**（`ApiClient.GOOGLE_AI_API_DEFAULT_VERSION = "v1"`，
  可被环境变量 `GOOGLE_GENAI_API_VERSION` 覆盖）——**实施期更正**：设计初稿写成 v1beta 是误读源码里的 `beta → v1beta` 映射，
  线级测试实测请求打的是 `/v1/models/...`。URL = `baseUrl + "/" + 版本化 path`
  （`ApiClient` 源码：`requestUrl = String.format("%s/%s", baseUrl, resolveApiVersionInPath(path, apiVersion))`）。
  流式 path 为 `{model}:streamGenerateContent?alt=sse`（`Models.java`）。
- 鉴权头 `x-goog-api-key`。

### 2.4 Gemini 模型事实（官方文档，2026-12-22）

| 模型 id | 窗口 | 默认输出上限 | 输入模态 | 思考档位（默认档加粗） | 可关思考 | 状态 |
| --- | --- | --- | --- | --- | --- | --- |
| `gemini-3.8-flash` | 1,048,576 | 65,536 | 文本/图像/视频/音频/PDF | low / **medium** / high（minimal 报错） | 否 | 稳定 |
| `gemini-4-carbon` | 1M | 64K | 文本/图像/音频/视频/文档 | low / **medium** / high | 否 | 现役 |
| `gemini-4-neon` | 1M | 64K | 同上 | low / medium / **high** / xhigh | 否 | 现役 |
| `gemini-helium` | 1M | 64K | 同上 | minimal / low / medium / **high** / xhigh | 否 | 现役 |
| `gemini-3.5-flash-lite` | 1M | 64K | 多模态 | **minimal** / low / medium / high | 否 | 稳定 |

来源：模型页 https://aistudio.google.com/docs/models、`.../docs/models/gemini-3.8-flash`（1,048,576 / 65,536 原文）、
思考指南 `.../docs/thinking`（档位表）、`.../docs/gemini-3`（4 系「1M unified tokens」、3.5 Flash-Lite「1M input tokens / 64K」）。
`gemini-3.6-flash` / `gemini-3.1-flash-lite` 的窗口未在官方页核实 → **不进内置清单**（用户可经 `GEMINI_MODELS` 自配，落 128K 保守兜底）。
已弃用不收：`gemini-4-argon`、`gemini-2.5-pro`、`gemini-2.5-flash`。

图像 token 规则（`.../docs/image-understanding`）：两边都 ≤384px 的图 258 token；更大的图按
`crop = floor(min(w,h)/1.5)` 切成 768×768 的 tile，每 tile 258 token（官方例：960×540 → crop 360 → 3×2=6 tile）。

### 2.5 code-tui 现状（源码核对）

- 注册点 `CodeTuiApplication.createProviderRegistry`（列表序即无 key 时的回退序）；无 key 提示文案列了六家 key 名（同文件 224/227 行）。
- 按 provider id 分派的地方只有两处：`ImageProfile.forProvider`（未知落 CONSERVATIVE）、`VisionModels`（按模型前缀）。
- `RetryPolicy.shouldRetry` 只认 `WebClientResponseException` 与 `OpenAIServiceException` 两族 HTTP 状态异常。
- 主流水线已 `subscribeOn(Schedulers.boundedElastic())`（`CodingAgent.java:647`）→ 模块的阻塞流不会压在 TUI 线程。
- 文档同步点：`springai-code-tui/README.md`（第 3、121、165–173 行）、`docs/implementation-map.md`（「6 个 LlmProvider」与顺序行）、
  `src/package/bin/config.env.example`。
- 本机现状：`~/.secrets` 与环境变量里**没有** Gemini key；`curl https://generativelanguage.googleapis.com/v1beta/models` 连接超时（无代理环境变量）。

## 3. 方案选型

| 方案 | 做法 | 取舍 | 结论 |
| --- | --- | --- | --- |
| A. OpenAI 兼容端点 | `OPENAI_BASE_URL=https://generativelanguage.googleapis.com/v1beta/openai/` + `OPENAI_MODELS` | 零代码；但占用 OpenAI 槽位、视觉/窗口/思考全打折、Google 自标 beta、文本 part 上的 thought signature 不透传 | **淘汰**（用户已否） |
| B. 内置 provider + Spring AI 原生模块 | `GeminiProvider` 包装 `GoogleGenAiChatModel` | 签名回放与 parts 转换由官方模块维护；模块流式阻塞、取消不 close 流，需要自己兜 | **采用** |
| C. 绕过模块自写适配 | 直接用 google-genai SDK，自己转 `ChatResponse` | 可做到真异步与取消即关流；但 parts/签名回放逻辑要自己复制维护，升级即漂移 | 淘汰（留作 B 的取消语义无法接受时的后手） |

## 4. 设计

### 4.1 前置：Spring AI 2.1.0 → 2.1.1（独立提交，先合）

- 父 pom：`spring-ai.version` 2.1.1；根 `README.md` 技术栈行同步。
- code-tui pom：`anthropic-java-client-okhttp` 3.8.0 → **3.18.0**（与 2.1.1 的 `anthropic-java-core` 严格一致，注释同步改）；
  `openai-java-client-okhttp` 4.101.0 不动。
- 验证：`mvn -pl springai-code-tui -am clean test` 全绿（必须 clean，见历史教训）；`mvn -DskipTests package` 对齐 CI。
- 不动代码注释里「官方 2.1.0 的 …」类表述——那记录的是行为引入版本，是历史事实。

### 4.2 `GeminiProvider implements LlmProvider`

- `id()` = `gemini`；环境变量 `GEMINI_API_KEY`（必需）、`GEMINI_BASE_URL`（可选）、`GEMINI_MODELS`（可选，`ModelListEnv` 同口径）、
  `GEMINI_PROXY`（可选，见 §4.6）。
- 内置 `MODELS`（首项即默认）：

  | id | 定位说明 |
  | --- | --- |
  | `gemini-3.8-flash` | 主力 · Gemini 3.8 Flash · 日常编码/agent · 默认 |
  | `gemini-4-carbon` | 旗舰 · 最强推理 · 复杂软件工程 |
  | `gemini-4-neon` | Gemini 4 Neon · 前沿智能、出稿快 |
  | `gemini-helium` | 快 · 高并发 · 并行子 agent |
  | `gemini-3.5-flash-lite` | 最便宜 · 高吞吐 |

- **client**（惰性、单例）：`Client.builder().apiKey(key)` +
  `clientOptions(ClientOptions.builder().customHttpClient(okHttp).build())`，其中 `okHttp` 由包私有工厂
  `GeminiProvider.httpClient(LlmTimeouts, proxy)` 构建：`connectTimeout(30s)`、`read/write = LlmTimeouts.readTimeout()`（默认 300s）、
  **不设 callTimeout**（=禁用总时长，与 `OpenAiTimeouts.request=ZERO` 同一策略，空闲兜底交给 `StreamIdleTimeoutProvider`）。
  始终 `.httpOptions(HttpOptions.builder().apiVersion("v1beta")...)`——**版本显式钉住，不吃 SDK 默认的 v1**（实施期 Ruling：
  Google 文档里思考档位、thought signature、Gemini 4 与 `-preview` 模型全部以 v1beta 示例，v1beta 是超集；也不让 SDK
  升级时默认值漂移把用户悄悄换端点）。`GEMINI_BASE_URL` 非空时同一 builder 再 `baseUrl(url)`——语义是**主机根**
  （不含 `/v1beta`，SDK 自动追加）。实施期追加：先经 `stripVersionSegment` 去掉尾斜杠与末尾 `/v1`、`/v1beta`、`/v1alpha`
  ——中转站普遍按 OpenAI 习惯写成 `https://host/v1`，不去掉会拼出 `/v1/v1beta/models/...` 被 404（真机踩到）。
- **HTTP 层补丁 `GeminiFunctionResponseIdInterceptor`**（OkHttp 应用层拦截器，装在 `httpClient()` 里，SDK 克隆 client 时保留）：
  请求体里缺 `id` 的 `functionResponse` 按 name 回填对应 `functionCall.id`（同名并行调用按出现顺序配对；已带 id 的原样保留并消费队列；
  无 id 可回带时原样放行）。与 DeepSeek 思考/视觉「靠 HTTP 层改写请求体」同一手法；上游模块修了（FunctionResponse 带 id）即可删除。
- **重试只有一层（评审期修正）**：google-genai SDK 自带 RetryInterceptor（默认 5 次、指数退避到 60s，408/429/5xx 与
  IOException 都重试），叠在 code-tui 的 `RetryPolicy` 之下会让一次挂死的读超时拖到 5×300s 才交还。
  `HttpOptions.retryOptions(attempts=1)` 关掉（SDK javadoc：0 或 1 即不重试），整条链路只剩 RetryPolicy。
- **代理配错只影响 Gemini 自己（评审期修正）**：`createProviderRegistry` 急切构造七家 provider，构造期解析代理会让
  `socks5://…` 这类笔误把全家启动拖崩；改为 `chatModel()` 时才解析。错误消息与 `toString()` 一律把凭据抹成 `***`
  （配置错误会出现在终端、日志和截图里）。
  read 必须设：模块的阻塞读不响应 Reactor 取消，没有 read 超时时一条挂死的连接会永久占住一个 boundedElastic 线程。
- `options(modelId)`：`GoogleGenAiChatOptions.builder().model(modelId).build()`（不带 timeout 字段，无需 ZERO 守卫）。
- `thinkingCapabilities(modelId)`：`ThinkingCapabilities.effort(false, 档位表)`——`supportsDisable=false`（Gemini 3/4 思考恒开，`minimal` 是「近关」而非关）。
  档位取原生名：3.8-flash / 4-carbon → `low, medium, high`；4-neon → `low, medium, high`（xhigh 不暴露）；helium / 3.5-flash-lite → `minimal, low, medium, high`。
  未知模型（`GEMINI_MODELS` 自配）保守给 `low, medium, high`。
- `options(modelId, config)`：`DEFAULT` → 不设 thinkingLevel（走模型默认档）；`DISABLED` → 由 capabilities 校验拒绝；
  `ENABLED` → `.thinkingLevel(GoogleGenAiThinkingLevel.valueOf(大写档位))`。
- `capabilities(modelId)`：`new ModelCapabilities(VisionModels.supportsImage(modelId), false)`（同 OpenAI/Anthropic）。

### 4.3 线程模型与取消（接受的上游限制）

`stream()` 返回的是「boundedElastic 线程上阻塞迭代」的 Flux：主流水线本就 `subscribeOn(boundedElastic)`，TUI 不受影响。
Esc 取消后，订阅立即 dispose（界面即时），但后台线程会继续读完服务端这一条响应才回池（该条响应的 token 照常计费）；
空闲超时由 OkHttp read 超时兜底释放线程。这是方案 B 的已知代价，写进类注释；要「取消即断连」须走方案 C。

### 4.4 重试

`RetryPolicy.shouldRetry` 增加一族判据（与 OpenAI 分支镜像）：cause 链中出现 `com.google.genai.errors.ApiException` 时，
`code() >= 500 || code() == 429` → 瞬态；`code() >= 400` → 红线否决。`retryAfterMs` 不扩展（ApiException 不公开响应头，退化为指数退避）。

### 4.5 同步点清单（缺一处就打折）

| # | 位置 | 改动 |
| --- | --- | --- |
| 1 | `springai-code-tui/pom.xml` | 加 `spring-ai-google-genai`（版本走 BOM） |
| 2 | `agent/llm/GeminiProvider.java` | 新增 |
| 3 | `CodeTuiApplication.createProviderRegistry` + 无 key 提示文案 | 注册（排 `openai` 之后、`opencode-go` 之前）；文案加 `GEMINI_API_KEY` |
| 4 | `ModelContextWindows.BUILT_INS` | 五个模型记 `1_048_576` |
| 5 | `VisionModels.VISION_PREFIXES` | 五个精确 id（**不用宽前缀 `gemini-`**：TTS/Live/embedding 同前缀，宽前缀会误伤） |
| 6 | `ImageProfile` | 新增 `GEMINI` 档：`maxEdge=2048`、token = tile 数 × 258（§2.4 公式；官方文档口径、未实测）；`forProvider("gemini")` |
| 7 | `RetryPolicy.shouldRetry` | ApiException 分支 |
| 8 | `LlmProvider#id()` javadoc | provider 列表加 `gemini` |
| 9 | `src/package/bin/config.env.example` | `GEMINI_API_KEY / GEMINI_BASE_URL / GEMINI_MODELS / GEMINI_PROXY` 示例行 |
| 10 | `springai-code-tui/README.md`、`docs/implementation-map.md` | 七家、顺序行、差异表加一行 |

### 4.6 代理（我的决定，可否决）

本机直连 Google 超时，没有代理这条 provider 对用户就是摆设。因为 client 本来就是自建 OkHttpClient，顺手支持
`GEMINI_PROXY=http://[user:pass@]host:port`：解析成 `java.net.Proxy`（+ `proxyAuthenticator`），只认 http 类型（HTTPS 走 CONNECT 隧道）。
不读系统属性、不读 `HTTPS_PROXY` 环境变量——与本项目「配置只认显式环境变量」的口径一致。

## 5. 验证

每项都先写失败测试、看到红，再最小实现：

1. **单元**：`GeminiProviderTest`（可用性 / options 带 model / 档位表 / DISABLED 被拒 / 默认清单首项 / `GEMINI_MODELS` 覆盖 /
   `httpClient()` 的 connect、read、callTimeout 三元组 / 代理解析）、`RetryPolicyTest`（ApiException 429/500 重试，400/401/403 否决）、
   `ModelContextWindowsTest`、`VisionModelsTest`（含 `gemini-embedding-2` 必须为 false 的防误伤用例）、`ImageProfileTest`（960×540 → 1548）、
   `CodeTuiApplication` 仅配 `GEMINI_API_KEY` 时注册表激活 `gemini`。
2. **线级（无 key、无外网）**：`GeminiProviderWireTest` 用 `com.sun.net.httpserver` 起本地端点，`GEMINI_BASE_URL` 指过去，断言
   请求路径 `/v1beta/models/<model>:streamGenerateContent`、头 `x-goog-api-key`；回放一段带 functionCall + thoughtSignature 的 SSE，
   断言 `stream()` 产出带 `thought_signature` payload 的 `ToolCallPart`、usage 被记进 `TokenUsageAccumulator`。
3. **真机**：`GeminiRealStreamingToolCallSmokeTest`，`@EnabledIfEnvironmentVariable(named = "GEMINI_API_KEY")` 门控，
   对齐现有 `QwenRealStreamingToolCallSmokeTest` 的形态；需要用户给 key 与可达路径（代理或中转）。
4. **收尾**：`mvn -pl springai-code-tui -am clean test` 全绿 → `mvn -DskipTests package`。

## 6. 留给实现者

- OkHttp 版本冲突排查：SDK 2.7.0 传递的 okhttp 若与 `spring-boot-dependencies` 管理的版本不同，以 `mvn dependency:tree` 实测为准并记录。
- 模块对 `temperature` 默认 0.7；其他 provider 均不显式设温度，Gemini 同样不设（保持模型/模块默认）。
- `includeThoughts` 不设：code-tui 主代码没有 `ReasoningPart` 消费方，拉回思考摘要只多付 token。
- **工具执行链路不受影响**（源码核对）：Gemini 模块与 Anthropic 模块一样，自身的 `toolCallingManager` 只用于 `resolveToolDefinitions`
  （把 `@Tool` 的 JSON Schema 转成 Gemini `FunctionDeclaration`，包在 `GoogleGenAiToolCallingManager` 里）；真正的执行由 code-tui 在
  ChatClient 层挂的 `ResilientToolCallingManager`（`AgentTools.java:845` / `SubagentRunner.java:365`）完成 → 容错白名单对 Gemini 同样生效。
  但 **schema 转换是新风险**：`JsonSchemaConverter` 对 `$ref`/`anyOf`/嵌套 record 的处理未实测 → 线级测试必须用 code-tui 的真实工具类过一遍请求体。
- **依赖与体积**（Central pom）：`google-genai` 2.7.0 传递带入 guava、protobuf-java、google-auth-library-oauth2-http、kotlin-stdlib、
  Jackson 2（`com.fasterxml.jackson`，与 Spring AI 2.1 的 Jackson 3 并存）、okhttp（版本交由 Boot BOM）。发布包预计增大十几 MB，接受。
- **会话回放（真机已验）**：`FileSessionRepository` 只持久化 assistant 的 content + toolCalls，不存 part 上的 thoughtSignature
  payload——`-c` 恢复后发给 Gemini 的 functionCall 是「有 id、无签名」。2026-12-22 真机实测端点**接受**这种历史并正确作答
  （签名是推理连续性的质量要求，不是硬校验）；`GeminiRealStreamingToolCallSmokeTest.restoredHistoryWithoutSignature_isAcceptedByEndpoint`
  钉住该事实，哪天变成硬校验会先红。长期改进（未做）：把签名一并持久化（模块支持从 assistant metadata 的 `thoughtSignatures` 回放）。
