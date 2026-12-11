# 站 32 阶段九 / 九.5：两条写入路径怎么分工 —— 同一件事不写两遍，而且**不漏记**

> 起因（用户原话）：
> 「我觉得是写了两遍的问题，一遍是用户提出后端立刻调工具写、以及模型裁决自动写，导致重复写入了，
> 需要解决这个问题、看看 ragent 是如何做的只存一遍到数据库」
>
> 阶段九.5 起因（用户原话）：
> 「真实业务中**宁愿多记也不要漏记**」

---

## 0. 结论

1. ★ **根因不是「写重了」，是「同一条消息被两条路径各处理一次」**：

   | 路径 | 触发时机 | 延迟 | 覆盖面 |
   |---|---|---|---|
   | **工具写** `remember_memory` | 模型在当轮对话里当场调 | 0 | 只知道「这一条消息」，一次写一条 |
   | **后台裁决写** | 轮次结束后异步抽取 | 10~40 秒 | 这个用户积压的全部发言 + 背景 + 已有记忆 |

2. ★ **阶段九第一版（已废弃）**：后台**整条跳过**工具处理过的消息（按 `source_message_id`）
   ⇒ 「绝不重复写」是**确定性**的
   ⇒ 但「工具只记了消息里的一件事」时，**另一件永久丢失** ⇒ **违背「宁可多记不要漏记」**。

3. ★ **阶段九.5（当前口径）**：后台**重新裁决**这条消息，
   重复交给「同一件事不写两遍」的**内容判重**来挡
   ⇒ **宁可多记，也不能漏记**（口径与 ragent 一致：它的后台学习同样**不跳过**被工具处理过的发言）。

4. ★ **触发点必须落在「轮次结束」**：挂在「用户消息落库」那一刻时，本轮工具还没跑、
   工具写的记忆还不存在 ⇒ 后台看不到它 ⇒ 既挡不住重复、也补不上漏的。
   （对齐 ragent：它的 `scheduleMemoryExtraction` 挂在 `runHandle.onRelease` 上 —— **run 释放时**，
   正常结束与被中断都会触发。）

5. ★ **id 口径必须统一**：`source_message_id` 这一列，后台裁决写的是**业务消息号**
   （`ChatMessage#messageId()`）⇒ 工具也必须写业务消息号。
   【实测】写成自增主键 ⇒ 两边永远对不上 ⇒ 机制形同虚设。

6. ★ **真机还暴露了第三个漏记口子（已修）**：模型**口头说「我已经记住了」却没调工具**，
   而后台裁决按红线一（"不记指令"）把「以后请叫我李工」判成「行为约定」而不记
   ⇒ 这条事实**两边都没记** ⇒ 真丢。
   ⇒ 修法：红线一**补一个反例** —— 「叫我李工」这类**关于用户是谁的稳定偏好**要记，
   判据是「这句话说的是用户是什么样的人，还是助手该怎么做」。

7. **验收**：后端 **471 条测试全绿**（本阶段 +9）＋ **3 处变异逐一打红** ＋ 真机端到端。

---

## 1. 问题：两条路径为什么会各写一遍

```
用户：「记住，我不接受电话催收，只接受短信通知。我的收货地址在杭州市西湖区文三路。」
   │
   ├─ recordUser ──► 用户消息落库（id=42, messageId=m1797…）
   │                  └─ ★ 游标在这里建（入口，消息落库之前）
   │
   ├─ agent.call ──► 模型调 remember_memory × 2（两件事各写一条，0 延迟）
   │                  └─ 两条记忆都带 source_message_id = m1797…
   │
   └─ recordAssistant ──► 助手消息落库
                          └─ ★ 后台裁决在这里触发（轮次结束 ⇒ 工具写入已落库）
                             读游标之后的 3 条发言 → 裁决 → 判重 → 落库 → 推进游标
```

★ 两条路径拿到的是**同一条发言** ⇒ 判重必须挡在「写库」这一步，而不是「别让第二条路径看到它」。

---

## 2. ragent 怎么做的（读码）

