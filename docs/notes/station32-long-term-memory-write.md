# 站 32 阶段二：长期记忆「写」侧（对齐 ragent）

> 起因（用户原话）：「**开始做阶段二：长期记忆写侧，先落记忆表、学习器、裁决器、锁、容量与写入门禁，并补实测和回归测试。**」
>
> 阶段一把「一轮上下文有多长」这件事收成了一个总预算 + 两道闸门。
> 阶段二补上另一半：**跨会话记什么、怎么记、什么时候不记**。

---

## 0. 结论

1. ★ **写侧六件套全部落地**：记忆表（2 张）、**裁决器**、**学习器**、
   **锁**、**容量**、**写入门禁**（5 种拒绝理由），对齐 ragent 的 `AgentMemoryRepository` /
   `AgentMemoryJudge` / `AgentMemoryLearner` / `AgentMemoryLock` / `AgentMemoryEdit` / `AgentMemoryProperties`。
2. ★ **真机跑通**（本地 qwen3:8b + PostgreSQL）：
   4 句带长期偏好的对话 ⇒ **4 条记忆入库**；第二次学习「本批=3 条、内容变更=0 条」
   ⇒ **增量生效 + 判重生效**；游标推进到 395。
3. ★ **触发点挂在两条出口的汇合处**（`ChatSessionService#recordUser`）
   ⇒ 同步出口与 SSE 出口**天然都覆盖**（不是「各挂一次」）。
4. ★ **正确性靠 CAS、不靠锁**：锁只是「别白跑一次模型调用」的优化；
   游标 CAS 才是「多实例不重复学习」的保证。
5. ★ **用户隔离在 SQL 层自动生效**：记忆表**故意不进** DAO 过滤白名单
   ⇒ `TenantLineInnerInterceptor` 自动补 `AND user_id = 当前身份`；
   而游标表**必须进**白名单（主键就是 `user_id`，没有这一列）。
6. ★ **挖出一个「单测全绿、真机启动就炸」的 bug**：
   游标 DO 的字段写成 `id`，而表的列叫 `user_id` ⇒
   MyBatis-Plus 生成 `SELECT id, ... FROM cs_long_term_memory_cursor`
   ⇒ `ERROR: column "id" does not exist`。
   **单测全绿是因为内存实现根本不碰 DO。**
7. **全量测试 434 条全绿**（基线 404 + 本阶段 26 + SSE 加固 4）。

---

## 1. 写侧的形状：一次学习要走完六步

```
用户发言落库
   │
   ├─ ① 入口建游标（消息落库【之前】）—— 界线必须先于素材存在
   │
   └─ ② 异步触发学习（不挡用户）
          │
          ├─ ③ 拿用户级锁            ── 拿不到 ⇒ BUSY
          ├─ ④ 读游标 + 游标后的发言 ── 游标行缺失 ⇒ FAILED
          │                          ── 没新发言 ⇒ NOTHING_PENDING
          │                          ── 不够门槛 ⇒ BELOW_THRESHOLD
          ├─ ⑤ 裁决器（调模型）      ── 失败 ⇒ FAILED（一条都不写）
          │     ↓
          │    编辑计划（判重 / 防重复指向 / 容量淘汰）
          │     └─ 装不下 ⇒ CAPACITY_EXCEEDED
          │
          └─ ⑥ CAS 提交（推进游标 + 应用编辑，同一事务）
                └─ 游标被别人推过 ⇒ FAILED（本批放弃）
```

★ **五道写入门禁各自有独立的拒绝理由** —— 这不是为了分类而分类：
运维看到 `BELOW_THRESHOLD` 知道「门槛没到」、看到 `BUSY` 知道「别人在学」、
看到 `CAPACITY_EXCEEDED` 知道「记忆装不下了」，**三种情况的处置完全不同**
⇒ 统统吞成一句「学习失败」就没法运维了。

---

## 2. 记忆表（V8 迁移）

| 表 | 作用 | DAO 过滤 |
|---|---|---|
| `cs_long_term_memory` | 记忆本体：一条 = 一句值得记住的事实 | **不在白名单** ⇒ 拦截器自动补 `user_id` |
| `cs_long_term_memory_cursor` | 每用户一个游标（增量界线） | **在白名单**（主键就是 `user_id`，没这一列） |

