# 站 12 —— agent 能力差距审计（agent-mvp vs customer_work）与下一步工程排期

> 采集日期：2026-12-08
> **方法**：两边源码逐项对照（文件:行号 + 关键代码），不是凭印象列清单。
> customer_work = 生产级参照物（同作者、同一套 AgentScope Java 栈、Spring Boot 3 + MyBatis-Plus + Sa-Token）。
> agent-mvp = 教学/作品向 demo（单模块、Spring Boot 4.1 + MyBatis-Plus + PG + pgvector）。
> **尺度差**：customer_work `customer-work-starter` **1289** 个 java 文件 + `app-server` 88 + `admin-server` 1472 + `channel` 61；
> agent-mvp 全仓 **74** 个 java 文件。差距不是「少几个功能」，而是**能力维度差了一整层**。

---

## 〇、结论摘要

| 结论 | 证据 |
|---|---|
| **治理链厚度差 5 倍** | customer_work 26 层中间件（`core/middleware/MiddlewareOrders.java:39-168`，分 8 个语义带）；agent-mvp **5 层**（审计 150 / 脱敏 125 / 入站 120 / 工具审计 100 / 压缩 110） |
| **业务能力模块差 16 个** | customer_work `capability/` 下有 approval、assist、badcase、csat、deadletter、dialog、eval、feedback、handoff、knowledgegap、prompt、quality、routing、semanticcache、slotfilling、typesafe；agent-mvp **一个都没有** |
| **长期记忆是最大空白** | customer_work `core/memory/` **30 个类**（主体键/同意闸门/保留策略/事实召回打分…）；agent-mvp **0**（关键词扫描 `LongTermMemory|MEMORY.md` 命中 0） |
| **工具治理只有骨架** | customer_work 有 `SubjectToolAuthorizationMiddleware`（MCP 工具执行前的主体授权闸门）、`JevToolScopeMiddleware`（按意图收窄工具面）、`ToolGuardMiddleware`、`HumanApprovalMiddleware`；agent-mvp 只有 `ToolAuditMiddleware`（审计）+ deny 规则 |
| **沙箱 / MCP / Skill / 多 Agent 编排：全缺** | 关键词扫描命中数全为 **0** |
| **agent-mvp 已经补上的底座**（阶段 A~C） | 用户级数据范围（显式过滤 + ThreadLocal + DAO 拦截器双保险）、会话落库与归属、上下文压缩中间件、JWT 鉴权、PG+pgvector 表 |

**一句话**：agent-mvp 现在是「**一条能用的客服对话链路 + 正确的数据隔离**」，
customer_work 是「**一个带治理、记忆、审批、评估、风控的客服平台**」。
差距集中在**治理与运营侧**，不在对话主链路。

---

## 一、13 个维度的能力差异表

| # | 维度 | customer_work | agent-mvp | 差距 |
|---|---|---|---|---|
| 1 | Agent 装配与治理 | 26 层中间件 + 8 语义带 + HarnessAgent 包装 | 5 层中间件 + ReActAgent | **大** |
| 2 | 短期记忆 / 会话状态 | state store + 版本 CAS + Harness 记忆水合 | 框架 state store（memory/redis）+ 冲突策略 | 中 |
| 3 | 长期记忆 | 30 个类：主体键/同意闸门/保留策略/事实召回 | ❌ 无 | **大** |
| 4 | 上下文管理 | 压缩 + 裁剪 + 工具结果驱逐 + 上下文预算 + 动态选项 | 压缩（阶段 B6 新做） | 中 |
| 5 | 工具体系 | 主体授权闸门 + 意图收窄 + 工具守卫 + 人工审批 + 退款风险 | deny 规则 + 审计 + 一个业务工具 | **大** |
| 6 | 沙箱与执行环境 | ✅（Harness sandbox + 文件系统 + artifact 交付） | ❌ 无 | 中（demo 不必需） |
| 7 | MCP / Skill / 插件 | MCP 客户端挂载 + Skill 仓库与策展 | ❌ 无 | 中 |
| 8 | 多 Agent 编排 | MultiAgentOrchestrator + 子 agent + 循环保护 | ❌ 无 | 小（demo 不必需） |
| 9 | 追踪与可观测 | trace / agent call log / rag trace / 指标 | TraceInterceptor + OperationLogAspect + 装配快照 | 中 |
| 10 | 评估与回放 | capability/eval + 模型回放捕获 | ❌ 无 | 中 |
| 11 | 人工介入 | approval / handoff / deadletter / 人工坐席 | ❌ 无 | 中 |
| 12 | 配额与限流 | safety/quota + subjectquota（按主体） | 只按用户的会话并发门（5） | 中 |
| 13 | 知识 / RAG 接入 | 检索工具 + 知识注入 + 引用中间件 | 表就绪，**代码零** | 中（走迁移） |