> 仓库：`E:\Program Files\java_web\ragent`（Apache-2.0）

### 2.1 ★ 工具**无参**：模型只有触发权，没有内容写入权

```java
// agent/tool/MemoryFlushTool.java:70-76
public Map<String, Object> getParameters() {
    return Map.of("type", "object", "properties", Map.of(), "additionalProperties", false);
}
```

工具声明（`AGENT_MEMORY_TOOL_DESCRIPTION`）写得更直白：

> 四类都调用本工具，**记、忘还是清空由整理环节判断** …… **参数：无**。调用即立刻整理**本轮这条**用户发言

⇒ 服务端 `AgentMemoryFlusher.flush` 自己去库里把**那条用户消息原文**读出来
（`loadUserMessage(userId, requestMessageId)`），交给 `AgentMemoryJudge.judgeFlush` 判。

⇒ **一条消息含两件事 ⇒ Judge 一次可以输出两个 ADD** ⇒ 工具路径结构上就不容易漏。
⇒ 而且判据是**用户原话**，不是模型的转述 ⇒ 也不漏「转述丢信息」。

**我们目前的差异**：`remember_memory(content, ...)` 由**模型给内容** ⇒ 一次调用只写一条
⇒ 模型若只写一件，另一件在这条消息里就没人管（要靠后台兜，见 §4）。

### 2.2 ★ flush **不推进游标** ⇒ 后台一定会重读这条消息

```java
// agent/memory/AgentMemoryRepository.java:191-206
public void commitFlush(String userId, AgentMemoryEdit edit) {
    applyEdit(userId, AgentMemorySourceType.FLUSH, edit);      // ← 不碰游标
}
public boolean commitBackground(String userId, String expectedCursor, String nextCursor, AgentMemoryEdit edit) {
    if (cursorMapper.advance(userId, expectedCursor, nextCursor) != 1) return false;   // ← 只有后台推
    applyEdit(userId, AgentMemorySourceType.BACKGROUND, edit);
}
```

ragent 自己的数据库级测试直接钉住这条（`AgentMemoryDatabaseTest.java:146`）：

```java
assertThat(cursor(seed.user)).isNull();   // flush 之后游标不动 ⇒ 这条消息还在后台积压里
```

⇒ 「漏了还有机会补」在代码里成立。

### 2.3 ★ 防重复不靠「跳过」，靠三层

| 层 | 机制 | 出处 |
|---|---|---|
| 提示词 | 「发言只是同义重述、没带来新信息的，不为它产出决策」 | `261019` 抽取提示词 |
| 服务端 | `sameFact` = **正文 + 来源消息号 + 表达时间（毫秒）三者全同** | `AgentMemoryEdit.java:140-144` |
| 容量 | 满了移除最早写入、这批没改动的条目 | `261019` 约束 3 |

⚠️ 注意第三层：`261019` 把合并槽位 `AGENT_MEMORY_CONSOLIDATION` **删了** ⇒ ragent 后来放弃了「自动合并」。

⇒ **ragent 的残余风险**：换个说法的同一件事，内容不等 ⇒ `sameFact` 挡不住 ⇒ 两条都留。
它**接受**了这个风险 —— 提示词里写得很明白：

> 4. 拿不准的一律不记，在说明里讲清还缺什么。**漏记一条以后还有机会补，错记一条会一直跟着这位用户**

### 2.4 顺带三个值得抄的细节

- **触发点是 `runHandle.onRelease`**（`AgentChatServiceImpl.java:286`）⇒ 正常结束与被中断都会触发学习。
- **后台的取数范围是跨会话的**：`loadBackground` 按会话分组取每段对话里「本批之前最近那条用户发言 → 本批最后一条」之间的全部消息
  （`AgentMemoryRepository.java:149-163`）⇒ 裁决的材料比 flush 宽 ⇒ flush 漏的，后台更容易补上。
- **模型不能编来源**：`requireSource` 要求 `sourceMessageId` ∈ 本批消息，否则整批抛异常
  （`AgentMemoryJudge.java:222-229`）；表达时间取那条消息的入库时间，**不信模型写的时间**。