```sql
CREATE TABLE IF NOT EXISTS cs_long_term_memory (
    id                BIGSERIAL PRIMARY KEY,
    user_id           VARCHAR(64)  NOT NULL,
    content           TEXT         NOT NULL,
    source_type       VARCHAR(32)  NOT NULL DEFAULT 'BACKGROUND',
    source_message_id VARCHAR(64),
    expressed_at      TIMESTAMP,
    invalid_at        TIMESTAMP,          -- NULL = 有效；删除走【失效】不物理删
    create_time       TIMESTAMP    NOT NULL DEFAULT now(),
    update_time       TIMESTAMP    NOT NULL DEFAULT now()
);
```

★ **为什么删除走「失效」而不是物理删**：事后能查「这条记忆什么时候被删的、被谁删的」。
★ **为什么 `cs_long_term_memory` 不进白名单**：让框架自动补 `user_id`
⇒ **业务代码忘了写 where 也越不了权**（与站 11 的「显式过滤 + 框架兜底」两层理念一致）。

---

## 3. 裁决器：为什么让模型判，以及为什么缩小模型的输出面

### 3.1 为什么必须用模型

「什么值得长期记住」是**语义判断**：

| 例子 | 该记吗 |
|---|---|
| 「我买东西一直要电子发票」 | ✅ 跨会话成立的偏好 |
| 「我这次订单号是 SO202611250001」 | ❌ 一次性状态 |
| 「平台的退款政策是 3 个工作日」 | ❌ 平台的事实，不是用户的 |

规则写不出来（关键词、句式都不足以区分）⇒ 只有模型能判。

### 3.2 ★ 缩小输出面：模型不填来源信息

ragent 让模型同时输出 `content` / `sourceMessageId` / `expressedAt`。
本项目**只让模型输出 `action` / `targetId` / `content`**，
来源信息由服务端用「本批最后一条用户发言」补齐
⇒ **模型的输出面更小 ⇒ 出错面也更小**。

★ 顺带躲开站 32 记过的坑：「结构化输出的最终消息带着文本」
⇒ 这里**不用框架的结构化输出工具**，让模型直接吐 JSON 文本，
自己剥 markdown 围栏、自己解析。

### 3.3 输出解析的三条纪律

| 纪律 | 失败时 | 为什么 |
|---|---|---|
| `finish_reason` 必须是 `stop` | 判非法 | 半截 JSON 不是裁决 |
| JSON 解析失败 | 判非法 | fail-closed：宁可这次不记 |
| `UPDATE`/`DELETE` 必须带 `targetId` | 判非法 | 不许猜要改哪一条 |

★ **记忆正文落库前必须脱敏**（复用 `RedactionMiddleware.mask`）——
记忆会进上下文 ⇒ 它就是一条「会被模型读到的用户数据」。

---

## 4. 编辑计划：判重 / 防重复指向 / 容量

对应 ragent 的 `AgentMemoryEdit.plan`，三件事：

1. **判重** —— 模型说「新增 X」但 X 已在记忆里 ⇒ 不重复写。
   判重对照的是「**这批之后仍然有效**的条目」（没改动的 + 改写后的 + 这批新增的），
   被删掉或改走的旧条目不算。
2. **防重复指向** —— 同一条记忆被同批裁决指向两次 ⇒ **直接判非法**。
   因为「先删后改」还是「先改后删」是有歧义的 ⇒ 不猜。
3. **容量** —— 记忆块有字符上限（按**渲染后**算，不是按条数）：
   - 装不下 ⇒ **先淘汰写入顺序最早的**（改写过的条目不参与淘汰，改写不新增占用）；
   - 淘汰完还装不下 ⇒ **抛容量异常、整批拒绝**。
     ★ 为什么不截断记忆：截断会让记忆块变成半截列表，
     模型可能把半截当完整 ⇒ 宁可这批不记。

---

## 5. 锁：它不是正确性保证

```java
// 锁：同一用户不并发学（省一次模型调用）
// CAS：提交时游标必须仍是我读到的那个值（多实例不重复学）
```

