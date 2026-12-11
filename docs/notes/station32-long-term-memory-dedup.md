# 站 32 阶段九：同一件事只入库一次（对齐 ragent 的 `REPLY_TO_MESSAGE_ID`）

> 起因（用户原话）：
> 「我觉得是写了两遍的问题，一遍是用户提出后端立刻调工具写、以及模型裁决自动写，导致重复写入了，
> 需要解决这个问题、看看 ragent 是如何做的只存一遍到数据库」

---

## 0. 结论

1. ★ **根因不是「写重了」，是「同一条消息被处理了两次」** —— 长期记忆有**两条写入路径**，
   都会拿到同一条用户发言：

   | 路径 | 触发时机 | 延迟 | 覆盖面 |
   |---|---|---|---|
   | **工具写** `remember_memory` | 模型在当轮对话里当场调 | 0 | 只知道「这一条消息」 |
   | **后台裁决写** | 轮次结束后异步抽取 | 10~40 秒 | 这个用户积压的全部发言 |

   ⇒ 同一件事被写两遍。实测（阶段八）：「不接受电话催收」+「我不接受电话催收」。

2. ★ **解法（对齐 ragent）**：运行时上下文里带一个 `REPLY_TO_MESSAGE_ID`
   → 工具把**本轮消息的业务消息号**记进 `source_message_id`
   → 后台裁决**跳过**那些「已经有记忆指向它们」的消息
   ⇒ 同一条消息只被处理一次 ⇒ **确定性**（不依赖模型自觉，也不依赖内容归一化能不能对上）。

3. ★ **但只做第 2 步不够** —— 【实测】真机跑第一版时仍出现重复，
   因为**后台学习的触发点**在「用户消息落库那一刻」，那时本轮工具还没跑完、
   工具写的记忆**还不存在** ⇒ 后台照旧把这条消息抽了一遍。
   ⇒ ★ **把触发点从「用户消息落库」挪到「轮次结束」**
   （对齐 ragent 的 `scheduleMemoryExtraction`，它的注释写明「**轮次结束后**异步尝试一次后台学习」）
   ⇒ 实测：挪之前 3 条消息产出 4 条记忆（其中 2 条是同一件事）；挪之后 3 条消息产出 3 条记忆，零重复。

4. ★ **id 口径必须统一**（最容易白做的地方）：
   `source_message_id` 这一列里，**后台裁决写的是业务消息号**（`ChatMessage#messageId()`）
   ⇒ 工具也必须写业务消息号。
   【实测】把它写成自增主键 ⇒ 机制「看着在、其实永远匹配不上」
   ⇒ 变异测试里改回主键比对，3 条用例立刻变红。

5. ★ **游标要推过原始批次的最后一条**（含被跳过的那些）
   ⇒ 被工具处理过的消息不会被反复重读、反复重跳；
   若「整批都被跳过」⇒ 只推游标、不写记忆、不调模型。

6. **验收**：后端 **469 条测试全绿**（新增 7 条）＋ **3 处变异逐一打红** ＋ 真机端到端复验通过。

---

## 1. 问题的精确定位（实测）

### 1.1 两条路径的时序

```
用户：「记住，我不接受电话催收，只接受短信通知。」
   │
   ├─ ChatController.recordUser ─────► 用户消息落库（id=42, messageId=m1797…）
   │                                      └─ 触发后台学习 ← ★ 阶段九之前：此刻就触发
   │
   ├─ agent.call(...) ──► 模型决定调 remember_memory ──► 工具写记忆（source_message_id=m1797…）
   │
   └─ recordAssistant ──────────────► 助手消息落库 ← ★ 阶段九之后：此刻才触发后台学习
```

### 1.2 阶段八的实测残留

阶段八加了「服务端归一化判重」（`LongTermMemoryEdit.sameFact`），能挡住**措辞完全一致**的重复，
但挡不住**换个说法**：

- 「不接受电话催收」 vs 「我不接受电话催收」 → 归一化后相等 ✅ 能挡
- 「仅接受电子发票」 vs 「只接受电子发票」 → 归一化后不等 ❌ 挡不住

⇒ 语义级判重做不到 ⇒ 必须从**消息层面**保证「一条消息只被处理一次」。

---

## 2. ragent 怎么做的（读码）

> 仓库：`E:\Program Files\java_web\ragent`（Apache-2.0）

### 2.1 键是应用自有的，不是框架自带

```java
// agent/trace/AgentTraceContextKeys.java:38
public static final String REPLY_TO_MESSAGE_ID = "ragent_reply_to_message_id";
```

