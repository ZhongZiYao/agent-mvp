# 长期记忆：触发与持久化三家对比 + 本项目最小化改造建议

> 目的：把「触发（谁在什么时候决定抽）」与「持久化（存哪、怎么去重、怎么读回来）」
> 三家摊平，然后给出**当前项目最小化的改造建议**。
>
> 依据：ragent / customer_work = **读码**（含 `javap` 反编译框架 jar）；Claude Code = **官方文档**。

---

## 0. 一句话结论

> **复杂度的根因不是「长期记忆难做」，是「两条写入路径」。**
> ragent 与我们一样两条路（所以一样有尾部漏记）；customer_work 的框架 hook **每轮都记**所以没有；
> Claude Code 只有一条（模型自己写文件）所以最简单。
> ⇒ 我们要做的事不是加机制，是**把触发时机对齐**（1 行配置），其余机制已够。

---

## 1. 触发机制对比

| | **ragent** | **customer_work** | **Claude Code** | **agent-mvp（现在）** |
|---|---|---|---|---|
| 路径 1 的触发 | 模型调 `flush_memory` 工具（**无参**）⇒ 服务端 Judge 判**这一条** | 框架 `StaticLongTermMemoryHook` 的 **postCall** ⇒ **每轮都记**（用户原文，不裁决） | **模型自己决定**（根本没有后台抽取器） | 模型调 `remember_memory` 工具（**带 content**） |
| 路径 2 的触发 | `runHandle.onRelease` ⇒ **轮次释放**（正常结束与被中断都触发）⇒ 后台批量裁决 | 模型调框架 `LongTermMemoryTools.recordToMemory(thinking, content)` | — | `recordAssistant` ⇒ **轮次结束** ⇒ 后台批量裁决 |
| 抽取门槛 | **3 条**（跨会话累计） | **无**（每轮都记） | **无** | **3 条** |
| 谁判「记什么」 | **两条路径同一个 Judge**（服务端） | hook 不判（存原文）；工具路径由模型给内容 | 模型自己（无裁决器） | 工具：模型给内容；后台：Judge |
| 触发延迟 | 工具即时 / 后台 10~40 秒 | hook 即时 | 即时（模型当场写文件） | 工具即时 / 后台 10~40 秒 |
| **尾部漏记** | **有**（同款门槛） | 无 | 无 | **有**（同款门槛） |

★ 证据：
- ragent `AgentMemoryLearner` 类注释：「后台学习：每轮结束后异步尝试一次」；`AgentChatServiceImpl:286` → `runHandle.onRelease(() -> scheduleMemoryExtraction(...))`
- ragent `MemoryFlushTool.getParameters()` 返回**空 properties** ⇒ 模型只有触发权，没有内容写入权
- customer_work `CustomerServiceAgentFactory:261` → `.longTermMemoryMode(LongTermMemoryMode.BOTH)`
- 框架 `StaticLongTermMemoryHook`（javap 2.0.5）只处理两个事件：`PreCallEvent`（取回注入）+ `PostCallEvent`（记录）⇒ **每轮各一次**
- Claude Code 官方文档：两种机制 —— `CLAUDE.md`（你写）+ **自动记忆**（Claude 自己写的笔记，`MEMORY.md`）

---

## 2. 持久化机制对比

| | **ragent** | **customer_work** | **Claude Code** | **agent-mvp** |
|---|---|---|---|---|
| 存哪 | 表 `t_agent_memory` | 表 `cw_long_term_memory` | **Markdown 文件**：`MEMORY.md` / `CLAUDE.md` / `.claude/rules/` | 表 `cs_long_term_memory` |
| **怎么去重** | `sameFact`：**正文 + 来源消息号 + 表达时间（毫秒）三者全同** | ★ **DB 唯一索引** `uk_ltm_scope_fact (tenant_id, scope_hash)`，`scope_hash = SHA-256(scope_id + fact)` ⇒ 同一句话**物理上插不进第二条** | **无**（模型自觉 + 用户可改） | 归一化正文（内容级） |
| 读侧 | 全量注入（人设之后） | bigram 相关召回（top-5） | 每会话加载 `MEMORY.md` 前 **200 行 / 25KB** | 全量注入（人设之后） |
| 进度/边界 | 游标表 + CAS；★ **flush 不推游标 ⇒ 后台会重读同一条** | scope_id + 同意 + 保留期 180 天 + ★ **`cw_fact_log` 追加流水（只增不删）** | 文件本身（`/memory` 可浏览/改/删） | 游标表 + CAS |
| 合规 | 无 | 同意（默认拒绝）/ 保留期 / 导出 / 撤回 | 无（本地文件） | 开关 / 清空全部 / 90 天保留期 |
| 用户可见 | ❌ | ✅ 查看 / 导出 / 删除 | ✅ 直接看文件 | ✅ 列出 / 删除 + H5 面板 |
| 存储成本 | 表 + 索引 | 表 + 索引 + 流水表 | **零**（文件） | 表 + 索引 |

---

## 3. 三条值得抄 / 一条该避免