★ **正确性由 CAS 保证**（`LongTermMemoryCursorMapper#advance`）：

```sql
UPDATE cs_long_term_memory_cursor SET last_message_id = #{next}
 WHERE user_id = #{userId}
   AND (last_message_id = #{expected}
        OR (last_message_id IS NULL AND #{expected} IS NULL))
```

⇒ 影响行数不是 1 ⇒ 别人推进过了 ⇒ 本批放弃。

⚠️ 锁是**单实例语义**（与本项目 `SessionLock` / `UserConcurrencyGate` 同一口径）：
多实例部署时每个进程各算各的 ⇒ **但因为正确性靠 CAS，锁失效也不会写坏数据**
⇒ 换 Redis 锁是「省调用」，不是「修正确性」。

---

## 6. ★ 触发点：挂在两条出口的汇合处

```java
// ChatSessionService#recordUser
if (memoryLearner != null) {
    memoryLearner.ensureCursor(userId);      // ★ 入口建游标（消息落库之前）
}
ChatMessage stored = store.append(...);       // 消息落库
if (memoryLearner != null) {
    Schedulers.boundedElastic().schedule(() -> memoryLearner.learn(userId));  // ★ 异步
}
```

★ **为什么选这里**：同步出口（`/api/chat`）与 SSE 出口（`/api/chat/stream`）
**都走这一个方法** ⇒ 能力天然覆盖两条路。
这正是项目里「能力不能只接在一条路上」的解法：
**挂在两条路的汇合点，而不是各挂一次**。

★ **为什么游标要在消息落库【之前】建**：游标是「从哪开始学」的界线，
它必须在这条消息落库前就存在，否则第一次学习拿不到边界。

★ **为什么必须异步**：裁决要调一次模型（本地 qwen3 也要 8~15 秒）
⇒ 放在用户响应路径上会直接把响应时间翻倍。

---

## 7. 真机实测

### 7.1 学习成功

```
[memory] 长期记忆后台学习已提交，userId=u-6000cc82e1f84cd2，
         本批=26 条，内容变更=4 条：
  [新增：我买东西一直要电子发票，发票抬头是杭州某某科技有限公司。,
   新增：以后我的收货地址默认填杭州市西湖区文三路。,
   新增：我不喜欢电话催收，只接受短信通知。,
   新增：退货的时候请直接联系顺丰，别走邮政。]

[memory] 长期记忆后台学习已提交，userId=u-6000cc82e1f84cd2，
         本批=3 条，内容变更=0 条：[]
```

| 表 | 结果 |
|---|---|
| `cs_long_term_memory` | 4 行，`source_type=BACKGROUND`，`source_message_id` 有值 |
| `cs_long_term_memory_cursor` | `last_message_id=395`（已推进） |

★ **第二次「本批=3 条、内容变更=0 条」** 说明两件事：
① **增量生效**（不是全量重学）；② **判重生效**（没把同样的偏好再写一遍）。

### 7.2 ★ 挖出的 bug：DO 字段名与表列名不一致

```
### SQL: SELECT id, last_message_id, create_time, update_time FROM cs_long_term_memory_cursor WHERE (id = ?)
### Cause: ERROR: column "id" does not exist
```

★ **DO 第一版写的是 `private String id;`**，而表的主键列叫 `user_id`
⇒ MyBatis-Plus 按**字段名**映射列名 ⇒ 查了不存在的 `id` 列。
⇒ 修法：`@TableId(value = "user_id", type = IdType.INPUT) private String userId;`

★ **为什么单测全绿**：内存实现根本不碰 DO ⇒ **这条路径只有真机能暴露**。
（同站 32 阶段一那条「record 加第二个构造器 ⇒ 绑定期炸」是同一类问题的另一个变体。）

---

## 8. 与 ragent 的差异（明确列出）