框架只提供 `RuntimeContext.put(String, Object)` 与 `<T> T get(String)`
（【实测】`javap` 反编译 `agentscope-core-2.0.5.jar` 确认），键名由应用自己定。

### 2.2 三处用法

| 位置 | 作用 |
|---|---|
| `AgentChatServiceImpl.java:330` | `runtimeContext.put(AgentTraceContextKeys.REPLY_TO_MESSAGE_ID, scope.replyToMessageId())` —— 把本轮请求消息 id 放进上下文 |
| `MemoryFlushTool.java:88` | `context.get(AgentTraceContextKeys.REPLY_TO_MESSAGE_ID)` —— 工具读它，写进记忆的来源 |
| `AgentMemoryFlusher.flushLocked` | **只判这一条消息**（`loadUserMessage(userId, requestMessageId)`），`later`（请求之后用户又说的话）只作约束、**不替后台消费**；`commitFlush` **不推进游标** |

### 2.3 ★ ragent 的后台学习**并不跳过**被工具处理过的消息

```java
// agent/memory/AgentMemoryLearner.java（类注释原文）
后台学习：每轮结束后异步尝试一次，从用户说过的话里自动发现值得长期记住的信息
…
主动整理过的发言照样会在这里被重读，靠 Judge 对照已有记忆与表达先后算出差异，不重复、不倒退
```

⇒ **ragent 靠「判重」而不是「跳过」**：
`AgentMemoryEdit.sameFact` 要求 **正文 + 来源消息号 + 表达时间（毫秒）三者全同** 才算同一条。

⚠️ **这意味着**：工具与裁决**换个说法**记同一件事时，ragent 也挡不住
（正文不等 ⇒ `sameFact` 为 false ⇒ 两条都留）。
⇒ 本项目在「跳过」这条路上走得更远：按**消息**去重 ⇒ 连换个说法也挡得住。

### 2.4 ★ ragent 的触发点（这条最关键）

```java
// agent/service/impl/AgentChatServiceImpl.java:347
/** 轮次结束后异步尝试一次后台学习，按用户累计够门槛才真正调模型 */
private void scheduleMemoryExtraction(String userId, String conversationId) { … }
```

而游标在**入口**建（`AgentChatServiceImpl.java:147` → `memoryLearner.ensureCursor(userId)`）。

⇒ **「入口建游标 + 轮次结束后触发学习」** —— 本项目阶段九直接照这个形状改。

---

## 3. 本项目的落地（读码）

### 3.1 新增：上下文键

```java
// memory/LongTermMemoryContextKeys.java
public static final String REPLY_TO_MESSAGE_ID = "mvp_reply_to_message_id";
```

### 3.2 入口：把本轮消息的业务消息号放进上下文

```java
// controller/ChatController.java、controller/ChatStreamController.java（两条出口同一处口径）
ChatMessage userMessage = chatSessionService.recordUser(sessionId, userId, request.message());
RuntimeContext runtimeContext = agentFactory.contextFor(userId, sessionId);
if (userMessage != null && userMessage.messageId() != null) {
    runtimeContext.put(LongTermMemoryContextKeys.REPLY_TO_MESSAGE_ID, userMessage.messageId());
}
```

⚠️ 【读码 + 实测】框架把 `RuntimeContext` **原样**交给工具：
`ToolMethodInvoker.convertParameters` 里 `parameter.getType() == RuntimeContext.class` ⇒ 直接塞同一个实例；
即使框架派生了子上下文，`RuntimeContext.Builder.from` 会**复制 `stringAttributes`** ⇒ 值不会丢。

### 3.3 工具：把消息号写进来源

```java
// agent/tool/RememberMemoryTool.java
String replyToMessageId = context == null
        ? null : context.get(LongTermMemoryContextKeys.REPLY_TO_MESSAGE_ID);
… new LongTermMemoryDecision(Action.ADD, null, masked, replyToMessageId, LocalDateTime.now()) …
```

⇒ 落库后 `cs_long_term_memory.source_message_id = m1797…`（业务消息号）
⇒ 同时 `source_type = FLUSH`（阶段九新增：工具路径与后台路径在表里可区分）。

### 3.4 后台裁决：跳过已被处理的消息

```java
// memory/LongTermMemoryLearner.java
final List<ChatMessage> rawBatch = batch;
batch = skipHandled(batch, active);           // ← 按【业务消息号】剔除
rawLastId = rawBatch.get(rawBatch.size() - 1).id();
if (batch.isEmpty()) {
    return advanceOverHandled(userId, cursor, rawLastId);   // ← 整批被跳过：只推游标
}
```

