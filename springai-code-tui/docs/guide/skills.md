# 技能配置（Skills）

> 本页内容对应 README 的「技能配置」章节。


技能（Skill）是一份 Markdown 指令文件（`SKILL.md`），描述「遇到某类任务时该怎么做」。模型会按需自动调用（`/skills` 查看清单、`/skill` 手动指定），把该文件正文注入到当前这条消息，从而在特定场景下给模型专门的方法论/操作规程。

### 装好技能后，为什么当前助手看不到？

先用 `/context` 查看当前 [Agent 预设](agent-presets.md)，再用 `/tools` 检查 `Skill`。极简预设默认关闭技能。自定义预设既要允许 `Skill` 工具，也要启用 `skills.enabled`；若设置了 `skills.include`，还要列出对应技能名。`/skill` 手动指定也不能绕过这些限制。

`/skills` 中的启用状态和预设范围是两层设置。切换预设不会删除技能文件，也不会自动恢复用户已禁用的技能。修改技能或预设文件后，请在空闲时执行 `/reload`。

### 从哪里读取（六层目录）

启动时扫描**六个文件系统目录**，每个技能是**一个子目录、里面放一个 `SKILL.md`**。

表中 `.claude/skills` 与 `.agents/skills` 的四行是**兼容层**——开源技能项目的通用安装命令
（如 `npx skills add <owner>/<repo>`，skills.sh 生态）按检测到的 agent 定向落目录，不会写进
`.codetui`：Claude Code 生态落 `.claude/skills`，agents.md 通用标准（Cursor / Codex / Copilot /
Gemini CLI / OpenCode 等的项目级）落 `.agents/skills`。code-tui 直接读这两个约定，
**别家的安装命令装完即可用**，不必手动拷贝：

| 层 | 路径 | 来源标签 |
|---|---|---|
| 用户·兼容 | `~/.claude/skills/<技能名>/SKILL.md` | `用户·claude` |
| 用户·兼容 | `~/.agents/skills/<技能名>/SKILL.md` | `用户·agents` |
| 用户·自有 | `~/.codetui/skills/<技能名>/SKILL.md` | `用户` |
| 项目·兼容 | `<项目根>/.claude/skills/<技能名>/SKILL.md` | `项目·claude` |
| 项目·兼容 | `<项目根>/.agents/skills/<技能名>/SKILL.md` | `项目·agents` |
| 项目·自有 | `<项目根>/.codetui/skills/<技能名>/SKILL.md` | `项目` |

- **优先级 = 表格从上到下，同名后者覆盖前者**。两条原则：**项目 > 用户**（仓库可覆盖个人版），
  **自有 > 兼容**（同 scope 内 `.codetui` 覆盖 `.claude`/`.agents`——code-tui 自己的目录有最终话语权）。
- **同名不会重复**：安装器把同一技能写进多个目录（镜像仓库常把 `.claude/skills` 与 `.agents/skills`
  维护成字节级镜像）时，按 frontmatter `name` 去重只保留一条。**防重复靠去重，不靠少读目录**——
  而只认一个目录会在「只装了 Claude 生态」或「只装 Codex/Cursor 生态」的机器上漏技能。
- **技能名 = frontmatter `name`**；目录不存在的层**静默跳过**；某层解析报错只跳过该层，不影响其他层、也不崩启动。
- **无 classpath 内置层**——只有上面六个磁盘目录（没有随 jar 打包的内置技能）。
- 记忆/会话/MCP/模型偏好用的仍是 `.codetui/` 一套目录约定（`~/.codetui/` 与 `<项目根>/.codetui/`；
  其中会话、记忆与模型偏好只有项目级）——技能是唯一读外部目录约定的例外，理由见上。

### SKILL.md 格式

YAML frontmatter（至少 `name` 与 `description`）+ 正文：

```markdown
---
name: systematic-debugging
description: Use when encountering any bug, test failure, or unexpected behavior, before proposing fixes
---

# Systematic Debugging

...方法论/操作步骤正文（会被注入给模型）...
```

- `description` 决定模型「何时该调用」——写清触发场景，别只写标题。
- 正文即注入内容；过长会占用上下文，按需精简。

### 目录布局示例

```
~/.codetui/skills/                     # 自有用户层
├── systematic-debugging/
│   └── SKILL.md
~/.claude/skills/                      # 兼容用户层（npx skills add 常见落点）
└── design-taste-frontend/
    └── SKILL.md

<项目根>/.codetui/skills/              # 自有项目层（最高优先级）
└── writing-plans/
    └── SKILL.md                       # 项目专属，随仓库提交
<项目根>/.agents/skills/               # 兼容项目层（镜像仓库常与 .claude/skills 双写）
└── seam-craft/
    └── SKILL.md
```