- **演进方向**：早期是「抽取台账表 `t_agent_memory_extraction`」（状态机 `PROCESSING` + 部分唯一索引），
  `261019` **删掉**改成**游标表** ⇒ 和我们一样是「无状态游标 + CAS」。

---

## 3. 阶段九第一版为什么错（我自己的坑）

第一版让后台按 `source_message_id` **整条跳过**工具处理过的消息：

```java
// 阶段九第一版（已删）
batch = skipHandled(batch, active);   // 整条剔除
```

⇒ 「同一件事只入库一次」是**确定性**的（不依赖模型自觉）。
⇒ 但**一条消息含两件事、工具只记一件时，另一件永久丢失** —— 而真实业务是「宁可多记也不能漏记」。
⇒ 而且这个坑**只有在真机上才暴露**：单测里「工具写了 A、后台写了 B」是两条不同的内容，看起来「不重复」很美，
真机上却是「用户说了一件事，系统只记住了半件」。

---

## 4. 阶段九.5：现在的口径

```java
// memory/LongTermMemoryLearner.java
active = repository.listActiveItems(userId);
int alreadyHandled = countHandled(batch, active);      // ★ 只数、不剔
if (alreadyHandled > 0) {
    log.info("[memory] 本批有 {} 条消息此前已被工具处理过，本次仍重新裁决（漏掉的事实能补上）", alreadyHandled);
}
judgement = judge.judge(active, batch, background, maxChars);   // ★ 全批都判
edit = LongTermMemoryEdit.plan(active, judgement.decisions(), maxChars);
```

⇒ 后台看到全批（含工具处理过的消息）⇒ **工具漏的那件事由后台补上**；
⇒ 重复由 `LongTermMemoryEdit.plan` 的内容判重挡住（归一化后同文即同条）。

| 场景 | 结果 |
|---|---|
| 工具记了 A，后台也判出 A | 内容同 ⇒ **挡** ⇒ 不重复 |
| 工具记了 A，后台判出 B（漏的那件） | 内容不同 ⇒ **放行** ⇒ **补上了** |
| 跨消息同一件事、同一种说法 | 内容同 ⇒ **挡**（比 ragent 的三要素更严） |
| 跨消息同一件事、换个说法 | 两条都在（**与 ragent 相同**，接受） |

★ **提示词配套**（否则模型会换个说法把工具记过的那件再记一遍）：

> ★ 【已有记忆】里已经有的事实，哪怕措辞不同，也不要换个说法再记一条；只有用户【改口、补充、范围变化】带来了增量时，才用 UPDATE 改写那一条（targetId 指它的 id）。
> ★ 一条发言里说了好几件事，就分别记成好几条 —— 宁可多记，也不要漏记其中一件。

---

## 5. ★ 真机暴露的第三个口子（已修）

【实测】第 2 句「以后请叫我李工」的日志：

```
[audit] tool call: remember_memory      ← 第 1 句：调了 2 次（两件事各一条）
（没有第 2 句的工具调用日志）             ← 模型只口头说「我已经记住了」，没调工具
[memory] 长期记忆后台学习已提交，…，本批=3 条，内容变更=0 条：[]   ← 后台也没记
```

⇒ 「以后请叫我李工」**两边都没记** ⇒ 真丢。

★ 归因：后台裁决按**红线一**（"不记指令"）判它 —— 「以后…」句式长得像行为约定。
⇒ 修法：**红线一补反例**（「叫我李工」是关于用户是谁的稳定偏好，不是行为约定）
+ 给一条判据：「那句话说的是**用户是什么样的人**，还是**助手该怎么做**」。

⇒ 这次修完，后台成了**兜底**：模型口头承诺但没调工具时，兜底那条路能接住。

---

## 6. ★ 阶段九.6：来源归属修复（模型选 + 服务端校验）

### 6.1 原来的问题

`LongTermMemoryJudge.parse` 把**所有决策的来源统一填成「本批最后一条」**：

```java
String sourceMessageId = batch.isEmpty() ? null : batch.get(batch.size() - 1).messageId();
```

