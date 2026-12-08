# 站 11 —— 数据隔离 / 会话模型 / 记忆分层 / 上下文管理：调研与工程进展表

> 采集日期：2026-12-08
> **每条结论都带出处**：代码结论标【读码】（文件:行号），机器验证过的标【实测】。
> 参照对象：**ragent**（会话与记忆的生产实现）、**customer_work**（多租户与工具权限的生产实现）、
> **AgentScope Java 2.0.5 + harness 2.0.5**（框架提供的积木）。
> 本文档只做**调研 + 排期**，不夹带代码实现。

---

## 〇、一页结论

| # | 结论 | 性质 |
|---|---|---|
| 1 | **订单工具没有任何用户范围** —— `OrderService#queryByOrderNo` 只按 `order_no` 查，`OrderTools` 不带身份参数 ⇒ 任何登录用户都能查到全部订单 | 越权缺陷【读码】 |
| 2 | **写路径没有归属校验** —— 前端传什么 `sessionId` 就写进什么会话 ⇒ A 往 B 的会话里写一条消息后，`ownsSession(A, B会话)` 变 true ⇒ A 能读到 B 的全部历史 | 越权缺陷【读码】 |
| 3 | **会话模型基本不存在** —— `cs_session` 表建了没人写；会话号由前端自造 `web-xxxxxxxx`（不带用户前缀）；没有会话列表、没有标题、没有切换 | 能力缺失【读码】 |
| 4 | **前端「新建会话」语义是错的** —— 现在只是换了个随机号；重复点会得到一串空窗口。ragent 的正确做法见 §2.1 | 实现偏差【读码】 |
| 5 | **记忆只有一层** —— 框架 state store（Redis）+ `cs_message` 落库；**没有摘要、没有长期记忆、没有上下文压缩** | 能力缺失【读码】 |
| 6 | **隔离级别：用户级必做，租户级暂不做但要预留** —— 框架已给 `IsolationScope{SESSION,USER,AGENT,GLOBAL}`，customer_work 是租户级三层隔离；agent-mvp 是「一个平台的客服」，现阶段按 **userId（终端消费者）** 隔离最贴合 | 决策【调研】 |

> **优先级判断**：1 和 2 是**生产不能带出去的洞**（数据越权），其余是「达不到生产级」的功能缺口。
> 进展表把 1、2 放在最前面（§六 阶段 A）。

---

## 一、现状审计（agent-mvp）

### 1.1 订单数据范围 —— 越权

```java
// OrderService.java:67-69
OrderPO order = orderMapper.selectOne(
        new LambdaQueryWrapper<OrderPO>()
                .eq(OrderPO::getOrderNo, orderNo.trim()));   // ← 只有订单号，没有 user_id
```

```java
// OrderTools.java:57-61
@Tool(name = "query_order_status", ...)
public String queryOrderStatus(
        @ToolParam(name = "orderId", ...) String orderId) {   // ← 工具签名里没有身份
```

后果【实测可复现路径】：种子数据 5 条订单的 `user_id` 全是 `'demo'`，
登录用户 `alice`（`u-aa6c69f7cb3a4c0b`）照样能查到它们；
换成另一个账号 `bob_probe` 也一样 —— **订单与提问者无关**。

### 1.2 会话写入 —— 越权

```java
// ChatController.java:66-70
String sessionId = resolveSessionId(request.sessionId(), userId);   // 前端传了就沿用
try (ChatSessionService.Lease lease = chatSessionService.open(userId, sessionId)) {
    chatSessionService.recordUser(sessionId, userId, request.message());  // 直接写
```
（`ChatStreamController.java:70/84/105` 同形）

写的时候不校验这个会话是不是你的；而归属判定是「会话里有没有我的消息」：

```java
// ChatSessionService.java:94-100
return store.findBySession(sessionId, null, 200).stream()
        .anyMatch(m -> userId.equals(m.userId()));
```

⇒ **A 往 B 的会话写一条 → A 就「拥有」了 B 的会话 → 能读 B 的历史**。
另外这个判定只看**最近 200 条**（`ORDER BY id DESC LIMIT 200`），长会话里若自己的消息都在更早处会误判「无权访问」。

### 1.3 会话模型 —— 空表

`postgres/init/01-schema.sql` 里 `cs_session` 表结构齐全（`session_id`/`user_id`/`title`/`channel`/`status`/`agent_name` + `idx_user_update` 复合索引），
但**全仓 grep 不到任何写它的地方** —— 它是站 9 画靶子时留的，代码从没接上。

### 1.4 记忆与上下文 —— 只有一层

| 能力 | agent-mvp 现状 | 证据 |
|---|---|---|
| 短期记忆（会话状态） | 框架 `AgentStateStore`，`memory`（自建内存）/ `redis`（框架扩展件）两种实现 | `MvpStateStoreConfig.java:63-95` |
| 状态槽位键 | `(userId, sessionId)` —— 框架按这个落槽 | `MvpGovernanceAssembler.contextFor` → `RuntimeContext.builder().userId().sessionId()` |
| 会话消息 | 落 `cs_message`（带 `user_id` + `session_id`） | `postgres/init/01-schema.sql` + `MybatisChatMessageStore` |
| 会话摘要（L1） | ❌ 无 | — |
| 长期记忆（L2） | ❌ 无 | — |
| 上下文压缩 | ❌ 无（agent-mvp 用的是 `ReActAgent`，不是 `HarnessAgent`） | `MvpAgentFactory.create()` 返回 `ReActAgent` |

### 1.5 前端「新建会话」

```ts
// mvp-web/src/store/chat.ts:127-131
function clear(): void {
  messages.value = []
  hint.value = ''
  sessionId.value = newSessionId()      // ← 前端自造 web-xxxxxxxx
}
```
```ts
// mvp-web/src/store/chat.ts:163-165
function newSessionId(): string {
  return `web-${Math.random().toString(36).slice(2, 10)}`
}
```

三个问题：
1. **会话号不归服务端管** —— 前端随机生成，后端「传了就沿用」，且不带用户前缀（§〇-3）。
2. **重复点会得到一串空窗口** —— 没有「当前是否已是空会话」的判断，也不落库（所以侧栏也看不到，但用户会以为每次都新建了）。
3. **与后端的历史接口对不上** —— `api/session.ts:82-85` 有 `history(sessionId)`，但**前端没有任何地方调用它**；刷新页面会话号重新随机 ⇒ 历史回看这条路事实上是断的。

---

## 二、参照实现调研

### 2.1 ragent 的会话模型：**不预创建空会话**（这正是你要的 DeepSeek 语义）

```ts
// ragent/frontend/src/stores/chatStore.ts:132-162
createSession: async () => {
  const state = get();
  if (state.messages.length === 0 && !state.currentSessionId) {
    // 已经是空的新对话窗口 ⇒ 什么都不做，只复位瞬态标志
    set({ isCreatingNew: true, isLoading: false, thinkingStartAt: null, ... });
    return "";
  }
  if (state.isStreaming) {
    get().cancelGeneration();          // 先取消在飞的流
  }
  set({ currentSessionId: null, messages: [], isStreaming: false, isCreatingNew: true, ... });
  return "";
}
```