---

## 二、逐维度展开（只展开最关键的，证据取自源码）

### 2.1 治理链：5 层 vs 26 层

`customer-work-starter/.../core/middleware/MiddlewareOrders.java` 把 26 个 order 常量分成 8 个语义带：

```
准入       200  AGENT_LIFECYCLE
观测与计量 190-155  OBSERVABILITY / TENANT_CONTEXT / AGENT_CALL_TIMING / CHAT_TERMINAL_CAPTURE / LATENCY / MODEL_REPLAY_CAPTURE
审计       150  AUDIT
入站防护   140-135  PROMPT_INJECTION_GUARD / KNOWLEDGE_CITATION / INDIRECT_INJECTION_GUARD
出站过滤   130-125  SENSITIVE_WORD / MASKING
工具治理   120-110  SUBJECT_TOOL_AUTHORIZATION / HUMAN_APPROVAL / JEV_REFUND_RISK / TOOL_GUARD
内容质量   107-100  TASK_PLAN_CAPTURE / LOOP_GUARD / SELF_CORRECTION
上下文组装  90-50   JEV_ESCALATION / DIALOG_STAGE / JEV_TOOL_SCOPE / KNOWLEDGE_INJECTION / MODEL_COMPLETION / DYNAMIC_OPTIONS / CONTEXT_BUDGET
```

agent-mvp 的 5 层（`MvpMiddlewareOrders`）：审计 150 / 脱敏 125 / 入站拦截 120 / **压缩 110（阶段 B6 新加）** / 工具审计 100。

**差距的性质**：不是「少 21 个类」这么简单，而是**缺了整类语义带**：
- **入站防护只差一层**：customer_work 有 `PROMPT_INJECTION_GUARD`（提示注入）+ `INDIRECT_INJECTION_GUARD`（间接注入，经工具结果注入）+ `SENSITIVE_WORD`；agent-mvp 只有一个 `InputGuardMiddleware`（关键词拦截）。
- **工具治理整块缺**：授权闸门、人工审批、风险策略、工具守卫。
- **内容质量整块缺**：`LOOP_GUARD`（循环守卫）、`SELF_CORRECTION`（自我纠错）、`TASK_PLAN_CAPTURE`。
- **上下文组装整块缺**：预算控制、动态 options、知识注入。

### 2.2 工具的数据范围与授权（= 你最初那个问题的生产版答案）

customer_work 的做法是**两道闸 + 一次收窄**：

```java
// core/middleware/SubjectToolAuthorizationMiddleware.java:16
/** MCP 工具执行前的主体级授权闸门。 */
```
```java
// core/middleware/JevToolScopeMiddleware.java:1-18（节选）
/**
 * Jev 意图判定 → 本轮工具面收窄。
 * <h3>为什么现在可以做</h3>
 * <p>工具 schema 约占上下文预算的一半（见 {@code ToolSurfaceCostTest}），而且这笔钱每一轮都付。
 * ...
 * <h3>为什么改 ReasoningInput 而不是改激活组</h3>
 * <p>框架会用会话状态里的 activatedGroups <b>全量覆盖</b> Toolkit 的激活组。
 * 在这里改激活组，收窄结果会被持久化进会话、下一轮继续生效——
 * 那正是项目踩过的「业务工具组被整体清空」。
 * </p>
 */
```

⇒ 对 agent-mvp 的映射：
- **数据范围**（阶段 A/C 已做）：`where user_id` + ThreadLocal + DAO 拦截器 ⇒ 相当于 customer_work 的「主体级授权闸门」的**简化版**；
- **工具面收窄**：agent-mvp 现在 1 个工具，schema 成本可忽略 ⇒ **暂不需要**；
- 但 customer_work 有一条值得抄的教训：**收窄只能改 ReasoningInput，不能改激活组**（激活组会被持久化）。