⇒ 一批 3 条消息、模型记了 2 件事 ⇒ **两条记忆的来源都指向第 3 条** ⇒ 追溯不到真实出处。

⚠️ 而且这是个**陷阱**：一旦以后把来源加进判重键，两边对不上 ⇒ **判重直接失效**。
【实测】变异测试：判重键加上 `sourceMessageId` ⇒ 2 条用例立刻变红
（工具写的来源 = 本轮消息号，后台写的来源 = 本批最后一条 ⇒ 不同 ⇒ 不挡）。

### 6.2 改成 ragent 的形状：模型选 + 服务端校验

```java
// ① 提示词：「本批发言」每一行都带上 id，让模型有得选
sb.append("- ").append(msg.messageId()).append("：").append(msg.content()).append('\n');
// ★ 背景【不带 id】—— 它不在本批里 ⇒ 服务端无法校验 ⇒ 不让模型引用它

// ② 模型在每条决策里给出 sourceMessageId
{"decisions":[{"action":"ADD","content":"一句事实","sourceMessageId":"<用户消息ID>"}],"explanation":"…"}

// ③ 服务端校验：必须在【本批发言】里
Map<String, ChatMessage> byMessageId = …;           // 本批 id → 消息
ChatMessage source = byMessageId.get(claimedSource);
String sourceMessageId = source == null ? null : source.messageId();
LocalDateTime expressedAt = source == null ? null : expressedAt(source);
```

⇒ **表达时间也一起取对**：那条消息的入库时间，而不是「批末那条」的时间。

### 6.3 ★ 校验不过怎么办：宁可来源空着，也不能写错；但事实不丢

| 情况 | 处理 | 理由 |
|---|---|---|
| id ∈ 本批 | 用它（+ 那条消息的表达时间） | 正常路径 |
| id ∉ 本批 / 没给 | **来源留空**，事实照记 + 告警日志 | **宁可多记不漏记**：丢掉这条事实就是漏记；写错来源则是污染追溯 |
| 整批作废 | ❌ 不这么做 | ragent 是「id 写错 ⇒ 整批作废」，但本地只有 qwen3:8b ⇒ 整批作废 = 整批漏记 ⇒ 不可接受 |

⚠️ 这与 ragent 有意不同：**ragent 判错就整批作废**（`requireSource` 抛异常），
因为它的模型是生产级的；**我们改成「错的那条降级，其余照写」**。
⇒ 代价：可能留下一条来源为空的记忆（事实还在，可追溯性差一档）；
⇒ 收益：模型的抖动不会让整批白学。

### 6.4 顺带挖出的第二个口子：模型输出被【截断】⇒ 整批漏记

【实测】直接打本地模型（qwen3:8b）发现它是**思考模型**：

```
finish_reason: length   completion_tokens: 1024   ← 输出预算被【推理】吃光
可见正文：空（或只到一半）⇒ 整段 JSON 解析失败 ⇒ 旧实现整批作废 ⇒ 这一批的事实全丢
```

⇒ 两处修：
1. **输出预算 1024 → 4096**（与主模型 `max-completion-tokens: 4096` 对齐；成本按实际生成计）；
2. **截断兜底**：整段 JSON 解析不了时，把 `decisions` 数组里**已经写完整**的那几条
   （按括号配平扫出来）救出来继续用 ⇒ **不能因为最后一个右括号没写完就丢掉整批**。

⇒ 这条正是「宁可多记不漏记」的又一个实例：**宁可少判几条，也不能整批丢掉**。

### 6.5 验收

- 单测：裁决器 5 条新用例（模型选的来源被采用 / 来源不再是「批末」/ 外来 id ⇒ 来源空但事实在 / 没给 id ⇒ 来源空 / **输出被截断 ⇒ 已完整的决策照常落库**）
- 端到端：学习器写进去的记忆，来源指向真正出自的那句话
- 变异测试：退回「本批最后一条」⇒ **4 条用例变红**
- **直接问本地模型**（同一份提示词）：4 条决策、来源全部正确（含「一条消息两件事 ⇒ 两条决策都指向那一句」）
- 全量：后端 **476 条**全绿