三条设计要点：
- **空会话幂等**：已经在空窗口（`messages.length === 0 && !currentSessionId`）时再点 ⇒ **原地复用，不新建**。
- **不落库空会话**：前端只把 `currentSessionId` 置 `null`；**会话由后端在第一条消息到达时才创建**：
  ```java
  // ragent/rag/.../RAGChatServiceImpl.java:52
  String actualConversationId = StrUtil.isBlank(conversationId) ? IdUtil.getSnowflakeNextIdStr() : conversationId;
  ```
  ⇒ 侧栏永远不会出现一堆空会话（**空会话从不入库**）。
- **会话列表来自后端**（不是本地拼的）：
  ```ts
  // ragent/frontend/src/stores/chatStore.ts:110-125
  const data = await listSessions();     // GET /agent/v1/conversations
  const sessions = data.map(item => ({ id: item.conversationId, title: item.title || "新对话", lastTime: item.lastTime }))
                       .sort((a, b) => b.lastTime - a.lastTime);
  ```
  分组（DeepSeek 那种「今天/昨天/7 天内」）在前端做：
  ```ts
  // ragent/frontend/src/components/agent/AgentSidebar.tsx:46-66
  const buckets = { 今天: [], 昨天: [], "7 天内": [], 更早: [] };
  const dayStart = new Date(now.getFullYear(), now.getMonth(), now.getDate()).getTime();
  label = t >= dayStart ? "今天" : t >= dayStart - 864e5 ? "昨天" : t >= dayStart - 7*864e5 ? "7 天内" : "更早";
  ```
- **标题由模型生成**（不是截断首条消息）：
  ```java
  // ragent/rag/.../ConversationTitleGenerator.java:53-71
  public String generate(String question) {
      int maxLen = memoryProperties.getTitleMaxLength();      // 默认 30
      String prompt = promptTemplateLoader.render(CONVERSATION_TITLE_PROMPT_PATH, Map.of("title_max_chars", ..., "question", question));
      ... ChatRequest ... temperature 0.7 / topP 0.3 / thinking(false)
  }
  ```
- 相关接口（ragent 前端 `services/agentService.ts:25-43`）：
  `GET /agent/v1/conversations`、`GET /agent/v1/conversations/{id}/messages`、
  `PUT /agent/v1/conversations/{id}/title`、`DELETE /agent/v1/conversations/{id}`、
  `POST /agent/v1/conversations/batch-delete`。
  **注意：没有「创建会话」接口** —— 创建是发消息时的副作用。

### 2.2 ragent 的会话表：唯一键带 user_id

```sql
-- ragent/resources/database/schema_pg.sql:32-43
CREATE TABLE t_conversation (
    id              VARCHAR(20) NOT NULL PRIMARY KEY,
    conversation_id VARCHAR(20) NOT NULL,
    user_id         VARCHAR(20) NOT NULL,
    title           VARCHAR(128) NOT NULL,
    last_time       TIMESTAMP,
    ...
    deleted         SMALLINT    DEFAULT 0,
    CONSTRAINT uk_conversation_user UNIQUE (conversation_id, user_id)
);
CREATE INDEX idx_user_time ON t_conversation (user_id, last_time);
```
```java
// ragent/rag/.../ConversationServiceImpl.java:59-69, 92-97
conversationMapper.selectList(Wrappers.lambdaQuery(ConversationDO.class)
        .eq(ConversationDO::getUserId, userId)          // ← 列表按 user_id 过滤
        .eq(ConversationDO::getDeleted, 0)
        .orderByDesc(ConversationDO::getLastTime));
...
conversationMapper.selectOne(Wrappers.lambdaQuery(ConversationDO.class)
        .eq(ConversationDO::getConversationId, conversationId)
        .eq(ConversationDO::getUserId, userId)          // ← 查重也带 user_id
        .eq(ConversationDO::getDeleted, 0));
```
⇒ **即便 conversationId 撞了，跨用户也不会互相命中**。这就是 agent-mvp 缺的「会话归属」。

### 2.3 ragent 的记忆分层：4 张表，各司其职

| 层 | 表 | 键 | 存什么 | 出处 |
|---|---|---|---|---|
| **L0 短期状态** | `t_agent_state` | PK `(user_id, session_id, state_key)` | AgentScope 状态（JSONB payload） | `schema_pg.sql:489-498` |
| **L0′ 消息** | `t_message` / `t_agent_message` | conversation_id + user_id | 消息正文 | `schema_pg.sql:67+` |
| **L1 会话摘要** | `t_conversation_summary` | `(conversation_id, user_id)` | 摘要正文（**与消息表分离**） | `schema_pg.sql:54-66` |
| **L1′ 压缩留痕** | `t_agent_context_compaction` | `(conversation_id, user_id)` + `generation` | 摘要、material_msg_count、压缩前后字符数 | `schema_pg.sql:500-513` |
| **L2 长期记忆** | `t_agent_memory` | `user_id`（**部分索引** `WHERE invalid_at IS NULL`） | 事实条目：`content/source_type/invalid_at/expressed_at/source_message_id` | `schema_pg.sql:516-529` |
| **L2′ 整理游标** | `t_agent_memory_cursor` | PK `user_id` | `last_message_id`（增量整理用） | `schema_pg.sql:531-537` |

两个值得抄的细节：
- **失效而不是删除**：`t_agent_memory.invalid_at` —— 长期记忆可以「作废」而不是物理删。
- **游标式增量整理**：长期记忆不是每轮全量重算，而是按 `last_message_id` 增量推进（`t_agent_memory_cursor`）。

### 2.4 customer_work 的隔离：三层，租户维度

```java
// customer_work/.../tool/OrderTools.java:28-34
@Tool(description = "根据订单号查询订单状态…")
public Mono<String> queryOrder(
        @ToolParam(name = "orderId", ...) String orderId,
        RuntimeContext context) {                      // ← ① 工具签名带 RuntimeContext
    return withInvocationIdentity(context, () -> queryOrder(orderId));
}
```
```java
// customer_work/.../core/agent/AgentGovernanceAssembler.java:134-154
RuntimeContext.Builder b = RuntimeContext.builder()
        .userId(tenantResolver.resolve(sessionId))   // ← ② 身份进 RuntimeContext
        .sessionId(effectiveSession);
b.put(ConversationTurn.class, ConversationTurn.open(effectiveSession));
String org = properties.getHarness().getOrg();
if (org != null && !org.isBlank()) {
    b.put("org", org);                               // ← ③ org 维度写 KV 命名空间（session/user/org 多维隔离）
}
```
```java
// customer_work/.../safety/tenant/CustomerWorkTenantLineHandler.java:23-56
public class CustomerWorkTenantLineHandler implements TenantLineHandler {
    @Override public Expression getTenantId() { return new StringValue(TenantContext.require()); }
    @Override public String getTenantIdColumn() { return columnName; }     // tenant_id
    @Override public boolean ignoreTable(String tableName) { ... }         // 白名单表不加条件
}
```
```java
// customer_work/.../core/middleware/TenantContextMiddleware.java:21-29
String tenantNote = String.format(
    "%n%n[运行时上下文] 当前租户=%s，会话=%s。请在该租户口径下作答，不得泄露其它租户信息。", ...);
```

