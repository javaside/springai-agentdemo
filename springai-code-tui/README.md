# springai-code-tui

基于 Spring AI 2.0 和 [TamboUI](https://github.com/tamboui/tamboui) 的命令行编码智能体。它可以在终端中读写代码、运行命令、调用子 agent，并支持 DeepSeek、智谱 GLM、通义千问、Anthropic、OpenAI、Google Gemini 和 OpenCode Go。

## Agent 预设与工具搜索

从 v1.36.1 升级：开发预设（`dev`）默认让内置工具常驻、MCP 工具按需加载。想让某个服务常驻，在 `mcp.json` 中为它设置 `"exposure": "direct"`，空闲时执行 `/reload`。想让全部获准工具常驻，用 `/preset all`，不用改配置文件。

| 想做什么 | 从这里开始 |
| --- | --- |
| 选择助手的工作方式，或创建自己的角色 | [Agent 预设](docs/guide/agent-presets.md)：`/preset` 切换极简、开发、所有；含编程导师、Java 开发和代码审查示例 |
| 减少每次请求携带的工具定义 | [工具搜索](docs/guide/tool-search.md)：用 `/tools` 看加载原因，用 `/context` 比较成本；不需要 MCP 也能试用 |

## 快速开始（下载发布包）

**前置条件：** JDK 17+，以及至少一家模型服务的 API Key。

从 [Releases](https://github.com/javaside/springai-agentdemo/releases/latest) 下载发布包：

- macOS / Linux：`springai-code-tui-<version>-dist.tar.gz`
- Windows：`springai-code-tui-<version>-dist.zip`

> **重要：本工具不是安全沙箱。** 请只在可以随意丢弃、且已由 Git 干净纳管的项目中运行。不要在 `$HOME`、系统目录或重要仓库中直接使用。完整说明见[安全声明](#安全声明)。

### macOS / Linux

```bash
# 1. 解压程序（下面这个目录是“安装目录”）
tar xzf springai-code-tui-<version>-dist.tar.gz
cd springai-code-tui-<version>

# 2. 创建配置文件
cp bin/config.env.example bin/config.env
```

编辑 `bin/config.env`，取消任意一家 `*_API_KEY` 的注释并填写真实值。例如：

```dotenv
DEEPSEEK_API_KEY=你的key
```

然后进入 code-tui 将要读写的项目，再通过**安装目录中的绝对路径**启动：

```bash
# 3. 这个目录才是“工作目录”
cd /path/to/disposable-git-project
/path/to/springai-code-tui-<version>/bin/code-tui
```

### Windows

解压 `.zip`，在解压后的安装目录打开 CMD 或 PowerShell：

```bat
rem 1. 创建配置文件
copy bin\config.env.example bin\config.env
```

编辑 `bin\config.env`，取消任意一家 `*_API_KEY` 的注释并填写真实值，然后从待处理的项目目录启动：

```bat
rem 2. 进入“工作目录”，再调用“安装目录”里的启动脚本
cd C:\path\to\disposable-git-project
C:\path\to\springai-code-tui-<version>\bin\code-tui.cmd
```

安装目录只用于存放 code-tui 程序；**启动时所在的工作目录才是智能体要操作的项目**。

### 恢复最近一次会话

默认启动会创建新会话。需要恢复当前项目最近一次会话时，加 `-c` 或 `--continue`：

```bash
/path/to/springai-code-tui-<version>/bin/code-tui -c
```

要恢复指定的历史会话，加 `--resume <会话 id 前缀>`：前缀只需能唯一匹配（会话 id 形如
`20260412T093015-1a2b3c`，可在程序内 `/resume` 面板查看）；匹配不到或有歧义时列出候选后退出，
与 `-c` / `--continue` 互斥：

```bash
/path/to/springai-code-tui-<version>/bin/code-tui --resume 20260412T0930
```

### 非交互（脚本）用法

加 `-p` 即非交互模式：跑一个回合后退出，**stdout 只输出最终回复**（进度、工具调用走 stderr），
适合管道与脚本。退出码 0=正常、1=失败、2=模型发起了无法交互的问询；工具权限请求一律
fail-closed 拒绝（可用 `--permission-mode` 或 allow 规则放宽）。

```bash
/path/to/springai-code-tui-<version>/bin/code-tui -p "只回复四个字：收到请讲"
echo "长提示词整段" | /path/to/springai-code-tui-<version>/bin/code-tui -p -        # 提示词从 stdin 读
/path/to/springai-code-tui-<version>/bin/code-tui -p "..." --output-last-message reply.txt   # 回复同时写入文件
# 链式多步：从 stderr 的「（会话 id：…）」行取 id，交给下一步的 --resume
/path/to/springai-code-tui-<version>/bin/code-tui -p "第二步，接着上文" --resume 20260412T093015-1a2b3c
```

### 临时使用环境变量

如果只是临时试用，也可以不创建 `bin/config.env`，直接在启动前设置环境变量：

```bash
export DEEPSEEK_API_KEY=你的key
```

启动脚本的配置查找顺序是：`CODETUI_CONFIG` 指定的文件、安装目录下的 `bin/config.env`、`~/.codetui/config.env`。完整配置项及示例均在 `bin/config.env.example` 中。

## 安全声明

**本工具不是安全沙箱。** 它给智能体开放了对本机文件系统和 shell 的实质性访问能力。有副作用的工具调用会先经过权限管理，但请分清它是什么、不是什么：

> **权限层管的是“要不要做这一步”，不是“能做到多远”。**
> 一旦允许，那次调用就会以你的用户权限执行，不受目录边界约束。

使用建议：

- 只在可以随意丢弃、且已由 Git 干净纳管的目录中运行。
- 不要在 `$HOME`、系统关键目录或重要仓库的根目录运行。
- 审批面板会展示调用目标和理由，不要未经检查就允许。
- “跳过权限检查”模式会跳过全部权限检查，只应在完全清楚后果时使用。
- 联网搜索会把查询词发给第三方搜索服务：博查、智谱与 DeepSeek 是国内服务（查询词不出境），Brave 是美国公司（属于数据出境）。其中智谱搜索按次计费（0.01–0.05 元/次，无免费档）、DeepSeek 搜索按次计费（5 元/千次成功请求，零结果不计费），每次调用都是真实费用（`ZHIPU_SEARCH_ENABLED=0` / `DEEPSEEK_SEARCH_ENABLED=0` 可分别关闭）。

完整安全边界见 [docs/guide/security.md](docs/guide/security.md)，权限规则与模式见 [docs/guide/permissions.md](docs/guide/permissions.md)。

## 核心能力

| 类别 | 能力 |
|------|------|
| 模型与 provider | DeepSeek、智谱 GLM、通义千问、Anthropic、OpenAI、Google Gemini、OpenCode Go；`/model` 运行时切换，选择按项目记忆在 `.codetui/model.json` |
| 编码与联网工具 | 文件读写、Shell、Grep/Glob、任务计划、网页抓取、博查中文搜索、Brave 英文搜索、智谱联网搜索（按次计费，`ZHIPU_SEARCH_ENABLED=0` 可关）、DeepSeek 联网搜索（按次计费，`DEEPSEEK_SEARCH_ENABLED=0` 可关）、向用户提问 |
| 权限与安全 | 有副作用的调用执行前审批；`Shift+Tab` 切换默认、自动接受编辑、计划、跳过权限检查四种模式 |
| 子 agent 与计划 | `Task`、`ParallelTasks`、后台任务、计划面板和任务面板；自定义子 agent——往六层约定目录（如 `<root>/.codetui/agents/reviewer.md`）放一个 .md 即新增或覆盖内置，`/reload` 即时生效 |
| 自主目标循环 | `/goal` 设定完成条件，agent 跨轮自主推进：独立小模型逐轮评估、结论注入下一轮，三重熔断 + 两级 Esc |
| 会话与记忆 | `-c` 恢复会话、自动/手动上下文压缩、项目级长期记忆、`AGENTS.md` 项目指令 |
| 扩展与多模态 | MCP、Skills、视觉输入、回合中插话 |
| 终端注意提示 | 任务完成或需要你回答/确认时，改写 tab 标题（`⏳ 等待你的输入` / `✓ 已完成`）并响一声铃——切去别的窗口也看得出它在等你（见 [docs/guide/reference.md](docs/guide/reference.md#终端注意提示tab-标题--响铃)） |

DeepSeek 现役内置模型为 `deepseek-flash`（快 · 便宜 · 支持图片）与 `deepseek-v4-pro`（强推理，
不支持图片）。2026-09-21 官方把原 `deepseek-v4-flash`（纯文本）与 `deepseek-v4-flash-vision-exp`
（视觉实验）合并为 `deepseek-flash`；旧名仍可调用，`model.json` 里存旧名会自动升级。更早的
`deepseek-chat` / `deepseek-reasoner` 已停用。

子 agent 默认跟着主 agent 当前的模型；想让某一次委派换一个模型（比如同一份材料分别找不同模型
评审、对比结论），用自然语言提出即可，例如「分别用 DeepSeek 和 OpenAI 的模型评审这份设计」——
主 agent 会据此只给这一次 `Task`/`ParallelTasks` 调用带上对应的模型，不影响其他委派或它自己的
模型。没有专门的斜杠命令；可选模型与 `/model` 选择器里看到的一致，机制细节见
[subagent.md §3.1](docs/guide/subagent.md#31-子-agent-指定模型2026-09-09)。

## MCP 工具太多时，如何减少每次请求的开销？

在 `.codetui/mcp.json` 或 `~/.codetui/mcp.json` 中，给工具较多的服务加上 `"exposure": "deferred"`。空闲时执行 `/reload`，等 `/mcp` 显示已连接，再用 `/context` 检查「常驻工具」里的 `toolSearchTool` 和「按需加载工具池」里的全部候选。回合结束后再看「上一回合 · 主 Agent 按需工具」，确认哪些阶段发生了：搜索命中不等于已加载，加载也不等于实际调用。

常用服务可显式设为 `direct`，不希望提供给模型的服务可设为 `hidden`。隐藏不会停止服务进程。详见 [MCP 服务配置](docs/guide/mcp.md#按需发现工具) 和 [工具搜索的检索方式与数据边界](docs/guide/tool-search.md#选择检索方式)。

## 常用操作

- `/model`：切换模型；在列表按 `→` 进入当前高亮模型的思考设置（模式开关 + provider 原生强度/token 预算），按模型独立记忆。
- `/preset <id>`：空闲时保存选择，下一回合生效。只试用一次可用 `bin/code-tui --preset minimal`。
- `/tools`：查看工具加载状态和规则来源。`/context`：查看上下文构成、缓存命中率和[工具成本统计](docs/guide/tool-search.md#如何读懂工具统计)。`/compact` 手动压缩历史，按最近 20 条事件对齐完整轮次；自动压缩按模型窗口估算，两者都保留原始日志。
  - 提示「无需压缩」表示没有可归档的完整轮次。较早历史须能装进**一次**摘要请求，不会递归分块。摘要超限、为空或失败时不写入新边界；自动压缩未成功时，完整主请求仍须通过预算检查。若输入超限，请缩短输入、换更大窗口的模型或开新会话。
  - 恢复旧会话时，若压缩边界拆散工具调用与结果，只在活跃视图补回能唯一匹配的完整调用组，不改旧日志、不重跑工具。无法安全配对时会停止发送和压缩，请开新会话。
- `/skills`、`/skill`：管理技能、为本条消息指定技能。`/reload`：空闲时重载预设、技能、子 Agent 和 MCP 配置。
- `/mcp`：Enter 启停服务，`r` 重载 `mcp.json`。修改 `config.env` 或 `tools.json` 需重启。
- `/tasks`：查看后台任务。
- `/goal <条件>`：设定目标循环——agent 跨轮自主推进（每轮结束由独立小模型评估是否达成，未达成则带着结论继续），配轮数 / 无进展 / token 预算三重熔断与两级 Esc（暂停 → 终止，发消息即恢复）；`/goal` 查看状态面板与最近评估轨迹，`/goal stop` 清除；`/goal-pause` / `/goal-resume` / `/goal-stop`，goal 随会话落盘、`-c` 可续。
- `/continue`：继续执行恢复会话中未完成的计划。
- `/resume`：会话面板——列出历史会话（本地时间 + 首条用户消息摘要，★ 标记当前会话，摘要后台补齐）；`↑↓` 选择，Enter 恢复、`f` 分叉选中会话、`d` 删除（两段式确认，当前会话不可删）、Esc 关闭。
- `/fork`：分叉当前会话——历史复制到新会话并切换过去，原会话原样保留。
- `/init`：让 agent 分析项目并生成/改进项目级 `AGENTS.md`（已有则在原内容基础上改进，不整篇重写；启动时一次性加载，重启后生效）。
- `/review`：让 agent 只读审查工作树的改动——正确性 / 安全 / 测试 / 可维护性四维度、按严重程度输出问题（非 git 目录会直接提示拒绝）。
- `/diff`：不经模型即时查看工作树改动——`git diff` 逐字显示（`+` 行绿、`-` 行红）+ 未跟踪文件清单（只列名字和大小），忙时可看，Esc 不取消（亚秒级）。
- `Shift+Tab`：循环切换权限模式。
- `Esc`：取消当前回合。
- `Ctrl+C`：退出。

完整按键和斜杠命令见 [docs/guide/reference.md](docs/guide/reference.md)。

## 配置与数据位置

### 模型与运行配置

推荐直接编辑发布包中的 `bin/config.env`。至少配置一家 provider：

```dotenv
DEEPSEEK_API_KEY=你的key
# ZHIPU_API_KEY=你的key
# DASHSCOPE_API_KEY=你的key
# ANTHROPIC_API_KEY=你的key
# OPENAI_API_KEY=你的key
# GEMINI_API_KEY=你的key        # Gemini 走原生 API；国内直连不通时另配 GEMINI_PROXY 或中转 GEMINI_BASE_URL
# OPENCODE_GO_API_KEY=你的key
```

还可以配置各家的 `*_BASE_URL`、`*_MODELS`，以及 LLM 超时、子 agent 并发数、联网搜索 Key、GitHub 提交署名（`CODETUI_CO_AUTHOR`，默认关闭）和 `JAVA_OPTS`。请以 `bin/config.env.example` 中的说明为准，避免在多处维护重复的配置清单。

### /goal 目标循环

`/goal` 的评估器、熔断与节奏全部由 `CODETUI_GOAL_*` 环境变量调节（同上可写进 `bin/config.env`）：

| 变量 | 默认 | 说明 |
|------|------|------|
| `CODETUI_GOAL_EVALUATOR_MODEL` | 空 | 独立评估器模型（`providerId:modelId`）；空 = 跟随当前模型 |
| `CODETUI_GOAL_MAX_TURNS` | 0（无上限） | 自动轮上限（用户消息轮不计入）；0 = 无上限（对齐 Claude Code/Codex 默认不设轮数闸门），显式设值钳 1–200 |
| `CODETUI_GOAL_STALLED_LIMIT` | 3 | 连续「无进展」判定达到该次数即暂停（STALLED） |
| `CODETUI_GOAL_TOKEN_BUDGET` | 0（关闭） | 本 goal 的 token 预算（相对激活时的增量计账）；0 = 关闭（默认无预算熔断，仅展示消耗） |
| `CODETUI_GOAL_TURN_GAP_SECONDS` | 3 | 轮间可视倒计时秒数；0 = 背靠背连发 |
| `CODETUI_GOAL_ERROR_RETRY` | 2 | 回合错误自动续跑次数（连续 `+1` 次即暂停） |
| `CODETUI_GOAL_EVAL_FAIL_LIMIT` | 2 | 评估器调用异常 / 超时达到该次数即暂停（EVALUATOR） |
| `CODETUI_GOAL_PROTOCOL_FAIL_LIMIT` | 3 | 评估输出解析失败达到该次数即暂停（PROTOCOL） |
| `CODETUI_GOAL_EVAL_TIMEOUT_SECONDS` | 60 | 单次评估调用的超时 |

熔断均为暂停语义（发消息可恢复并清零计数）；预算与轮数只在自动轮派发决策点清算，进行中的轮放行到轮末。
轮数与预算默认均无上限——停止只靠评估器判定（SATISFIED/IMPOSSIBLE）与 STALLED/ERROR/EVALUATOR/PROTOCOL 四族熔断及两级 Esc；
长任务无人值守前建议显式设 `CODETUI_GOAL_MAX_TURNS` / `CODETUI_GOAL_TOKEN_BUDGET` 兜底。无上限时界面与前缀展示 `N/∞`。

### 任务面板过期提醒

控制器建过 TodoWrite 清单后，若连续 N 次工具调用未再更新且清单仍有未完成项，会把清单快照追加进
工具结果尾部提醒模型更新（只进模型上下文，scrollback 不显示）：

| 变量 | 默认 | 说明 |
|------|------|------|
| `CODETUI_TODO_REMIND_EVERY` | 8 | 触发阈值（控制器级工具调用次数）；清单更新后重新计数，`/clear` 清空快照；0 = 关闭 |

### 生命周期钩子（hooks）

在四个生命周期时点自动执行你配置的 shell 命令：`PreToolUse`（工具执行前，钩子 `exit 2` 可拦截
本次调用并把 stderr 作为理由回给模型）、`PostToolUse`（工具执行后，stdout 追加进工具结果，常用来
挂 lint / format 检查）、`Stop`（回合结束通知）、`SessionStart`（启动通知）。

- 配置放 `~/.codetui/hooks.json`（用户层）或工作目录 `.codetui/hooks.json`（项目层），同事件合并
  全部执行；格式、stdin payload 字段与退出码语义见 [reference.md](docs/guide/reference.md#生命周期钩子hooks)。
- 项目层随仓库分发、默认不执行：在 `/hooks` 面板按 `t` 信任（即时生效；文件内容再改需重新信任）。
- 每条钩子可配 `timeout`（秒），默认 60、上限 120。

### 项目数据

code-tui 在工作目录的 `.codetui/` 下保存项目级数据，主要包括：

- `sessions/`：会话事件；
- `memory/`：长期记忆；
- `model.json`：上次选择的模型；
- `thinking.json`：各模型的思考模式与强度（仅对主/子 agent 生效，摘要与网页抽取沿用官方默认）；
- `mcp.json`：项目 MCP 配置；
- `permissions.json`：项目权限规则；
- `hooks.json`：项目层生命周期钩子（首次使用需在 `/hooks` 面板信任）。

这些数据按项目隔离。`-c` 只恢复最近会话，不恢复上次的权限模式；权限模式每次启动都回到默认档。

### 日志

- 使用 `bin/code-tui` 或 `bin\code-tui.cmd`：默认写入安装目录下的 `logs/`，安装目录只读时回退到 `~/.codetui/logs/`。
- 直接 `java -jar` 或通过 Maven 运行：写入 `~/.codetui/logs/`。
- 日志只写文件，最低级别固定为 `INFO`；单文件 10 MB，保留 7 天，总量上限 100 MB。

## 从源码构建与运行

在仓库根目录执行：

```bash
mvn -pl springai-code-tui -am package
```

至少设置一家 provider 的 API Key，然后从一个安全的工作目录运行构建产物：

```bash
export DEEPSEEK_API_KEY=你的key
cd /path/to/disposable-git-project
java -jar /path/to/springai-agentdemo/springai-code-tui/target/springai-code-tui.jar
```

源码构建同样要求 JDK 17+ 和 Maven 3.9+。

## 制作发布包

维护者在仓库根目录执行：

```bash
mvn -pl springai-code-tui -am clean package -Pdist
```

`-am` 不可省：本模块依赖同仓库的 `springai-tamboui-inline-patch`（不发布到远程仓库），
不带 `-am` 时本地 `~/.m2` 没装过同版本就会依赖解析失败。

产物位于 `springai-code-tui/target/`：

- `springai-code-tui-<version>-dist.tar.gz`
- `springai-code-tui-<version>-dist.zip`

归档包含启动脚本、配置示例、主 JAR、全部运行期依赖、使用指南、`LICENSE` 和 `NOTICE`，解压后无需 Maven 即可运行。

## 使用指南

| 文档 | 内容 |
|------|------|
| [security.md](docs/guide/security.md) | 安全边界、权限层已知限制和使用建议 |
| [permissions.md](docs/guide/permissions.md) | 审批面板、规则 DSL、权限模式和内置底线 |
| [background-agent.md](docs/guide/background-agent.md) | 后台子 agent、结果回收、面板和权限矩阵 |
| [subagent.md](docs/guide/subagent.md) | 子 agent 实现原理：三种执行模式、指定模型、结果回收与取消语义、自定义子 agent（六层目录 + 热重载） |
| [vision.md](docs/guide/vision.md) | 视觉输入、模型支持、限制和图片处理 |
| [agent-presets.md](docs/guide/agent-presets.md) | 选择和自定义 Agent 预设、继承规则、项目确认 |
| [tool-search.md](docs/guide/tool-search.md) | 工具按需加载、检索方式、权限优先级和成本统计 |
| [mcp.md](docs/guide/mcp.md) | MCP 的 stdio / Streamable HTTP 配置和运行期管理 |
| [skills.md](docs/guide/skills.md) | 技能目录、`SKILL.md` 格式和热加载 |
| [interjection.md](docs/guide/interjection.md) | 回合中插话的用法和消息位置 |
| [reference.md](docs/guide/reference.md) | 按键、斜杠命令和已知限制 |

阅读源码时，可在仓库中打开 `springai-code-tui/docs/implementation-map.md`，按功能查找入口、关键类和设计取舍。这份开发索引不随运行包分发。