### 3.5 ★ 触发点挪到「轮次结束」

```java
// service/chatlog/ChatSessionService.java
public ChatMessage recordUser(...) {          // ← 只建游标
    memoryLearner.ensureCursor(userId);
    …
}

public ChatMessage recordAssistant(...) {     // ← 触发后台学习
    …
    Schedulers.boundedElastic().schedule(() -> memoryLearner.learn(userId));
}
```

⇒ 同步出口与 SSE 出口**都经过 `recordAssistant`** ⇒ 触发点只有一个（不是「两条路各挂一次」）。

---

## 4. ★ 那处竞态（实测踩到，值得单独记）

【实测】第一版只做了「跳过」，真机跑完仍然是 4 条记忆：

```
· 不接受电话催收，仅通过短信通知      ← 工具写
· 我的收货地址是杭州市西湖区文三路      ← 裁决写
· 以后请叫我李工                       ← 裁决写   ┐ 同一件事
· 用户希望被称呼为李工                  ← 工具写   ┘ 两种说法
```

原因：后台学习在**用户消息落库那一刻**就启动了 ⇒ 它读「已处理消息集合」时，
本轮的 `remember_memory` **还没写**（模型还在思考要不要调工具）⇒ 跳过失效。

⇒ 修法：**触发点挪到轮次结束**（助手消息落库 = 本轮工具调用已经结束、写入已经落库）。

改完实测（同一脚本、同一模型）：

```
· 不接受电话催收，仅通过短信通知   ← 工具（source=m17969821714358cc139ed）
· 称呼为李工                      ← 工具（source=m179698219621486561d60）
· 我的收货地址是杭州市西湖区文三路   ← 裁决（source=m1796982188321ad7ed0d6）

日志：[memory] 跳过 2 条已被工具处理过的消息（避免重复写入）
日志：[memory] 长期记忆后台学习已提交，…，本批=1 条，内容变更=1 条：[新增：我的收货地址…]
```

⇒ 3 条消息 ⇒ 3 条记忆，**每条一个来源消息号，零重复**。

---

## 5. ★ id 口径（最容易白做的地方）

| 写入方 | `source_message_id` 写的什么 |
|---|---|
| 后台裁决（`LongTermMemoryJudge.parse`） | `batch.get(last).messageId()` —— **业务消息号** |
| 工具（阶段九） | 必须也是**业务消息号** |

⚠️ 我第一版在控制器里写的是 `String.valueOf(userMessage.id())`（自增主键）
⇒ 工具写进去的是 `42`，后台手里的是 `m1797…` ⇒ **两边永远对不上**
⇒ 功能「看着还在」（表里有来源号、日志也在打），实际一次都没跳过。

【实测】变异测试把它改回主键比对 ⇒ **3 条用例立刻变红**（含「工具写 + 后台裁决 ⇒ 只入库一次」那条）。

⇒ 结论：**凡是「两个组件用同一个 id 互相匹配」的地方，id 口径必须写成断言，不能靠约定。**

---

## 6. 游标与「整批被跳过」

- 游标 = 「后台学到哪条消息」。被工具处理过的消息**也算处理完了**（工具替它们记过了）
  ⇒ 游标推过**原始批次**的最后一条，而不是「最后一条被裁决的消息」。
- 若**整批**都被跳过 ⇒ 没有要裁决的东西 ⇒ **只推游标**（不写记忆、不调模型）
  ⇒ 否则每次学习都把这一批重读一遍、再跳一遍 ⇒ **永远卡在这一批**，后面新说的话反而学不到。
- CAS 语义不变：推进游标仍走 `commitBackground(userId, expectedCursor, nextCursor, emptyEdit)`
  ⇒ 游标被别人推过 ⇒ 一样放弃本批。

---

## 7. 验收

### 7.1 单测（新增 `LongTermMemoryDedupByMessageTest`，7 条）

| 用例 | 钉住什么 |
|---|---|
| `skipsMessagesAlreadyHandledByTool` | 工具处理过的消息不进裁决；记忆不重复；游标推过原始批次最后一条 |
| `keepsWholeBatchWhenNothingHandled` | 没有来源号的老数据**不**算「处理过」⇒ 一条都不裁剪 |
| `advancesCursorWhenWholeBatchHandled` | 整批被跳过 ⇒ 不调裁决、只推游标 |
| `toolRecordsSourceMessageId` | 工具把消息号写进 `source_message_id`；`source_type=FLUSH` |
| `toolWithoutMessageIdStillWrites` | 没有消息号也能写（只是没法被后台跳过） |
| `toolAndBackgroundDoNotDuplicate` | **换个说法**也不行 ⇒ 只有「跳过那条消息」能挡 |
| `learnTriggersAfterTheTurnNotOnUserMessage` | 后台学习在**轮次结束**才触发（游标仍在入口建） |