### 2.3 长期记忆：customer_work 的四层设计（agent-mvp 完全空白）

```java
// core/memory/MemorySubjectKey.java:1-8
/**
 * 长期记忆主体键：租户、主体和 Agent 四个维度缺一不可。
 * <p>存储分区与外部 Provider userId 使用规范串的 SHA-256，不把真实用户标识传播给第三方，
 * 也避免任一字段里的分隔符造成键碰撞。原始字段只用于本地同意记录与授权判断。</p>
 */
```
```java
// core/memory/GovernedLongTermMemory.java:1
/** 在任意长期记忆 Provider 外统一执行主体同意闸门。 */
```
```java
// core/memory/MemoryConsentService.java:1
/** 长期记忆同意、查看和清除的唯一领域入口。 */
```
```java
// core/memory/MemoryRetentionService.java:1
/** 按服务端保留策略分批清理长期记忆、事实与已撤回同意记录。 */
```
```java
// core/memory/FactRelevanceScorer.java:1-14（节选）
/**
 * 长期记忆召回打分。
 * <h3>为什么不再按单字统计</h3>
 * <p>原实现统计"查询中的去重<b>字符</b>有多少出现在事实里"。中文下这个策略近乎失效：
 * 「的」「是」「我」「个」这类虚词几乎出现在每一条事实里，
 * <b>查询里虚词越多，越多无关事实拿到分数</b>。
 */
```

⇒ **「同意闸门 + 查看/清除权 + 保留期 + 召回打分修正」这四件事是长期记忆真正上生产的前提**，
不是「把记忆存进表」就完事。

### 2.4 沙箱 / MCP / Skill / 多 Agent：agent-mvp 全缺（但 demo 不必需）

- **沙箱**：customer_work 用 Harness 的 sandbox mode（文件系统隔离 + 命令执行策略 + artifact 交付）；agent-mvp 无 ⇒ demo 阶段**不建议做**。
- **MCP**：customer_work `tool/McpToolkitConfigurer` + `tool/mcp/`；agent-mvp 无。
- **Skill**：customer_work 有 Skill 仓库与 curator（策展/晋升）；agent-mvp 无。
- **多 Agent**：customer_work `core/agent/MultiAgentOrchestrator`（子 agent + 循环保护）；agent-mvp 无。

### 2.5 评估 / 人工 / 配额：agent-mvp 全缺

- **评估回放**：`capability/eval` + `MODEL_REPLAY_CAPTURE`（模型回放捕获）；
- **人工介入**：`capability/approval`、`capability/handoff`、`capability/deadletter`；
- **配额**：`safety/quota`、`safety/subjectquota`（按主体维度限流/配额）；
- **风控**：`capability/badcase`、`capability/csat`、`capability/quality`、`capability/feedback`。

---

## 三、RAG：走「迁移 ragent」而不是从 0 实现

用户已决定：RAG **不自己写**，迁移 ragent 的实现，只做模型配置与兼容调试。

**已核实的事实**（本次会话实测）：

| 项 | 事实 | 出处 |
|---|---|---|
| 表结构 | ragent 用 `t_knowledge_vector`（`vector(1536)` + GIN(metadata) + HNSW(cosine_ops)） | `ragent/resources/database/schema_pg.sql:622-638` |
| agent-mvp 现状 | 已经有同构的 `cs_knowledge_vector`（站 10 建） | `agent-mvp/postgres/init/01-schema.sql` |
| 切块 | ragent 有**结构感知派发**（`BlockAwareChunkerDispatcher` → Block/Heading/HtmlTable/Code chunker） | `ragent/agent/.../core/chunk/blockaware/` |
| 框架 API | `Knowledge{addDocuments, retrieve}` / `KnowledgeRetrievalTools`（AGENTIC）/ `GenericRAGHook`（GENERIC）/ `RAGMode{GENERIC,AGENTIC,NONE}` 在 **2.0.5 里都在**（javap 实测） | agentscope-core 2.0.5 |
| embedding | ragent 侧配的是**百炼 text-embedding-v4 / qwen3-embedding**（`bootstrap/application.yaml:339-354`），不是 MiniMax；⚠️ MiniMax 的 embedding API **不是 OpenAI 格式** | 同上 + ragent 的模型配置注释 |