| | 做法 | 出处 | 我们能不能抄 |
|---|---|---|---|
| ★ 抄 | **两条路径用同一个 Judge**（工具无参、服务端判）⇒ 天然不重复、不漏 | ragent | 能，但要改工具语义（成本见 §4） |
| ★ 抄 | **去重下沉到 DB 唯一索引**（内容哈希唯一）⇒ 结构性不重复 | customer_work | 能：给 `cs_long_term_memory` 加一列 `content_hash` 唯一索引（一条 DDL） |
| ★ 抄 | **存成用户能读能改的纯文件** ⇒ 零表零游标零治理 | Claude Code | 不能（我们要合规与治理），但**「用户可见可删」我们已经有了** |
| ✗ 避免 | **两条写入路径 + 一堆补丁**（skip / 来源对齐 / 判重键之争） | 我们自己 | —— |

---

## 4. 本项目的最小化改造建议

### 4.1 现状盘点（还剩什么没解决）

| 漏记/不重复/追溯 三条要求 | 现状 |
|---|---|
| 工具只写了一半 ⇒ 另一件被后台跳过 | ✅ **已修**（阶段九.5：后台不再整条跳过） |
| 模型输出被截断 ⇒ 整批作废 | ✅ **已修**（阶段九.6：4096 预算 + 截断兜底） |
| 来源追溯错位 | ✅ **已修**（阶段九.6：模型选 + 服务端校验） |
| **会话尾部（最后 1~2 条）永远攒不够门槛 ⇒ 永远不判** | ❌ **未修**（唯一剩下的结构性问题） |
| 判定保守（模型觉得不值得记 ⇒ 永久不记） | ⚠️ 接受（与 ragent 同款，写进文档） |

⇒ **只剩一条结构性缺口，且它不是「机制问题」，是「触发时机问题」。**

### 4.2 推荐改造：**一行配置**

```yaml
# application.yml
-    extract-min-turns: ${MVP_LONG_TERM_MEMORY_EXTRACT_MIN_TURNS:3}
+    extract-min-turns: ${MVP_LONG_TERM_MEMORY_EXTRACT_MIN_TURNS:1}
```

⇒ 效果（不需要新增任何机制、不需要删任何代码）：

| 要求 | 怎么达成 |
|---|---|
| **不漏记** | 每条发言都会被判 ⇒ 尾部不再攒不够门槛 |
| **不重复** | 同一件事 ⇒ 归一化正文判重挡住（措辞变了会漏挡，可接受） |
| **可追溯** | 模型选 `sourceMessageId` + 服务端校验 ∈ 本批 |

⇒ ⚠️ **代价与前提**：裁决调用量从「每 3 条一次」变成「每条一次」。
本地 qwen3:8b 一次裁决 10~30 秒 ⇒ **会积压** ⇒
**配套（一处装配改动，建议一起做）：裁决用云端 MiniMax、对话继续用本地**（裁决 1~3 秒 ⇒ 每条都判也扛得住）。

### 4.3 备选：保持成本曲线 ⇒「尾部兜底」（约 20 行）

轮次结束后**延迟 N 秒再判一次**（绕过门槛）⇒ 用户不再说话时，尾部也会被抽。
效果与 §4.2 相同，但多一次调度；适合「裁决必须留在本地模型」的场景。

### 4.4 不推荐：继续打补丁

今天已经叠了「工具路径 + 后台路径 + 跳过 + 重新裁决 + 内容判重 + 来源选择 + 截断兜底 + 门槛 + 保留期 + 同意开关」。
再往上加机制，收益递减、对外可讲性递减。**真要更准，应该是删机制（回到 ragent 的「工具无参」）而不是加机制。**

---

## 5. 证据索引

| 结论 | 位置 |
|---|---|
| ragent 触发点（run 释放） | `agent/.../service/impl/AgentChatServiceImpl.java:286`、`:347` |
| ragent 工具无参 | `agent/.../tool/MemoryFlushTool.java:70-76` |
| ragent flush 不推游标 | `agent/.../memory/AgentMemoryRepository.java:191-206` |
| ragent 去重三要素 | `agent/.../memory/AgentMemoryEdit.java:140-144` |
| ragent 门槛 3（跨会话） | `agent/.../memory/AgentMemoryDatabaseTest.java:170` |
| ragent 台账表已被删（改游标） | `resources/database/upgrades/v2.0.0/261019_agent_memory_cursor.sql:11` |
| customer_work 用框架 BOTH 模式 | `customer-work-starter/.../core/agent/CustomerServiceAgentFactory.java:259-261` |
| 框架 hook 每轮记录（PreCall 取回 / PostCall 记录） | `javap io.agentscope.core.memory.StaticLongTermMemoryHook`（2.0.5） |
| customer_work 去重唯一索引 | `mysql/01-agent-scope-customer-work/customer-work-schema.sql:682-684` |
| customer_work 事实流水表 | 同上 `:691`（`cw_fact_log`，只增不删） |
| Claude Code 的两种记忆机制 | Anthropic 官方文档《How Claude remembers your project》（`MEMORY.md` 前 200 行 / 25KB、`/memory` 可改） |