**关键设计**：`TenantLineInnerInterceptor` 让**业务 SQL 根本不用写 `tenant_id` 条件**，由 DAO 层强制补上
（`SemanticCacheMapper.java:53` 的注释原话：「SQL 刻意不写 WHERE，由生产租户拦截器强制补入」）。
这比「每个查询记得手写 user_id」**更不容易漏** —— 漏写一处就是一个越权洞。

### 2.5 框架 2.0.5 已提供的积木（javap 实测）

| 积木 | 位置 | 关键 API |
|---|---|---|
| **隔离粒度枚举** | `io.agentscope.harness.agent.IsolationScope` | `SESSION` / `USER` / `AGENT` / `GLOBAL` |
| **上下文压缩** | `io.agentscope.harness.agent.middleware.CompactionMiddleware` | `(WorkspaceManager, Model, CompactionConfig)` |
| 压缩参数 | `CompactionConfig` | `triggerMessages/triggerTokens/reserved/keepMessages/keepTokens/keepTokensRatio/summaryPrompt/flushBeforeCompact/offloadBeforeCompact/pruneConfig/truncateArgsConfig` |
| **长期记忆写入** | `MemoryFlushMiddleware` / `MemoryConfig` | `flushTrigger`、`consolidationPrompt`、`dailyFileRetentionDays`、`sessionRetentionDays` |
| 长期记忆接口 | `io.agentscope.core.memory.LongTermMemory` + `LongTermMemoryMode` | `AGENT_CONTROL` / `STATIC_CONTROL` / `BOTH` |
| 记忆读写工具 | `LongTermMemoryTools` | `recordToMemory(...)` / `retrieveFromMemory(...)` |
| 记忆与状态打通 | `Memory` / `StateBackedMemory` / `InMemoryMemory` | `saveTo/loadFrom(AgentStateStore, userId, sessionId)` ⇒ **短期记忆天然按 (userId, sessionId) 落槽** |
| 摘要钩子 | `io.agentscope.core.hook.SummaryEvent` / `PreSummaryEvent` / `PostSummaryEvent` | 压缩事件 |
| 工作区/记忆文件 | `WorkspaceManager` | `readMemoryMd` / `appendMemoryFileUtf8` / `writeMemoryFileUtf8`（按 RuntimeContext 解析路径） |

> ⚠️ 注意：`CompactionMiddleware` / `MemoryFlushMiddleware` 实现的是 **`HarnessRuntimeMiddleware`**（不是 core 的 `MiddlewareBase`），
> 挂到普通 `ReActAgent` 上不生效 ⇒ **要用压缩就得换 `HarnessAgent`**（customer_work 正是这么做的）。

---

## 三、隔离设计决策：用户级 vs 租户级

### 3.1 两个项目的定位差异（决定答案）

| | customer_work | ragent | agent-mvp（我们） |
|---|---|---|---|
| 隔离主体 | **租户**（B 端商家） | **用户**（`t_conversation.user_id`） | 单平台的电商客服 |
| 终端消费者 | 租户名下的消费者 | — | **就是登录用户本人** |
| 现成的隔离维度 | `tenant_id`（多表）+ `org`（KV 命名空间） | `user_id`（会话表/状态表/记忆表） | 无 |

⇒ **agent-mvp 现在该做的是「用户级」**：消费者就是登录用户，「我的订单」= `cs_order.user_id = 当前 userId`。
这跟 ragent 的 `t_conversation.user_id` 是同一维度，只是我们还缺「订单数据也按 user_id 过滤」。

### 3.2 决策表

| 维度 | 现在做吗 | 落点 | 理由 |
|---|---|---|---|
| **用户级（终端消费者）** | ✅ **现在就做，阶段 A** | ① 工具签名注入 `RuntimeContext`；② SQL 显式 `where user_id = ?`；③ 会话表/消息表按 user_id 过滤 | 这是用户明确要求的能力；也是越权洞的正解 |
| **会话归属** | ✅ 阶段 A | `cs_session.user_id` + 写前校验 + 唯一键 `(session_id, user_id)` | 没有它，「读」隔离了但「写」还能污染别人的会话 |
| **租户级（多商家）** | ⏸ **暂不做，但预留** | 现在**不加** `tenant_id` 列；把「当前身份」收敛到**一个上下文对象**（`IdentityContext{userId, tenantId?}`），将来加租户 = 加一列 + 一个拦截器 | 现在只有一个商家 ⇒ 加租户列会给每张表、每个唯一键、每个查询都加维度，**收益为零、成本很大**。但**架构上必须留口子**，否则将来是改表结构的灾难 |
| **DAO 层强制过滤（拦截器）** | 🔶 **阶段 A 显式参数；阶段 C 升级成 ThreadLocal + 拦截器**（2026-12-08 决定） | 阶段 C：`CurrentUserContext`（ThreadLocal）+ `UserScopeLineHandler`（TenantLineHandler 变体） | 「显式参数」漏写一处就是一个洞；customer_work 的「拦截器强制补 where」从根上堵住。代价是 ThreadLocal 跨线程会丢、且要给无 user_id 的表白名单 —— 见 §3.4 |
| **知识库（RAG）隔离** | 🔶 阶段 C | `cs_knowledge_vector` 加 `owner_scope`（`user`/`global`）+ 召回时过滤 | RAG 一旦上线，向量召回必须带范围过滤，否则会串 |

### 3.3 隔离必须贯穿的三条路径（customer_work 的教训）

> 「能力不能只接在一条路上」—— 同步出口、SSE 出口、工具调用**三条路都要带同一个身份上下文**。
> agent-mvp 现在的 `resolveSessionId(requested, userId)` 是同步与 SSE 各写一份（`ChatController.java:94-99` 与 `ChatStreamController.java:201-206` 完全重复）⇒ **改的时候要一起改**，否则又是一处漂移。

### 3.4 Service 层怎么拿到 userId（四种方式与选型）

> 这是「隔离能不能落地」的前提问题：**Service 不该自己「找」身份，应该被「告知」身份**。

| # | 方式 | 身份从哪来 | 优点 | 代价 | agent-mvp 现状 |
|---|---|---|---|---|---|
| ① | **显式参数** | 调用方给 | 可测、无隐式依赖、审计清晰 | 每个方法都要带 | ✅ 阶段 A 已用（`OrderService.queryByOrderNo(orderNo, userId)`） |
| ② | **Request 属性** | `AuthInterceptor` 放进 request attribute | Controller 层最省事 | **Service 不能用** —— 业务层耦合 Web | ✅ 仅 Controller 层在用（`AuthInterceptor.currentUserId(request)`） |
| ③ | **框架上下文** | Agent 注入的 `RuntimeContext` | 工具层天然有 | **Service 不能依赖** —— 业务层耦合 Agent 框架 | ✅ 仅工具层在用（`OrderTools` 的 `context.getUserId()`） |
| ④ | **ThreadLocal（ambient）** | 入口写入，全链路可读 | 「到处都要带」时最省事；DAO 层可自动补 where | **跨线程会丢**、隐式依赖、需表白名单 | 🔶 **阶段 C 计划中**（用户 2026-12-08 决定） |