---

## 7. 验收

### 7.1 单测（`LongTermMemoryToolBackgroundTest`，8 条）

| 用例 | 钉住什么 |
|---|---|
| `backgroundFillsWhatTheToolMissed` | ★ **工具漏掉的那件被后台补上**，且同一件不写两遍 |
| `sameFactIsNotWrittenTwice` | 工具记过的、裁决换个说法再判一次 ⇒ 写不进去 |
| `handledMessageIsStillJudged` | ★ 工具处理过的消息**仍进裁决器**（补上漏记的前提） |
| `multipleFactsInOneBatchBecomeMultipleMemories` | 一条发言两件事 ⇒ 分别记成两条 |
| `legacyItemsWithoutSourceDoNotBlockJudging` | 老数据（无来源号）不算「已处理」 |
| `toolRecordsSourceMessageId` | 工具把消息号写进 `source_message_id`；`source_type=FLUSH` |
| `toolWithoutMessageIdStillWrites` | 没有消息号也能写（只是没法追溯） |
| `learnTriggersAfterTheTurnNotOnUserMessage` | 后台学习在**轮次结束**才触发（游标仍在入口建） |

★ 断言的写法有讲究：**裁决器必须从「它真的看到的那批发言里」读事实**
（第一版写成写死结论，结果变异测试打不红 —— 已被「收紧断言」这一轮修正）。

### 7.2 变异测试（3 处，逐一打红）

| 变异 | 变红的用例数 |
|---|---|
| 退回「整条跳过工具处理过的消息」（阶段九第一版） | **2**（含「不漏记」那条） |
| 判重关掉 | **2** |
| 判重键加上 `sourceMessageId`（来源错位的陷阱） | **2** |

### 7.3 全量回归

```
后端：471 条（阶段九第一版 469 − 7 旧用例 + 8 新用例 + 1 提示词用例）⇒ 0 失败 0 错误 ⇒ BUILD SUCCESS
```

### 7.4 真机端到端

脚本：`scripts/verify_memory_no_loss.py`（新增，可复跑）

```
python scripts/restart_app.py --wait 200
python scripts/verify_memory_no_loss.py
```

判定：说一条**含两件事**的话 + 两句凑门槛 ⇒ 等后台 ⇒ **三件事最终都在记忆里**，
且一次性的订单号**没**进记忆。

【实测】最后一次运行（红线一补反例之后）：

```
用户：记住，我不接受电话催收，只接受短信通知。我的收货地址在杭州市西湖区文三路。
  ⇒ 工具写 2 条（FLUSH × 2，来源同一条消息）
用户：以后请叫我李工。
  ⇒ 工具写 1 条（FLUSH）
用户：我的订单号是 SO12345678。
  ⇒ 一次性状态，没进记忆 ✓

记忆库：收货地址为杭州市西湖区文三路 / 不接受电话催收，仅接收短信通知 / 称呼为李工
后台裁决：本批=3 条，内容变更=0 条   ← ★ 重新裁决了整批，但一条都没重复写
判定：✓ 不漏记（催收 / 文三路 / 李工 都在）· 含「催收」的条目数 = 1 · ✓ 订单号没进记忆
```

⚠️ **上一轮（红线一补反例之前）**：同样的输入，「以后请叫我李工」**两边都没记** ——
模型只口头说「我已经记住了」没调工具，后台又按红线一判成「行为约定」⇒ **真丢**。
补了反例之后同一句话能被记下来 ⇒ 这就是「真机 → 归因 → 改 → 复验」的完整闭环。

---

## 8. 取舍表（三方最终口径）

