# Agent 预设：选择和定制助手的工作方式

[返回使用说明](../../README.md) · [工具搜索](tool-search.md) · [命令参考](reference.md) · [权限规则](permissions.md)

**预设是当前助手的一组工作配置。** 你可以让它以编程导师的口吻回答，也可以限制工具、选择技能、关闭持久记忆或减少环境信息。`minimal`、`dev`、`all` 是随程序提供的三份定义，不是仅有的三种选择。

| 想做什么 | 使用什么 |
| --- | --- |
| 改变当前助手的角色、行为和上下文 | Agent 预设 |
| 在允许的工具中找到暂时没有加载的工具 | [工具搜索](tool-search.md) |
| 为特定工作提供一套可复用流程 | [Skills](skills.md) |
| 将一部分工作委派给其他助手 | [子 Agent](subagent.md) |
| 接入外部服务 | [MCP](mcp.md) |

即使没有 MCP，也能自定义预设。改变角色不要求改变工具；工具搜索也不要求先创建预设。

## 选择、切换与恢复

在终端输入 `/preset` 后按 Enter，或在命令后输入一个空格。用 ↑↓ 选择，Tab 补全，Enter 确认，Esc 收起菜单。也可直接输入完整 ID：

```text
/preset minimal
/tools
/context
```

空闲时切换，**下一回合生效**。当前对话和模型不变，不重启 MCP，也不会把已启动的后台任务改成另一个角色。回到日常开发用 `/preset dev`。

仅试用一次时，在解压目录运行：

```bash
bin/code-tui --preset minimal
```

Windows 使用 `bin\code-tui.cmd --preset minimal`。`--preset=all` 也可用。启动参数只覆盖本次启动，不写入默认选择。

| 内置预设 | 默认直接提供的工具 | 环境与记忆 |
| --- | --- | --- |
| `minimal` 极简 | 只启用 Read、Write、Edit、Bash；不含搜索入口、技能、子任务或 MCP | 简短环境，不注入 Git 状态，关闭持久记忆和历史召回 |
| `dev` 开发（默认） | 遵循工具配置。未指定时内置常驻，MCP 和扩展按需 | 完整环境、Git 状态、持久记忆和历史召回 |
| `all` 所有 | 全部获准工具常驻，即使工具或服务配置为 `deferred` | 同开发 |