### 生效与热加载

- 运行中新增/删除/修改 `SKILL.md` 后，在 code-tui 里执行 **`/reload`** 重扫六层目录即生效——**无需重启**；即便启动时零技能，也能 `/reload` 出第一个新增技能。
- `/skills` 管理（启用 / 禁用）技能，`/skill` 为本条消息手动指定一个技能；`/reload` 会把清单（含禁用标记）打进 scrollback。

### 启用 / 禁用技能

装多了技能之后，每个技能的名字和描述都会进 `Skill` 工具的描述（`<available_skills>`），每回合都为用不上的技能付上下文，模型还会被不相关的描述牵着调用。在 code-tui 里执行 **`/skills`** 打开管理面板：

| 按键 | 作用 |
|---|---|
| ↑↓ / k j | 移动高亮 |
| 1-9 | 移到第 n 项（只移高亮，不隐式确认） |
| Enter / 空格 | 切换当前行：启用 ↔ 禁用 |
| Esc | 关闭面板 |

每行 `✓` 启用、`○` 禁用（禁用行置灰）。切换**即时生效**：不用 `/reload`、不用重启，模型下一次请求就看到新清单；回合进行中也能开、也能切。

禁用一个技能意味着：

| 对象 | 禁用后 |
|---|---|
| 模型看到的 `Skill` 工具描述 | 不含该技能（上下文随之变小） |
| 模型调 `Skill("X")` | 拿到一句指路提示（「已被用户禁用，不要重试」），不会注入正文 |
| `/skill` 手动挂载 | 选择器里看不到它；挂载后、发送前被禁用的，本条消息**不挂载**照常发送并给一行提示（`/queue` 与排队出队同一守卫）；输入框上方的 🎯 标签会改口「已禁用，发送时不会加载」，再启用后又可带上 |
| 子 agent | 同主 agent（共用同一个 `Skill` 工具） |
| 全部禁用 | `Skill` 工具仍在（描述为空清单）；调用拿到指路提示（点名某个禁用技能 → 「已被用户禁用」，其它名字 → 「已全部禁用」）；`/skills` 里随时能再启用 |
| `code-tui -p`（headless） | 读同一份配置，同样遵守 |
| `/reload` | 不会复活已禁用的技能（禁用状态与目录内容是两回事） |

禁用名单落盘在 **`<项目根>/.codetui/skills.json`**（仅项目级，与 `model.json` / `thinking.json` 同一套约定；`.codetui/` 通常已在 `.gitignore` 里）：

```json
{
  "version" : 1,
  "disabled" : [ "hyperframes", "brainstorming" ]
}
```

- 只记禁用项，启用是缺省态；技能名以 frontmatter `name` 为准、大小写敏感。名单里已不在磁盘上的名字无害。
- 可以手改，但请守格式：`version` 必须是 `1`，`disabled` 必须是字符串数组（缺省视为空）。文件不合法时 code-tui 会打一条 WARN、**按全部启用处理**，且**原文件不动**。
- 写回失败（磁盘只读、目录被占）时面板会给「仅本次运行，写回 skills.json 失败」的提示：本进程内禁用仍生效，重启后恢复。

> 模型自己用 Write 改这个文件会被权限层询问（`.codetui` 在内置写检查里）——启停是用户的操作，不该由被启停的对象悄悄改写。

### 装第三方技能

第三方技能仓库通常自带安装命令（`npx skills add <owner>/<repo>`、各家 agent 的 plugin/skill 安装等），
多数最终落到 `.claude/skills` 或 `.agents/skills`——code-tui **直接就能读到**，装完 `/reload` 即可见。

仓库若只是源码里带了 `skills/<名>/SKILL.md` 布局（如 [chrome-devtools-mcp](https://github.com/ChromeDevTools/chrome-devtools-mcp/tree/main/skills)），
手动拷到任一层即可：

```bash
# 全局对所有项目生效（拷进兼容层，Claude Code 等别的 agent 也能用）
mkdir -p ~/.claude/skills
cp -r /path/to/chrome-devtools-mcp/skills/chrome-devtools ~/.claude/skills/
# 或只对当前项目生效
cp -r /path/to/chrome-devtools-mcp/skills/chrome-devtools <项目根>/.agents/skills/
```

放好后 `/reload`，`/skills` 即可见。

> 注意：技能是**软引导**（提示模型「该怎么做」），并非硬约束——例如它可引导模型优先用 `take_snapshot`（文本）而非 `take_screenshot`，但**挡不住**模型把大文件/图片读进上下文。真正防止上下文被撑爆需在代码层加防线（工具输出限幅、拒读二进制），技能只降低触发概率。