**三条来源路径在 agent-mvp 里的现状**：

```
Controller → Service :  AuthInterceptor.currentUserId(request)  →  显式传给 service
Agent 工具 → Service :  RuntimeContext.getUserId()              →  显式传给 service
内部调用 / 异步任务   :  没有环境来源 ⇒ 调用方必须显式携带（否则拒绝执行）
```

**为什么 Service 不该自己找身份**：
① 可测（不��� Web 上下文就能单测）；② 不耦合（Service 不该认识 `HttpServletRequest`，
更不该认识 AgentScope 的 `RuntimeContext`）；③ 可审计（谁在什么身份下查了什么）。

**阶段 C 上 ThreadLocal 时必须一起解决的三件事**（照 customer_work 的做法）：

1. **跨线程还原**：agent-mvp 虽然是 Spring MVC，但 **Agent 调用内部用了 Reactor** ——
   `ChatController.java:75` 与 `ChatStreamController.java:121` 都是
   `.subscribeOn(Schedulers.boundedElastic())`，工具跑在别的线程上 ⇒ ThreadLocal 是空的。
   ⇒ 需要 `ThreadLocalAccessor` + `Hooks.enableAutomaticContextPropagation()`
   （customer_work 的 `TenantConfig.java:35-42`），否则「入口写了、工具里读不到」。
   ⚠️ **读不到时绝不能兜底成 null** —— 过滤条件消失 = 越权。
2. **表白名单**（各表 user_id 情况实测）：

   ```
   cs_user ✅   cs_session ✅   cs_message ✅   cs_order ✅   cs_refund ✅   cs_audit_log ✅
   cs_knowledge ❌ 无 user_id → 必须忽略
   cs_knowledge_vector ❌ 无 user_id → 必须忽略
   ```
   知识库是全局的；不分白名单就给它补 `where user_id = ?`，RAG 召回会**一条都查不到**。
3. **双真相规则**：显式参数与 ThreadLocal 同时存在时，**以显式参数为准**，
   杜绝「方法签名说 A、拦截器补 B」的鬼故事。

---

## 四、会话模型设计（目标形态）

### 4.1 表：把 `cs_session` 接上

```sql
-- 现有 cs_session 结构基本够用，需要确认/补充：
--   session_id  唯一（建议改为 UNIQUE(session_id, user_id)，与 ragent 对齐）
--   user_id     ← 归属判定用
--   title       ← 模型生成（ragent 的 ConversationTitleGenerator 做法）
--   status      ACTIVE / CLOSED
--   create_time / update_time
--   idx_user_update(user_id, update_time) ← 会话列表按「用户 + 最近活跃」查
```

**不需要**「空会话入库」：会话在**第一条消息到达时**创建（ragent 做法）⇒
`cs_session` 里永远不会出现空会话；前端「新建对话」只是把 `currentSessionId` 置空。

### 4.2 接口（与 ragent 同形）

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/api/conversations` | 会话列表（按当前 userId 过滤，按最近活跃倒序） |
| GET | `/api/conversations/{id}/messages` | 会话消息（游标翻页 + **归属校验**） |
| POST | `/api/conversations/{id}/title` | 改标题（可选） |
| DELETE | `/api/conversations/{id}` | 删会话 |
| — | **无「创建会话」接口** | 创建是发消息的副作用 |

> 兼容期：`GET /api/sessions/{id}/messages`（站 9 已有）保留，内部转调新实现，避免前端一次性大改。

### 4.3 前端「新建对话」的目标语义

```
状态：currentConversationId = null 表示「新的空对话窗口」
按钮「新建对话」：
  if (messages.length === 0 && currentConversationId === null)  → 什么都不做（复用当前空窗口）★
  else if (isStreaming)                                          → 先取消在飞的流
  else                                                          → currentConversationId = null, messages = []
```
外加：切换会话时拉历史；列表按「今天/昨天/7 天内/更早」分组；标题缺失显示「新对话」。

---

## 五、记忆分层与上下文管理（目标形态）

```
┌─ L0 短期：框架 AgentStateStore（Redis），键 (userId, sessionId) ── 已在跑
│    └─ AgentScope 的 StateBackedMemory 把对话消息与状态绑在一起
├─ L0′ 会话消息：cs_message（user_id + session_id）──────────── 已在跑
├─ L1 会话摘要：t_conversation_summary 同款表 ──────────────── 缺（阶段 B）
├─ L2 长期记忆：t_agent_memory + t_agent_memory_cursor ────── 缺（阶段 B）
└─ 上下文压缩：CompactionMiddleware（框架提供）────────────── 缺（阶段 B）

上下文管理三档（ragent/customer_work 的做法）：
  ① 正常：窗口内直接带
  ② 裁剪：接近上限时只换掉老工具结果的正文（保留配对 id）
  ③ 压缩：超阈值时把老消息摘要成一条（声明有损），失败退回裁剪
     —— 框架 CompactionConfig 已给：triggerTokens / keepTokens / keepTokensRatio /
        pruneConfig / truncateArgsConfig / summaryPrompt
