# 站 42：刷新后接回「正在进行的同一轮」—— SSE 续订（业界标准做法）

> 用户诉求（对齐 DeepSeek / ChatGPT 的体验）：
> ① **生成过程中刷新页面 ⇒ 回到同一个会话，并且接着流式输出**（不是跳到空会话、不是「有会话进行中」的提示）；
> ② 不需要气泡提示「有会话生成中」—— 直接回到正在执行的会话继续生成，用户自然会继续等；
> ③ **例外**：一个会话还在生成时，另开一个会话去发消息 ⇒ 这时要提示「有消息正在生成中」，
>    并在**新会话那条已发出的消息**上给提示 + **重试按钮**（用户截图里的交互）。

---

## 一、★ 调研：业界是怎么做的

### 1.1 SSE 规范原生就有续订机制（我们之前没做）

| 要点 | 内容 |
|---|---|
| 事件游标 | 服务端每帧带 **`id:`**（WHATWG HTML §server-sent-events）。**id 必须是持久、有序的游标**，不能是连接内计数器 |
| 客户端行为 | 断线后浏览器自动重连，并把**最后收到的 id** 放在 `Last-Event-ID` **请求头**里 |
| 服务端义务 | **按 id 重放**它之后的帧 —— 「不按 id 保留历史，Last-Event-ID 就是个摆设」 |
| 重连的坑 | 要**先订阅、再重放**，并按序号**去重**（否则重放与实时之间有洞 / 有重复） |
| 状态码 | EventSource 遇到**非 200** 会**永久停止重连**（204 = 主动停止）⇒ 瞬时故障要回 200 + `retry:` + 干净关闭，**别甩 5xx** |
| 客户端选型 | `EventSource` **不能自定义请求头** ⇒ 带不了 `Authorization` ⇒ 用 fetch + ReadableStream（我们已经在用）⇒ 重连逻辑自己写 |

> 依据：MDN「Using server-sent events」/ WHATWG「Server-sent events」/ apurvkhare.com「SSE 深度剖析」/
> hivebook「SSE reconnection — Last-Event-ID, buffering and the 6-connection cap」。

### 1.2 会话模型：DeepSeek 是「一条只追加的事件日志」

DeepSeek Harness 把一次会话实现成**一条只追加、永不改写的事件日志**（`turn/start → turn/end` 逐帧追加，
每帧有 seq）；**fork / resume 都只是同一条事件流的不同投影**（复制前缀 / 继续追加）。
上下文由这条日志派生。

⇒ 对我们的映射：**一轮问答 = 一个 turn = 一条只追加的事件日志**；
**续订 = 从某个 seq 继续订阅同一条流**。

### 1.3 结论（本项目的落地）

| 业界做法 | 本项目怎么做 |
|---|---|
| 每帧带 `id:` | `ChatTurnRegistry` 给每帧分配 turn 内递增的 `seq`，SSE 帧带 `id: <seq>` |
| 会话即事件日志 | `ChatTurnRegistry.Turn` = 一条只追加的 `List<Frame>` |
| 断线重连带游标 | 续订端点 `GET /api/chat/stream/{turnId}?lastEventId=N`（我们用 fetch，带不了请求头 ⇒ 走 query） |
| 先订阅、再重放、去重 | `ChatTurnRegistry#subscribe`：**先挂订阅者**（带它的游标）⇒ 再重放 `seq > lastSeq` 的帧 ⇒ 实时推送也按游标过滤 |
| 跑完后仍可续订 | turn 结束后保留 5 分钟 ⇒ 刷新回来晚一点也能拿到最后的 `done` 帧 |
| 非 200 会永久终止 | 续订失败（turn 过期/不属于该用户）**回一个 error 帧**（HTTP 仍是 200），前端据此回退到「拉历史」 |

---

## 二、实现

### 2.1 后端

**新增 `com.example.mvp.chat.ChatTurnRegistry`**（进程内，~250 行）：

```
Turn = { turnId, userId, sessionId, frames(只追加), subscribers, done, reply }
publish(turn, eventName, payload)  → 分配 seq → 追加 → 推给所有订阅者（带 id + 逐帧 flush）
subscribe(turn, emitter, lastSeq, flusher, onFinish) → 先订阅、再重放 seq>lastSeq 的帧
completeTurn(turnId, reply) → 标记完成 + 收掉所有还挂着的连接
```

**`ChatStreamController`**：

- 首轮请求也**走同一套 publish**（不再直接往 emitter 写）⇒ 首轮连接与续订连接是**同一个 turn 的两个订阅者** ⇒ 拿到的帧完全一致；
- 收尾责任**只在 registry 一处**（避免两处 complete 同一个 emitter）；
- 新增**续订端点** `GET /api/chat/stream/{turnId}?lastEventId=N`：
  - 校验 turn 归属（`turn.userId() == 当前用户`）⇒ 别人的 turn 续订不到；
  - **不占用并发槽位**（那一轮已经在跑，槽位在它收尾时才释放）；
  - turn 不存在/已过期 ⇒ 回一个 error 帧（**不是 5xx**）+ 前端回退到「拉历史」。

**`SseFrame.DeltaPayload`** 加了两个字段：`sessionId`（站 41：刷新后能回到同一轮）与
`turnId`（站 42：续订的钥匙）。

### 2.2 前端