### 7.2 变异测试（3 处，逐一打红）

| 变异 | 变红的用例数 |
|---|---|
| `skipHandled` 直接返回原批（不跳过） | 3 |
| 整批被跳过时不推进游标 | 1 |
| 用自增主键比对（id 口径错） | 3 |

### 7.3 全量回归

```
后端：469 条（阶段八基线 462 + 本阶段 7）⇒ 0 失败 0 错误 ⇒ BUILD SUCCESS
```

### 7.4 真机端到端

脚本：`scripts/verify_memory_dedup.py`（新增，可复跑）

```
python scripts/restart_app.py --wait 200
python scripts/verify_memory_dedup.py
```

判定：含「催收」的记忆**条数 == 1** ⇒ 工具写的那条，后台裁决**没有**再抽一遍。

---

## 8. 取舍与已知边界

1. ★ **一条消息含两件事、工具只记一件 ⇒ 另一件也丢了**（跳过整条消息的代价）。
   换来的是「绝不重复写」的**确定性**。
2. ★ **语义近义但不同消息**（用户先说「仅接受电子发票」，后说「我只要电子发票」）
   ⇒ 两条消息不是同一条 ⇒ 后台仍会抽第二条 ⇒ 依然可能留下两条近义记忆。
   这是**跨消息**的语义重复，本阶段不解决（阶段八的内容归一化只能挡措辞一致的）。
3. ★ **工具的判断可能不如裁决准**：工具只记「模型当场认为值得记的」，
   而裁决有「已有记忆 + 背景消息」的全景 ⇒ 跳过的消息不会被裁决再评估一次。
4. **删除记忆会「复活」旧事实吗？** 用户删掉工具写的那条记忆后，
   若该消息还没被游标推过，后台会把它当成「未处理」⇒ 再抽一次。
   （游标已推过就不会。）这是「用户删了记忆」与「后台抽取」的语义冲突，未定论。
5. **触发点挪到轮次结束 ⇒ 轮次失败（没写助手消息）时那一轮不触发学习**；
   那些事实要等下一轮结束才会被抽到。可接受（对话已经异常了）。

---

## 9. 三方对照（本阶段相关部分）

| 维度 | ragent | customer_work | 本项目（阶段九） |
|---|---|---|---|
| 模型当场写 | `flush_memory` 工具（只判这一条） | 框架 `recordToMemory` | `remember_memory` 工具 |
| 来源消息号 | `REPLY_TO_MESSAGE_ID`（应用自有键） | 未用 | `mvp_reply_to_message_id`（同形状） |
| 后台是否跳过已处理的消息 | **不跳过**，靠 `sameFact`（正文+来源+时间全同） | 未解决重复写 | **跳过**（按业务消息号）⇒ 连换个说法也挡 |
| 后台触发点 | **轮次结束后** | 异步 | **轮次结束后**（阶段九改） |
| 游标推进 | `commitFlush` 不推；后台推到本批最后一条 | — | 推到**原始批次**最后一条（含被跳过的） |

---

## 10. 相关文件

| 文件 | 作用 |
|---|---|
| `src/main/java/com/example/mvp/memory/LongTermMemoryContextKeys.java` | 新增：上下文键 |
| `src/main/java/com/example/mvp/memory/LongTermMemoryLearner.java` | 跳过逻辑 + 游标推进 |
| `src/main/java/com/example/mvp/agent/tool/RememberMemoryTool.java` | 写来源消息号 |
| `src/main/java/com/example/mvp/controller/ChatController.java` / `ChatStreamController.java` | 入口放消息号 |
| `src/main/java/com/example/mvp/service/chatlog/ChatSessionService.java` | 触发点挪到轮次结束 |
| `src/main/java/com/example/mvp/memory/InMemoryLongTermMemoryRepository.java` | 工具路径标 `FLUSH` ＋ 测试辅助 |
| `src/main/java/com/example/mvp/memory/MybatisLongTermMemoryRepository.java` | 同上（生产路径） |
| `mvp-web/src/views/MemoryView.vue` | 面板上把来源类型翻成中文（「当场记住」/「后台抽取」） |
| `src/test/java/com/example/mvp/memory/LongTermMemoryDedupByMessageTest.java` | 新增：7 条回归 |
| `scripts/verify_memory_dedup.py` | 新增：真机验证脚本 |
