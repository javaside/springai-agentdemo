# P0 剩余工作：可选向量检索、融合与默认上下文

用户确认连续实施并允许本地 Ollama 运行已安装模型。基线 c83da7df：官方 Advisor 下 Names 用 Lucene，McpRegistry 持有主实例，SubagentRunner 每派发创建独立实例。继续使用 Java 17、Spring AI 2.1.1，不恢复自研子串搜索、不加同义词、不启用自动翻译。

## 选择与约束

默认 Lucene 不联网。显式 CODETUI_TOOL_SEARCH_STRATEGY=vector 或 hybrid 才读取独立的 CODETUI_EMBEDDING_PROVIDER、MODEL、BASE_URL、API_KEY、TIMEOUT_SECONDS、FALLBACK（后五项同前缀）。不使用聊天密钥或地址。支持 ollama 和 openai-compatible；默认 fallback=lucene，可选 strict 不回退。非法配置明确拒绝，不输出凭据。远程只有明确指定的 HTTPS 地址，HTTP 限本机；不跟随重定向。仅发送已授权候选名称与说明、查询；不发送 schema、调用结果、会话、文件。首次实际语义查询才建向量索引。缓存仅进程内有界，不落盘，模型配置隔离；各派发不共享权限。失败可见，不无限重试，不吞中断。

官方 EmbeddingModel → SimpleVectorStore → VectorToolIndex，按作用域隔离；不新增外部数据库。优先用独立 HTTP 适配两种协议以约束超时和数据发送。评估进程内模型：仓库 core 已有 Transformers 示例，但默认包不捆绑模型及平台相关推理运行时，不自动下载。精确注册名和服务限定沿用现有路径，其他检索用向量或 RRF 融合，优先保留精确短名，最多五项。动态结果数只经对照再推广。/context 和 /mcp 仅展示脱敏状态，不在 UI 线程联网。

P0.3 先测再删重复说明，不削弱权限、记忆、技能、任务与工具可用范围。不把小样本推为默认策略依据。用脱敏固定样本、本地 Qwen3-Embedding:0.6b 和 qwen3.5:9b，不连接外部模型，不运行真实业务工具。记录检索和调用成功率、误调用、请求数、token、耗时；本地无账单，缓存不可观测时记未测。默认 Lucene 零额外请求。独立回归模拟超时、错误响应、密钥隔离及索引清理。