**工具配置给默认值，预设可覆盖加载偏好，但不能绕过禁用、隐藏和权限限制。** 默认进入开发模式、`--preset dev` 和 `/preset dev` 的加载规则相同。例：浏览器服务配置 `deferred`，开发模式下按需，切换到所有后常驻，切回开发又按需；原配置文件不会被改写。查看[规则优先级](tool-search.md#哪条规则生效)。

## 创建第一份预设

1. 在用户目录建立 `~/.codetui/presets/`（Windows 为 `%USERPROFILE%\.codetui\presets`）。
2. 将下面内容保存为 UTF-8 文件 `teacher.md`。只复制代码块内部内容，第一行必须是 `---`。
3. 在空闲的 code-tui 中执行 `/reload`，再输入 `/preset teacher`。
4. 发送「解释 Java 的 try-with-resources」。用 `/tools` 对照显式选择 `dev` 时的结果：两者应有相同的工具偏好，区别在回答方式。

```markdown
---
id: teacher
name: 编程导师
description: 用最小示例解释 Java 概念
---
先解释原理，再给出一个最小可运行示例，最后给一道练习题。
不要在练习题后直接给出答案。
```

两条 `---` 之间是 YAML 配置，之后是追加到角色说明的 Markdown 正文。按 **ID** 选择，不按文件名或中文名称选择。正文只作为指令，不执行脚本，也不能替换项目规范或权限要求。

## 更多可直接使用的示例

### Java 开发：保留轻量上下文，常驻六个编码工具

保存为 `java-dev.md`，执行 `/reload`、`/preset java-dev`。此示例继承极简预设，额外启用 Grep、Glob，不启用工具搜索。

```markdown
---
id: java-dev
name: Java 轻量开发
extends: minimal
order: 10
context:
  gitStatus: true
tools:
  include: [Read, Write, Edit, Bash, Grep, Glob]
  exposure:
    direct: [Read, Write, Edit, Bash, Grep, Glob]
---
优先沿用项目现有的 Java 版本和构建工具。
修改后运行受影响模块的测试，说明验证范围和未验证项。
```

这里必须列全六个工具。只写 `[Grep, Glob]` 会**替换**父预设的四项列表，而不是在它后面增加两项。

### 四个核心工具加搜索入口

`dev` 和 `all` 默认选中全部内置工具，因此也包含 `toolSearchTool`。`minimal` 只选四个。要在极简基础上提供搜索入口并按需发现 Grep，保存以下预设：

```markdown
---
id: light-search
name: 轻量搜索
extends: minimal
tools:
  include: [Read, Write, Edit, Bash, toolSearchTool, Grep]
  exposure:
    deferred: [Grep]
---
```

首包是四个核心工具加 `toolSearchTool`。若从允许列表移除 Grep，搜索工具仍在，查询返回空列表。若移除 `toolSearchTool`，Grep 不会自动变成常驻。选择入口本身不会扩大允许范围。

### 代码审查：缩小工具范围，不委派任务

保存为 `review-local.md`，执行 `/reload`、`/preset review-local`。这是持续使用的角色配置，不等于执行一次 `/review`。

```markdown
---
id: review-local
name: 本地代码审查
extends: dev
context: {environment: full, gitStatus: true}
memory: {enabled: false, recall: false}
skills: {enabled: false}
subagents: {enabled: false}
tools:
  include: [Read, Grep, Glob]
---
只审查用户指定的文件。按严重程度给出文件、行号、触发条件和修复建议。
没有明确证据时标注待验证，不直接修改文件。
```

该示例没有 Bash，不能直接执行 `git diff` 或构建命令。可提供具体文件或把差异贴进对话。**限制工具不是操作系统沙箱**；若重新加入 Bash，仍有可能通过命令写文件。真正的执行限制见[权限规则](permissions.md)。

## 字段与继承

除 `id` 和 `name` 外均可省略。布尔值使用 `true`、`false`，列表使用 YAML 数组。不要填 `null`、重复键或未知字段。

| 字段 | 类型和含义 |
| --- | --- |
| `id` | 唯一字符串，匹配 `^[a-z][a-z0-9-]*$`。例如 `java-dev`，不能写 `Java_Dev` |
| `name` | 非空显示名，可用中文 |
| `description`、`order` | 说明字符串和排序整数，默认空说明和 100。按内置、用户、项目分组，组内按 order、ID 排序 |
| `extends` | 只允许一个内置 ID，省略等于 `dev`。不能继承自定义预设、路径或 URL |
| `context.environment` | `full` 完整环境、`brief` 简短目录信息、`off` 不注入该项内容 |
| `context.gitStatus` | 是否注入 Git 状态，独立于环境详略 |
| `memory.enabled` | 是否启用持久记忆工具和自动记忆说明 |
| `memory.recall` | 是否提供历史事件召回工具 `conversation_search` |
| `skills.enabled`、`skills.include` | 技能开关和允许的技能名列表，使用已安装的实际名称 |
| `subagents.enabled`、`subagents.include` | 委派开关和允许的子 Agent 名列表，不会为子任务额外授权 |
| `tools.include`、`tools.exclude` | 业务工具允许范围和排除列表，使用 `/tools` 中的完整注册名，排除优先 |
| `tools.exposure.builtin`、`tools.exposure.mcp`、`tools.exposure.extension` | 对应来源的加载偏好：`direct` 或 `deferred` |
| `tools.exposure.direct`、`tools.exposure.deferred` | 按完整注册名列出来源偏好的例外。合并后同一名称不能同时出现在两个列表 |

**合并规则**：身份、说明和排序不继承；其余按字段继承，子项覆盖同名字段，数组整项替换。正文追加，不做变量展开。将父定义中的某个常驻工具改为按需时，应同时更新 `direct` 列表以避免冲突。

**允许范围与加载偏好不同**：省略 `include` 沿用父项，`include: []` 不允许任何该类能力。`tools.include: []` 不提供业务工具，也没有搜索入口。给被排除的工具设置 `direct` 不会让它重新可用。预设里不配置搜索算法、向量模型或检索开关。

关闭记忆不会删除文件或清空当前会话，也不会擦除已读入历史和摘要的内容。普通文件工具若仍被授权，仍能访问相关文件。切换预设不会重新计算旧回合的统计。

## 项目预设与信任

用户级预设放在 `~/.codetui/presets/`，项目级放在项目根的 `.codetui/presets/`。直接放置 `.md` 文件，不要与内置或其他来源 ID 重名。

首次使用项目预设（例如 `team-review`）：

1. `/reload` 后输入 `/preset team-review`，核对来源路径、角色正文、工具和记忆设置。
2. 只有信任这些内容时才执行 `/preset --confirm team-review`。不想启用就不要确认。
3. 修改内容后重新加载并确认。不要依靠非交互启动参数绕过首次确认。

选择保存在用户侧 `~/.codetui/preset-selection.properties`。启动时依次使用命令行指定、该项目的已保存选择、用户通用选择、默认 `dev`。切换到内置或用户预设会清除当前项目的选择覆盖。若旧选择已失效，重新选择有效预设，不要把同名文件当成原来的授权。

## 常见问题

| 现象 | 处理 |
| --- | --- |
| 新文件没有出现在补全中 | 检查目录、`.md` 后缀、两条分隔线和唯一 ID，然后在空闲时 `/reload` |
| 重载失败 | 查看报错文件，检查字段类型、重复键、继承和两种加载列表冲突。重载失败保留上次有效列表 |
| 已选极简仍有额外常驻工具 | 查 `/context` 确认当前预设，检查是否用自定义 `include` 替换了极简的四项列表 |
| 明明启用了技能或子任务却无法使用 | 同时检查能力开关、允许列表、Skill 或 Task 工具范围以及权限。列表不会安装技能或创建子 Agent |
| 只想换工具加载方式 | 不必创建预设，直接配置 [tools.json](tool-search.md#配置参考) 并重启 |