| 维度 | ragent | agent-mvp 阶段九第一版 | **agent-mvp 阶段九.5 / 九.6（当前）** |
|---|---|---|---|
| 工具的内容由谁决定 | **服务端 Judge**（模型无参） | 模型给 content | 模型给 content |
| 工具能否一次记多件事 | ✅ | ❌（要靠模型多调几次） | ❌（同上） |
| flush/工具写是否推游标 | ❌ 不推 | ❌ 不推 | ❌ 不推 |
| 后台是否跳过已处理的消息 | ❌ 不跳过 | ✅ **跳过** | ❌ **不跳过** |
| 重复怎么挡 | 提示词 + 三要素判重 | **确定性**（跳过） | 提示词 + 内容判重 |
| 工具漏掉的那件 | ✅ 后台兜底（材料更宽） | ❌ **永久丢失** | ✅ 后台兜底 |
| 换个说法的重复 | 两条都在 | 挡得住 | 两条都在（接受） |
| 决策来源是否准确 | ✅ 模型选 + 服务端校验（**校验不过 ⇒ 整批作废**） | ❌ 统一填「本批最后一条」 | ✅ 模型选 + 服务端校验（**校验不过 ⇒ 那条来源留空、事实照写**） |

⇒ **一句话**：ragent 与本项目现在**口径一致**（宁可多记、不漏记）；
只剩两处差别，都是**有意为之**：
① 我们的工具内容仍由模型给（ragent 是服务端 Judge）；
② 我们的来源校验**失败时降级**而不是整批作废（本地模型弱，整批作废 = 整批漏记）。

---

## 8.5 ★ 真机又暴露的第三个口子：会话【尾部】永远判不到

【实测】说 4 句话，第 4 句「我住在杭州。」**既没被工具写，也没被裁决写** ⇒ 事实丢失。

★ 根因不在漏记机制，在**抽取门槛**：
后台裁决要**攒够 3 条**才叫一次模型；而每判一次，游标就推到最后一条 ⇒
⇒ 累计到 3 条的那一批判完，**剩下的 1~2 条永远不够门槛** ⇒ 一直挂在游标后面。

⇒ 用户说完话就停下 ⇒ **最后 1~2 条发言里的隐含事实（模型没当场用工具记的）永远进不了记忆**。

⚠️ ragent 是同样的机制（门槛 3 条、游标推进）⇒ **行业通例**，但在本项目的「宁可多记不漏记」口径下它是个漏洞。

⇒ 三条可选修法（各有代价，见交付时的讨论）：
- **A. 门槛降到 1** ⇒ 每条发言都判 ⇒ 零尾部漏记；代价 = 每条发言一次模型裁决（成本/延迟上升）。
- **B. 保留门槛 + 尾部兜底** ⇒ 轮次结束后再延迟 N 秒判一次（绕过门槛）⇒ 成本只在「用户停下来」时多一次；改动稍大。
- **C. 不改，写进文档** ⇒ 与 ragent 同款行为，讲解时讲「这是行业取舍，我知道自己选了哪边」。

---

## 9. 相关文件

| 文件 | 作用 |
|---|---|
| `src/main/java/com/example/mvp/memory/LongTermMemoryContextKeys.java` | 上下文键（`mvp_reply_to_message_id`） |
| `src/main/java/com/example/mvp/memory/LongTermMemoryLearner.java` | 阶段九.5：只数不剔、全批重裁 |
| `src/main/java/com/example/mvp/memory/LongTermMemoryJudge.java` | 提示词：已有记忆别重记 / 一条发言多件事 / 红线一反例 |
| `src/main/java/com/example/mvp/memory/LongTermMemoryEdit.java` | 内容判重（归一化） |
| `src/main/java/com/example/mvp/agent/tool/RememberMemoryTool.java` | 写来源消息号（`FLUSH`） |
| `src/main/java/com/example/mvp/controller/ChatController.java` / `ChatStreamController.java` | 入口放消息号 |
| `src/main/java/com/example/mvp/service/chatlog/ChatSessionService.java` | 触发点：游标在入口、学习在轮次结束 |
| `src/test/java/com/example/mvp/memory/LongTermMemoryToolBackgroundTest.java` | 新增：8 条回归 |
| `src/test/java/com/example/mvp/memory/LongTermMemoryPromptTest.java` | 提示词 JSON 示例合法 + 红线一反例 |
| `scripts/verify_memory_no_loss.py` | 新增：真机验证脚本 |