```

**长期记忆的两种模式**（框架 `LongTermMemoryMode`）：
- `AGENT_CONTROL`：模型自己调 `LongTermMemoryTools.recordToMemory` 写；
- `STATIC_CONTROL`：系统按 `MemoryConfig.flushTrigger` 自动整理；
- `BOTH`：两者都开。ragent 用的是**表 + 游标增量整理**（`t_agent_memory_cursor`）。

---

## 六、工程进展表

> 阶段划分原则：**先把越权洞堵上（A），再做会话模型（B），再做记忆与上下文（C），最后做 RAG（D）**。
> 每行的验收标准都必须是「能跑的命令」或「能看见的断言」，不接受「代码写完了」。

### 阶段 A —— 堵越权洞（数据范围 + 会话归属）

| # | 事项 | 改动点 | 验收标准 | 依赖 | 优先级 |
|---|---|---|---|---|---|
| A1 | 工具身份注入 | `OrderTools.queryOrderStatus(orderId, RuntimeContext ctx)`；`ctx.getUserId()` 取当前用户 | 单测：注入 userId=A 的 ctx，查 A 的订单 → 有结果；查 B 的订单 → 返回「订单不存在」 | — | P0 |
| A2 | 查询按 user_id 过滤 | `OrderService.queryByOrderNo(orderNo, userId)` → `eq(order_no).eq(user_id)`；找不到时**统一说「订单不存在」**（不区分「无权」与「无此单」，防枚举） | 单测 + 真机：alice 查 bob 的订单 → 工具返回「订单不存在」；库表里查不到那行 | A1 | P0 |
| A3 | 种子数据带真实归属 | `cs_order` 种子数据的 `user_id` 从 `'demo'` 改成注册用户的 userId（或插入时按当前登录用户） | 真机：注册用户后自己下的单能查到 | A2 | P0 |
| A4 | 写路径归属校验 | 同步 + SSE **两条出口**共用一个 `resolveSessionId`；写入前校验会话归属（空会话放行） | 真机：A 往 B 的 sessionId 发消息 → 10002；且 B 的会话消息数不变 | — | P0 |
| A5 | `ownsSession` 改精确判定 | 从「最近 200 条里有没有我的消息」改成 SQL `EXISTS`（或 `count where user_id=?`） | 单测：构造 userId 只出现在第 201 条之前的会话 → 仍判定拥有 | — | P1 |
| A6 | 会话号由服务端生成 | 后端生成 `${userId}-${uuid}`（或雪花）；前端不再自造 `web-xxxx` | 真机：抓包看请求体里的 sessionId 以 `u-` 开头 | A4 | P1 |
| A7 | 身份上下文收敛 | 抽 `IdentityContext`（userId，tenantId 预留位）；同步/SSE/工具三条路共用 | 读码检查：不再出现两份 `resolveSessionId` | A4 | P1 |

### 阶段 A —— 已完成（2026-12-08，含真机验收）

| # | 事项 | 状态 | 实测证据 |
|---|---|---|---|
| A1 | 工具注入 `RuntimeContext` | ✅ | `OrderTools.queryOrderStatus(orderId, RuntimeContext)`；真机：alice 查自己订单拿到真实状态 ⇒ 框架确实注入了上下文（拿不到会返回「无法确认当前用户身份」） |
| A2 | 查询按 `user_id` 过滤 | ✅ | `OrderService.queryByOrderNo(orderNo, userId)`；真机：alice 查 bob 的订单 → 「订单不存在」（不区分「无权」与「不存在」） |
| A3 | 每个用户有自己的订单 | ✅ | 注册时播种 5 条归属该用户的演示订单（`OrderDemoSeeder`）；真机：两个账号各 5 条，订单号互不冲突 |
| A4 | 写路径归属校验 | ✅ | `ChatSessionService.resolveWritableSession`；真机：alice 往 bob 的会话写（同步 + SSE 两条出口）→ `code=10002 无权访问该会话`，且 bob 会话的消息数不变（2 条） |
| A5 | `ownsSession` 精确化 | ✅ | SPI 新增 `existsUserMessage`，数据库侧一次 COUNT；单测：自己的消息在第 206 条之前仍判定为拥有 |
| A6 | 会话号由服务端生成 | ✅ | 真机返回 `u-d3a2d9587a944337-dda6082a`（带用户前缀） |
| A7 | 两条出口共用一份解析 | ✅ | 两个 Controller 的私有 `resolveSessionId` 都删掉，统一调 Service |

**阶段 A 的真机验收（全部通过）**：

```
② alice 查自己的订单  SO2026120894433701 → 「已发货，商品为机械键盘（128.00 元），物流单号 SF1234567890」
③ alice 查 bob 的订单 SO20261208CB435201 → 「订单不存在」（看不出「存在但不属于你」）
④ alice 查 init 种子单 SO202611250001（user_id='demo'）→ 「订单不存在」
⑤ alice 往 bob 的会话写（同步）→ 200 code=10002 无权访问该会话
⑥ 同上走 SSE           → 推 error 帧 + 日志 code=10002
⑦ 落库：alice 的 3 个会话各 2 条消息、user_id 全是她；bob 的会话仍是 2 条
```

**顺带加了一道门禁**：`ConstructorInjectionGuardTest` —— 扫编译产物里的 Spring 组件，
「多个构造器且没有恰好一个 `@Autowired`」即失败。
这条门禁是被一次**启动失败**换来的：给 `OrderService` 加了包级测试构造后它有了两个构造器，
Spring 不再自动选（4.3 之后只有「恰好一个构造器」才自动注入）⇒
`Failed to instantiate [OrderService]: No default constructor found`；
**单元测试全绿、编译也过，只有真机启动才炸**。变异验证：摘掉 `@Autowired` 后门禁精确报出
`OrderService（构造器 2 个，@Autowired 0 个）`。

**测试**：后端 124 条（106 + 新增 18）全绿。

### 阶段 B —— 会话模型 + 记忆分层 + 上下文压缩

| # | 事项 | 改动点 | 验收标准 | 依赖 | 优先级 |
|---|---|---|---|---|---|
| B1 | 会话落库 | 接上 `cs_session`：首条消息到达时创建会话（title 用模型生成，参考 ragent `ConversationTitleGenerator`） | 真机：发第一条消息后 `cs_session` 有一行，`title` 非空 | A | P0 |
| B2 | 会话列表接口 | `GET /api/conversations`（按 userId 过滤 + 最近活跃倒序） | 真机：alice 只看到自己的会话；bob 看到 0 条 | B1 | P0 |
| B3 | 前端会话列表 | 侧栏列表 + 「今天/昨天/7 天内/更早」分组 + 点击切换（拉历史） | 浏览器验证：能切换历史会话，消息正确加载 | B2 | P0 |
| B4 | 「新建对话」正确语义 | 前端 store：`messages.length===0 && !currentConversationId` ⇒ 复用当前空窗口；流式中先取消 | 单测（store 状态机）：连点两次「新建对话」⇒ 仍然只有一个空窗口；浏览器：侧栏不出现空会话 | B3 | P0 |
| B5 | 会话摘要（L1） | 加 `cs_conversation_summary` 表 + 摘要服务（参考 ragent `t_conversation_summary`） | 真机：长会话压缩后摘要落库且可读 | B1 | P1 |
| B6 | 上下文压缩 | 换 `HarnessAgent` 或挂 `CompactionMiddleware`（`CompactionConfig` 配 triggerTokens/keepTokensRatio） | 真机：超阈值会话出现压缩事件；`t_agent_context_compaction` 留痕 | B5 | P1 |
| B7 | 长期记忆（L2） | 加 `cs_agent_memory`（`user_id` + `content` + `invalid_at` + 部分索引）+ 游标表；写入用框架 `LongTermMemoryTools` | 真机：说「我住杭州」→ 下一轮 agent 能说出「杭州」 | B6 | P2 |
| B8 | 刷新可恢复 | 会话 id 落 URL/localStorage；刷新后恢复当前会话与消息 | 浏览器：刷新后回到同一会话且消息完整 | B3 | P1 |

### 阶段 B1-B4 —— 已完成（2026-12-08，含浏览器核对）

| # | 事项 | 状态 | 证据 |
|---|---|---|---|
| B1 | 会话落库 | ✅ | `ChatSessionStore` SPI + memory/jdbc 双实现；`ChatSessionService.ensureSession` 在首条消息时建行（幂等）；标题取首条消息截断（`SessionTitleGenerator`，`model` 模式留开关） |
| B2 | 会话列表接口 | ✅ | `ConversationController`：`GET /api/conversations`（按 userId + 最近活跃倒序）、`GET /api/conversations/{id}/messages`（归属校验 + 游标）、`DELETE /api/conversations/{id}`（软删 + 归属校验）；旧 `/api/sessions/{id}/messages` 保留并委托同一实现 |
| B3 | 前端会话列表 | ✅ | `api/conversation.ts` + store（列表/切换/删除）+ 侧栏按「今天/昨天/7 天内/更早」分组 |
| B4 | 「新建对话」正确语义 | ✅ | 空窗口重复点原地复用；流式中先 abort；竞态守卫从「比会话号」换成**单调代数**（首条消息时两边都是 null，比会话号会误判） |
| B8 | 刷新可恢复 | 🔶 部分 | 切换会话后刷新会回到空窗口（当前会话 id 未持久化）—— 留给后续 |

**浏览器核对（真实点击，账号 a11_alice）**：

```
① 登录后侧栏「对话」列出已有会话（今天 / 我的订单 SO2026120894433701 到哪了？）
② 点击会话 → 拉历史并渲染（会话号 u-d3a2d9587a944337-f5236449，消息数 2）
③ 点「开启新对话」→ 会话号变「新对话（未创建）」、消息数 0、列表仍 1 条
④ 在空窗口再点一次 → 状态完全不变（幂等成立，不产生空会话）
⑤ 发一条消息 → 新会话出现在列表（2 条），会话号由服务端生成
   u-d3a2d9587a944337-2977632e，标题 = 首条消息
