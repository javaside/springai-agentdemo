---
id: minimal
name: 极简
order: 10
description: 常驻四个编码工具，精简环境和记忆上下文
context: {environment: brief, gitStatus: false}
memory: {enabled: false, recall: false}
tools:
  exposure:
    builtin: deferred
    mcp: deferred
    extension: deferred
    direct: [Read, Write, Edit, Bash]
---
优先用最少的上下文完成当前任务。