| 项 | ragent | 本项目 | 为什么 |
|---|---|---|---|
| 裁决输出面 | content + sourceMessageId + expressedAt | **只 content + action + targetId** | 来源信息本来就该服务端填；输出面小 ⇒ 出错面小 |
| 锁 | Redisson `RLock`（跨实例） | 进程内 CAS 锁 | 正确性靠 CAS，锁只是省调用；本项目已有「单实例语义」的先例 |
| 背景素材 | 按会话加载 + 排除本批 | **该用户最近的往来消息**（排除本批） | 跨会话才是「长期」；第一版不做多会话拼装 |
| 落盘来源 | FLUSH（模型主动）+ BACKGROUND（后台） | **只有 BACKGROUND** | `flush_memory` 工具属阶段三 |
| 记忆块注入 | 中间件注入 | **不做**（阶段三） | 本阶段只做写侧 |
| 容量口径 | 渲染后字符数 | 同 | 真正占上下文的是渲染出来的那一坨 |
| 默认开关 | 开 | **关** | 抽取要调模型（成本 + 延迟），demo 默认关 |

---

## 9. 已知边界

1. ⚠️ **裁决质量取决于模型**：本地 qwen3:8b 记下来的内容**基本是原话**
   （它没有做「去口语化」的改写）⇒ 记忆块里会出现「我买东西一直要电子发票，发票抬头是…」
   这种带主语的口语句。语义正确、可追溯，但不如 ragent 那种「提炼过的短句」紧凑。
2. ⚠️ **记忆会一直累积**（只受字符上限与条数上限约束），
   而**读侧注入（阶段三）还没做** ⇒ 现在这些记忆只入库、不参与推理。
3. ⚠️ **一次学习最多取 50 条发言**，超出的留到下一批（游标只推进到本批最后一条）。
4. ⚠️ **`source_message_id` 指向「本批最后一条用户发言」**，
   不是「这句话具体出自哪一条」⇒ 追溯粒度是「这一批」，不是「这一句」。

---

## 10. 涉及文件

| 文件 | 变化 |
|---|---|
| `memory/LongTermMemoryItem.java` | 新增：记忆条目 + 快照 |
| `memory/LongTermMemoryCursor.java` | 新增：游标（区分「行不存在」与「值为空」） |
| `memory/LongTermMemoryDecision.java` | 新增：裁决动作 + 裁决结果 |
| `memory/LongTermMemoryEdit.java` | 新增：编辑计划 + 容量异常 |
| `memory/LongTermMemoryOutcome.java` | 新增：结局状态机（8 种） |
| `memory/LongTermMemoryBlock.java` | 新增：记忆块渲染（阶段三注入用） |
| `memory/LongTermMemoryRepository.java` | 新增：存储 SPI |
| `memory/InMemoryLongTermMemoryRepository.java` | 新增：内存实现（默认） |
| `memory/MybatisLongTermMemoryRepository.java` | 新增：MyBatis 实现（生产，事务 + CAS） |
| `memory/LongTermMemoryJudge.java` | 新增：裁决器（调模型 + JSON 解析） |
| `memory/LongTermMemoryLearner.java` | 新增：学习器（五道门禁 + 增量） |
| `memory/LongTermMemoryLock.java` | 新增：用户级锁 |
| `config/LongTermMemoryProperties.java` | 新增：配置（`mvp.long-term-memory`） |
| `dao/entity/LongTermMemoryDO.java` / `LongTermMemoryCursorDO.java` | 新增 |
| `dao/mapper/LongTermMemoryMapper.java` / `LongTermMemoryCursorMapper.java` | 新增 |
| `dao/UserScopeLineHandler.java` | 改：游标表进白名单 |
| `service/chatlog/ChatSessionService.java` | 改：触发点（建游标 + 异步学习） |
| `service/chatlog/ChatMessageStore.java` + 两个实现 | 改：加两个查询方法（学习素材 / 背景） |
| `config/ChatConfig.java` | 改：装配（存储选型 / 锁 / 裁决器 / 学习器） |
| `agent/middleware/RedactionMiddleware.java` | 改：`mask` 改 public（记忆要复用同一个脱敏纯函数） |
| `postgres/migrations/V8__long_term_memory.sql` | 新增：两张表 |
| `application.yml` | 新增：`mvp.long-term-memory.*` |

**测试**：`LongTermMemoryEditTest`（8）、`LongTermMemoryJudgeTest`（8）、
`LongTermMemoryLearnerTest`（10）—— 全量 **434 条全绿**。