**迁移要动的点（预估，待补充）**：
1. embedding 客户端与维度（**维度必须与 `vector(1536)` 一致，否则 pgvector 直接拒写**）；
2. 表名/列名对齐（`t_knowledge_vector` → `cs_knowledge_vector`）与元数据字段（`collection_name` / `owner_scope`）；
3. 切块器依赖（ragent 的 chunker 可能带自己的文档解析依赖）；
4. 召回服务里的 HNSW 参数与过滤条件（`hnsw.iterative_scan = relaxed_order`）；
5. agent 侧接入点（AGENTIC 挂 `KnowledgeRetrievalTools` 进 Toolkit，或 GENERIC 挂 `GenericRAGHook`）。

---

## 四、差距分级与建议顺序

> 分级标准：**A = 讲解能讲且成本可控；B = 生产必需但可后置；C = demo 不需要。**

| 级别 | 事项 | 抄哪里 | 成本 | 收益 |
|---|---|---|---|---|
| **A1** | 上下文预算 + 工具面成本可见 | customer_work `ContextBudgetMiddleware` + `ToolSurfaceCostTest` 的思路 | 低 | 直接解释「工具 schema 每轮都占预算」这条硬知识 |
| **A2** | 提示注入防护（直接 + 间接） | `PromptInjectionGuardMiddleware` / `IndirectInjectionGuardMiddleware` | 中 | 安全叙事完整，agent-mvp 已有 `InputGuardMiddleware` 可扩 |
| **A3** | 循环守卫 + 自我纠错 | `LoopGuardMiddleware` / `SelfCorrectionMiddleware` | 中 | 长对话不跑偏，对外讲解的高频话题 |
| **A4** | 长期记忆（最小可用版） | `core/memory` 的**主体键 + 事实表 + bigram 召回**（先不做同意闸门/保留期） | 中 | 补上最大空白；「用户偏好跨会话生效」可演示 |
| **A5** | 评估回放 | `capability/eval` 思路 + `MODEL_REPLAY_CAPTURE` | 中 | 能量化「改完中间件效果变好」 |
| **B1** | 工具主体授权闸门（通用化） | `SubjectToolAuthorizationMiddleware` | 中 | agent-mvp 已有 DAO 级隔离，可再上工具级 |
| **B2** | 人工审批 / 转人工 | `capability/approval` + `handoff` | 中 | 客服场景刚需 |
| **B3** | 配额与限流（按主体） | `safety/quota` + `subjectquota` | 低 | 多用户上线的门槛 |
| **B4** | 知识引用来源（答复带来源） | `KnowledgeCitationMiddleware` + `answer_evidence` | 低 | 与 RAG 迁移配套 |
| **C1** | 沙箱 / 文件系统 / artifact | Harness sandbox | 高 | demo 不需要 |
| **C2** | MCP 客户端 / Skill 仓库 / 策展 | `tool/McpToolkitConfigurer` + harness skill | 中 | 扩展性叙事，可后置 |
| **C3** | 多 Agent 编排 | `MultiAgentOrchestrator` | 高 | demo 不需要 |

---

## 五、待讨论的决策点

1. **长期记忆做到哪一档？** 最小版（事实表 + bigram 召回）还是含同意闸门与保留策略的完整版？
   —— 完整版是 customer_work 的形态，但 demo 场景「用户说了一句偏好，下个会话还记得」用最小版就够演。
2. **提示注入防护做到几层？** 只做直接注入，还是连间接注入（工具结果里的恶意指令）一起做？
   —— 间接注入是「工具结果不可信」这个点的最好载体。
3. **评估回放要不要现在做？** 做了之后每次改中间件都能给出「多少条用例变了」的量化结论（这正是本项目一贯的做法）。
4. **RAG 迁移的 embedding 模型定谁？**（D0 探针的结果决定表结构要不要动）
5. **C 类的（沙箱 / MCP / 多 Agent）这一轮明确不做** —— 确认一下，避免又滚雪球。