- `api/sse.ts`：解析 SSE 的 **`id:`** 字段（`RawFrame.id`）⇒ 续订游标；
- `api/chatStream.ts`：新增 **`resumeChatStream(turnId, lastEventId, signal)`**（GET 续订端点）；
- `store/chat.ts`：
  - **turn 记账**：收到带 `turnId` 的帧 ⇒ 把 `{turnId, sessionId, lastEventId, 已显示的正文}` 记到 localStorage（按用户分键，节流写）；
  - **`restoreActiveTurn()`**：刷新后读记账 ⇒ 恢复那个会话窗口 + 把已显示的正文放回气泡 + 调续订 ⇒ **接着流**；
  - **并发拒绝的处理**：后端返回 11003 ⇒ 把提示与 `retryable` 标记落在**用户发出的那条消息**上 ⇒ 旁边出现「重试」按钮；
  - **`retry(messageId)`**：把那条消息重发一次；
- `components/MessageBubble.vue`：消息下方渲染「提示 + 重试按钮」（重试图标复用已有的 `refresh`）；
- `App.vue`：登录后**先尝试续订**（有进行中的轮次就接回），没有才回到上次停留的会话。

### 2.3 ★ 一处「假阳性」的修正

站 41 曾用「历史里最后一条是用户消息 ⇒ 那一轮还在跑」来启发式判断 —— 有**假阳性**：
上一轮**失败**时 assistant 消息没落库，历史里也只剩一条 user 消息 ⇒ 被误判成「还在跑」⇒ 白白提示 30 秒。
⇒ 站 42 改成**以 turn 记账为准**（后端明确告诉我们「这一轮在跑」的凭据）。

---

## 三、★ 实测（本地模型 qwen3:8b，Ollama；云端额度用光了，改走本地）

### 3.1 刷新后续订 ⇒ 接着流（`scripts/verify_resume_after_refresh.py`）

```
② 请求 A：读了 2 帧就断开（模拟刷新）
   首帧：event=delta id=1 turnId=turn-8a8b1ef8-… text='查'
③ 续订（lastEventId=2）：收到 20 帧 [delta×19, done]
④ A 收到的：'查不'
   续订收到的：'到订单 SO202611250001 的物流信息，请确认订单号是否正确，或联系人工客服核实。'
   done 帧的最终答复：'查不到订单 SO202611250001 的物流信息，请确认订单号是否正确，或联系人工客服核实。'
   ⇒ ★ 续订接上了（刷新后接着流）
⑤ 库里这轮的消息：
   USER|-|我的订单 SO202611250001 到哪了?
   ASSISTANT|COMPLETED|查不到订单 SO202611250001 的物流信息，请确认订单号是否正确，或联系人工客服核实。
```

★ **「查不」+「到订单…」= 「查不到订单…」** ⇒ 续订与原流**严丝合缝**（不重、不漏、不串）。
★ 库里是 `COMPLETED` + 完整正文（不是半截 ERROR）⇒ 刷新不再丢内容。

### 3.2 并发拒绝 ⇒ 另一个被明确拒（`scripts/verify_single_active_conversation.py`）

```
── 第 1 个请求：1 帧 ['error']
   ⇒ 被拒：{"message":"已有一个会话正在进行中，请等它回复完再发起新的会话"}
── 第 2 个请求：13 帧 [delta×12, done]
   ⇒ 正常完成（完整答复）
③ 结论：正常完成 1 个 / 被拒 1 个
   ⇒ ★ 符合预期：同一用户同时只有一个对话在跑，另一个被明确拒绝（而不是互相打断）
```

★ 前端拿到这条 error 后，会把提示 + **重试按钮**落在**用户发出的那条消息**上（用户截图里的交互）。

### 3.3 ★ 一个自测脚本自己的 bug（顺手记一笔）

加了 `id:` 字段后，SSE 帧的**第一行是 `id:`**（不是 `event:`）
⇒ 我的验证脚本用 `frame.split("\n")[0]` 当帧名 ⇒ 把帧全认成了 `id:1 / id:2 …`
⇒ 「正常完成 0 个」的误判。
⇒ 教训不变：**检查手段错了，结论就会错** —— 这次是「帧名要按 event: 行取，不是第一行」。

---

## 四、测试

- 后端 `ChatTurnRegistryTest` **+6**：只追加的 seq、续订只补漏掉的帧、实时与重放不重复、
  跑完后仍可续订、归属校验、`framesSince`；
- 后端 `ChatStreamControllerTest` **+1**（delta 帧带会话号 + turn 号）；
- 后端全量 **0 失败 0 错误**；
- 前端 `chat.test.ts`：**改写 4 条**（站 40 那几条锁的是「新建/切换要拒绝」的旧语义 ⇒ 按用户新要求放开），
  **新增 4 条**（续订接着流 / 没有进行中的轮次时不打扰 / 并发拒绝给「提示+重试」/ 点重试重新发）；
  ⇒ H5 全绿、`vue-tsc` 通过。

---

## 五、给用户的落地说明

1. **Rebuild + 重启后端**；前端 vite 会热更新（刷新一次页面即可）；
2. 现在的行为：
   - **生成中刷新页面** ⇒ 自动回到那个会话，**接着流式输出**（不用手动刷新第二次）；
   - **另开一个会话发消息**（而另一个还在生成）⇒ 那条消息下方显示「有消息正在生成中，请稍后再试」+ **重试按钮** ⇒ 那一轮结束后点一下即可再发；
   - 同一个会话里连发第二条仍被拦（提示「当前会话正在回复中」）。