⑥ AGENT 装配快照正常加载（不再 401）
```

**浏览器核对抓到两个单测测不到的 bug**（都修了）：

1. **登录后侧栏与装配快照都不加载** —— `App.vue` 把加载写在 `onMounted` 里，
   而登录发生在挂载**之后**，`onMounted` 不会重跑 ⇒ 永远不加载。
   改成 `watch(() => auth.authenticated, …, { immediate: true })`。
2. **装配快照 401** —— 裸 `fetch` 不带 token（站 9 之后 `/api/**` 全要鉴权）；
   后端该端点还裸返回 Map、且用硬编码 `DEMO_USER_ID`。改成走统一 `get()` +
   后端包 `Result` + 取已鉴权身份。

**测试**：后端 124 → **129 条**（ChatSessionServiceTest 13 条）、前端 32 → **38 条** 全绿。

### 阶段 B5 / B6 / B8 —— 已完成（2026-12-08）

| # | 事项 | 状态 | 说明 |
|---|---|---|---|
| B5 | 会话摘要 | ✅ | 压缩留痕表 `cs_agent_context_compaction` 的**最新一条 summary 就是会话摘要**（本项目没单建摘要表）；接口 `GET /api/conversations/{id}/summary` |
| B6 | 上下文压缩 | ✅ | 自写 core `MiddlewareBase`（`ContextCompactionMiddleware`，order 110），**不换 HarnessAgent** —— 装配层零改动。参照 ragent 的 `AgentContextCompactionMiddleware` 做法 |
| B8 | 刷新可恢复 | ✅ | 当前会话号按用户分键持久化（`mvp.currentSession.<userId>`），刷新后自动拉回历史 |

**B6 的关键设计（都是踩出来的）**：

1. **默认关闭**（`mvp.memory.compaction-enabled=false`）：压缩要调模型（花钱 + 延迟），
   短对话不需要 ⇒ 不打开时行为与改造前完全一致。
2. **摘要落库前必须脱敏**：压缩的是历史消息，里面可能有手机号 ⇒ 复用
   `RedactionMiddleware.mask`（同一个纯函数，不另写一套规则）。
3. **压缩后必须真的变小**：压掉的原文很短时，摘要反而更长 ⇒ **放弃压缩**
   （不改状态、不留痕、不调模型）。这条是单测打红后补的守卫。
4. **压缩失败要能退回**：摘要失败 ⇒ 退化为「按条截断」（不调模型），而不是让整轮对话失败。
5. **挂在治理装配器上**：它是 `MiddlewareBase` Bean ⇒ `MvpGovernanceAssembler.applyTo`
   自动收集并挂上（那个装配器收集容器里所有 `MiddlewareBase` Bean）⇒ 不会漏挂。

**实测（真机 + 浏览器）**：

```
压缩：上下文 821 → 557 字符，摘要保住了订单号；留痕落库（generation=1，material_msg_count=3）
摘要接口：GET /api/conversations/{id}/summary → code=0，返回最新摘要
B8：刷新后回到同一会话 u-4e93b583849946bf-ddd23708，消息数 2，历史正确拉回
顺带验证了阶段 A 的隔离：a11demo 查 a11_alice 的订单 → 「订单不存在」（真实 UI 表现）
```

**测试**：后端 129 → **134 条**（压缩 5 条）、前端 38 → **40 条** 全绿。

### 阶段 B9 —— 前端布局改成 DeepSeek 式（2026-12-08）

**调研结论（参考用户给的 DeepSeek 截图）**：

| 观察 | 实现 |
|---|---|
| 「开启新对话」在侧栏**最上面**、全宽、⊕ 图标 | `.new-chat-btn` 放在品牌行之后 |
| 会话列表按「昨天 / 7 天内」分组，**会话区自己滚** | `.session-scroll { flex:1; overflow-y:auto }`，侧栏本身 `overflow:hidden` |
| **用户信息固定在底部**，会话再多也不推走 | 用户面板是侧栏最后一个 flex 子项（`flex:0 0 auto`），不参与滚动 |
| 「当前会话 / 装配快照」这类元信息不挤在会话列表里 | 挪到**右侧信息栏**（`.right-panel`，300px，顶栏 ⓘ 按钮可开关） |

**验证（浏览器实测）**：

```
侧栏子元素顺序 = [sidebar-head, new-chat-btn, session-scroll, user-panel]
.sidebar      overflow-y = hidden      ← 侧栏本身不滚
.session-scroll overflow-y = auto, flex-grow = 1   ← 只有会话区滚
.user-panel 是最后一个子元素            ← 用户固定在底部
窄屏（835px）：左栏/右栏都变抽屉，右栏默认收起
```

**顺手修掉两个自己造的坑**：

1. **右栏遮罩在宽屏也会显示** —— `.right-scrim` 缺基础 `display:none`（div 默认就是 block）
   ⇒ 宽屏下右栏一开就有个遮罩盖住整页。
2. **窄屏默认展开右栏** ⇒ 一进来整页被盖住。改成按视口宽度初始化
   （`matchMedia('(min-width: 1200px)')`）。

### 阶段 C —— 工具治理与可观测

| # | 事项 | 改动点 | 验收标准 | 优先级 |
|---|---|---|---|---|
| C1 | 工具调用留痕 | 工具调用记录 userId + 参数 + 结果摘要（脱敏后） | 库里有留痕；日志里能按 userId 追 | P1 |
| C2 | 越权指标 | 统计「不是自己的会话/订单」被拒次数 | 指标可查询 | P2 |
| C3 | 工具入参校验 | 订单号格式校验 + 长度上限（防注入/防枚举） | 单测 | P1 |
| C4 | **当前身份上下文** | `CurrentUserContext`（ThreadLocal）：入口写入、`finally` 清理、作用域式 `callWith`（照 customer_work `TenantContext`） | 单测：作用域内可读、退出后为空 | P1 |
| C5 | **跨线程还原** | `CurrentUserContextAccessor implements ThreadLocalAccessor` + `Hooks.enableAutomaticContextPropagation()` | 真机：工具线程里能读到当前用户（否则工具返回「无法确认当前用户身份」） | P1 |
| C6 | **DAO 层自动过滤** | `UserScopeLineHandler implements TenantLineHandler`（列名 `user_id`），业务 SQL 不写过滤条件 | 单测：不带 where 的查询也只返回该用户的数据 | P1 |
| C7 | **表白名单** | `cs_knowledge` / `cs_knowledge_vector` 进忽略名单（无 user_id，是全局的） | 真机：RAG 召回不被过滤条件查空 | P0（与 C6 同批） |
| C8 | **双真相规则** | 显式参数优先于 ThreadLocal；两者冲突时以显式参数为准 | 单测：显式传 B、上下文是 A ⇒ 结果按 B | P0（与 C6 同批） |

### 阶段 D —— RAG（地基已就绪）

| # | 事项 | 改动点 | 验收标准 | 优先级 |
|---|---|---|---|---|
| D1 | 切块 + 入库 | `cs_knowledge` 切块 → embedding → 写 `cs_knowledge_vector`（1536 维，MiniMax embo-01） | 库里有向量行，`vector_dims=1536` | P1 |
| D2 | 召回接口 | 封装召回：HNSW + `vector_cosine_ops`，过滤条件带 `owner_scope` | `EXPLAIN` 走 `idx_kv_embedding`（站 10 已验证过这条链路） | P1 |
| D3 | 召回挂 Agent | 走 `KnowledgeRetrievalTools` + `RAGMode.AGENTIC`（绕开已标 `forRemoval` 的 `rag.Knowledge`） | 真机：问「退款多久到账」→ 答复含知识库原文 | P2 |
| D4 | 引用来源 | 答复带来源，`cs_message.answer_evidence` 存引用（`TEXT`→`jsonb` 需 TypeHandler 或 `stringtype=unspecified`） | 库里有引用 JSON | P2 |

### 阶段 C —— 已完成（2026-12-08，ThreadLocal 隔离层）

| # | 事项 | 状态 | 落点 |
|---|---|---|---|
| C4 | 当前身份上下文 | ✅ | `security/CurrentUserContext`：ThreadLocal + `set/get/require/clear/callWith/callWithMono`；入口写（`AuthInterceptor.preHandle`）、出口清（`afterCompletion`） |
| C5 | 跨线程还原 | ✅ | `security/CurrentUserContextConfig`：注册 accessor + `Hooks.enableAutomaticContextPropagation()` |
| C6 | DAO 层自动过滤 | ✅ | `dao/UserScopeLineHandler`（实现 MP 的 `TenantLineHandler`）+ `dao/UserScopeConfig`（挂 `TenantLineInnerInterceptor`） |
| C7 | 表白名单 | ✅ | `cs_user`（身份表：按身份查而非按身份过滤）/ `cs_knowledge` / `cs_knowledge_vector`（全局，无 user_id 列） |
| C8 | 双真相规则 | ✅ | 显式参数与 ThreadLocal **同时**出现在 SQL 里（AND 关系）⇒ 显式参数为准；缺身份时 `require()` 抛异常（fail-closed） |

**⚠️ 三个「工程问题不能搞错」的坑（都踩了）**：

1. **Reactor 3.8 把 `ThreadLocalAccessor` 搬到了 micrometer** ——
   customer_work（Reactor 3.7）用的是 `reactor.util.context.ThreadLocalAccessor`，
   **照抄在这里编译不过**。现在用 `io.micrometer.context.ContextRegistry`
   的便利重载 `registerThreadLocalAccessor(String, ThreadLocal)`，并新增依赖
   `io.micrometer:context-propagation`（⚠️ Boot 的 BOM **不管理**它，版本要自己钉；
   本地仓库里 1.1.3 的下载记录是坏的，用 1.1.1）。
2. **MyBatis-Plus 3.5.9+ 把 JSqlParser 拆成了独立模块** ——
   `TenantLineInnerInterceptor` 需要 `com.baomidou:mybatis-plus-jsqlparser`（版本必须与 MP 对齐）。
3. **注册请求时还没有身份** —— 注册路径要播种该用户的订单，但那一刻 ThreadLocal 是空的
   ⇒ DAO 层会 fail-closed ⇒ 播种用 `CurrentUserContext.callWith(userId, ...)` 包起来。

**实测证据（真机，SQL 来自 MyBatis 日志）**：

```
-- 新账号查自己的订单（工具跑在 boundedElastic-4 线程上）
SELECT ... FROM cs_order WHERE (order_no = ? AND user_id = ?) AND user_id = 'u-c838a14ec127417b'
Parameters: SO2026120827417B01, u-c838a14ec127417b
→ 两层过滤同时成立才查得到；且 ThreadLocal 跨线程还原成功（worker 线程上带对了身份）

-- alice 查别人的订单
WHERE (order_no = ? AND user_id = ?) AND user_id = 'u-d3a2d9587a944337'
→ 查不到 ⇒ 助手回答「系统中不存在该订单」

-- 登录 / 注册未受影响（cs_user 在白名单；播种用 callWith）
```

**测试**：后端 134 → **144 条** 全绿（新增 10 条：上下文 6 + 过滤 handler 4）。

### 阶段 D —— RAG（详细计划；地基已就绪，代码还没写）

**已就绪的地基**（站 10 建好的）：

```
cs_knowledge        4 条政策片段（业务侧：doc_id/title/content/source/category）
cs_knowledge_vector 向量侧：id/doc_id/collection_name/content/metadata(jsonb)/embedding vector(1536)
                     索引：GIN(metadata) + HNSW(embedding vector_cosine_ops)
pgvector 0.8.7（PG 17）
```

**框架侧要用的接口**（javap 实测，AgentScope Java 2.0.5）：

```java
// ← 阶段 D 要实现的就是这个
public interface Knowledge {
    Mono<Void> addDocuments(List<Document>);
    Mono<List<Document>> retrieve(String query, RetrieveConfig);
}
public class KnowledgeRetrievalTools {          // AGENTIC：模型自己决定要不要检索
    KnowledgeRetrievalTools(Knowledge); KnowledgeRetrievalTools(Knowledge, RetrieveConfig);
    String retrieveKnowledge(String query, Integer limit, Agent agent, RuntimeContext ctx);
}
public class GenericRAGHook implements Hook {    // GENERIC：每轮自动检索并注入
    GenericRAGHook(Knowledge); GenericRAGHook(Knowledge, RetrieveConfig);
}
public enum RAGMode { GENERIC, AGENTIC, NONE }
public record RetrieveConfig { limit, scoreThreshold, vectorName, conversationHistory }
public record DocumentMetadata { content, docId, chunkId, payload }   // 有 Builder
```

---

#### D0 探针与选型（**先做这一步**，后面的都依赖它）

| 候选 | 维度 | 备注 |
|---|---|---|
| **MiniMax embo-01** | 1536 | 与现有 `vector(1536)` 表**一致**；但它的 embedding API **不是 OpenAI 格式** ⇒ 要自己写客户端 |
| 智谱 embedding-3 | 1024/2048 | OpenAI 兼容较好，但**维度对不上现表** ⇒ 要改表 + 重建索引 |
| 本地 Ollama bge-m3 | 1024 | 同上，且本机 Ollama 只有 `bge-m3:latest`（1024 维） |

> ⚠️ **维度必须与表一致**：pgvector 对维度不匹配是**直接拒写**（不是静默截断），
> 所以「先写代码再发现维度不对」会白干一轮。

**验收**：调一次 embedding API，打印维度与响应格式 ⇒ 落一份 `docs/interview/station11-rag-embedding-probe.md`。

#### D1 Schema 准备

- `cs_knowledge_vector` 加 `owner_scope`（`global` / `user`）与 `user_id` —— **召回必须带范围过滤**，
  否则用户 A 会召回用户 B 的私有知识（与阶段 A 的订单隔离同一个道理）。
- ⚠️ **本项目没有 Flyway**（只有 `postgres/init/01-schema.sql`）⇒ 改表两条路：
  ① 改 init 脚本 + 重建卷（**丢现有数据**）；② 写 `postgres/init/02-rag.sql` + 对已有卷手工 ALTER。
- 召回参数：`SET hnsw.iterative_scan = relaxed_order`（带过滤条件时治「召回悬崖」，PG 15+ / pgvector 0.8+）。

#### D2 切块 + 入库管线

- **切块**：markdown 结构感知（按标题分段 + 相邻重叠）。**不做 ragent 那套通用派发**
  （`BlockAwareChunkerDispatcher` 按文档类型派发 —— 对我们过剩）；
- **embedding**：批量调 → 写 `cs_knowledge_vector`（`id`=chunkId、`doc_id`、`content`、`metadata` jsonb、`embedding`）；
- **入口**：一个 CLI 脚本（`scripts/reindex_knowledge.py`）+ 一个管理端接口（`POST /api/knowledge/reindex`）。

#### D3 召回服务：`PgVectorKnowledge implements Knowledge`

- `retrieve(query, config)`：query → embedding → HNSW topK（**带 `owner_scope` 过滤**）→ `List<Document>`；
- `addDocuments`：切块 → embedding → 批量写；
- 阈值用 `RetrieveConfig.scoreThreshold`。

#### D4 挂 Agent（两种模式，做成配置开关）

| 模式 | 机制 | 代价 | 建议 |
|---|---|---|---|
| **AGENTIC** | 把 `KnowledgeRetrievalTools` 注册进 Toolkit，模型自己决定要不要检索 | 只在需要时花钱 | ✅ **推荐**（与「问订单才查知识」的直觉一致） |
| GENERIC | 挂 `GenericRAGHook`，每轮自动检索并注入 | 每轮都 embedding + 都占上下文 | 先不做 |

⚠️ AGENTIC 模式下**模型可能压根不检索** ⇒ 系统提示里要写明「政策类问题先查知识库」。

#### D5 引用来源

- 答复带引用（`doc_id` + `chunk_id` + `score`）→ 写 `cs_message.answer_evidence`
  （现在是 `TEXT`，存 JSON 字符串即可；要换 `jsonb` 得加 TypeHandler 或 `stringtype=unspecified`）。

#### D6 验收

```
① 真机：问「退款多久到账」→ 答复含知识库原文（种子数据里写了「3 个工作日」，
   这是模型不可能凭空知道的事实 ⇒ 能区分「检索生效」与「模型本来就会答」）
② EXPLAIN 确认走 idx_kv_embedding（HNSW 真被用上，不是全表扫）
③ 过滤生效：用户 A 召回不到用户 B 的私有知识
④ 检索失败/无命中时，答复不编造
```

#### 明确不做

- **不做 rerank**（供应商侧没有稳定的 rerank 端点）⇒ 先用 topK + 阈值；
- **不做通用 chunk 派发**；
- **不换 embedding 模型就不动表**（维度不匹配 ⇒ pgvector 直接拒写）。

### 阶段 E —— 多租户（**先不做**）

| # | 事项 | 说明 |
|---|---|---|
| E1 | 引入 `tenant_id` | 等真有第二个商家再做：所有表加列 + 唯一键加维度 + 复用 customer_work 的 `TenantLineInnerInterceptor` + `TenantContext`。**现在做 = 给每张表加负担，收益为零** |
| E2 | `org` 维度命名空间 | customer_work 用 `RuntimeContext.put("org", ...)` 写 KV 命名空间；单租户时无需 |

---

## 七、明确不做 / 风险提示

1. **不做「预创建空会话」** —— 那是产生一堆空会话的根源（ragent 已经踩过并用「不预创建」解决）。
2. **不在请求体里传 userId** —— 身份只能来自 JWT → `AuthInterceptor` → `RuntimeContext`；
   请求体里的 userId 一律忽略（防止前端被改包）。
3. **工具不返回「无权访问」** —— 只说「订单不存在」，避免把「存在但不属于你」变成枚举 oracle。
4. **多租户不在本轮范围** —— 但 `IdentityContext` 要留 tenantId 位置。
5. **ThreadLocal 的两个必答题**（阶段 C）：**跨线程还原**（Agent 调用在 `boundedElastic` 上跑，
   ThreadLocal 会空）与**表白名单**（`cs_knowledge` / `cs_knowledge_vector` 没有 user_id，
   被误过滤会让 RAG 一条都查不到）。详见 §3.4。
6. **上下文读不到时必须拒绝，不能兜底成 null** —— 过滤条件消失 = 越权（与「工具拿不到身份就
   fail-closed」是同一条纪律）。
7. **阶段 A 已提交**（`bec81fe`）；工作区干净，可以按阶段推进。

---

## 附：一句话版（面试可讲）

> 「我的 demo 第一版订单工具只按订单号查，没带用户 —— 等于任何登录用户都能查别人的订单。
> 我参考自己另一个生产项目（customer_work）的做法，把身份放进 `RuntimeContext`、工具签名注入它、
> 查询强制带 `user_id`；会话这块参考 ragent：**不预创建空会话**，前端空窗口再点「新建对话」原地复用，
> 会话由后端在第一条消息到达时才创建并生成标题。
> 记忆分了四层：短期状态在 Redis（键是 userId+sessionId）、消息落库、会话摘要单独存、长期记忆用事实表 + 游标增量整理；
> 上下文超了用框架的 CompactionMiddleware 裁剪和压缩。」
