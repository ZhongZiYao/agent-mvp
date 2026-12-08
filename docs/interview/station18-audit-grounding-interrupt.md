# 站 18：审计写入方 + 数字接地校验 + 「中途出错」怎么办

> 本站三个任务：
> ① 补上 `cs_audit_log` 的写入方，并验证「正常结束」与「异常中断」两种情况下，
>    **落库审计内容均与用户实际可见的脱敏输出一致**；
> ② 修掉「模型抄错金额」的风险（站 17 实测过模型把工具返回的 `299.00` 抄成 `0.00`）；
> ③ 回答「中途出错后已出网的内容怎么办」：我们现在有没有处理，
>    开源与企业级的做法是什么。

---

## 0. 三条结论（先看这个）

1. **审计表从站 10 建好到站 18，一直没有人写**（实测：`cs_audit_log` 行数 = 0）。
   本站补上了写入方，并且把「审计内容 == 用户所见」做成了**同一份字符串**
   （不是两份各自算出来的东西）—— 真机逐字节比对通过。
2. **模型抄错金额是真的能修的**，但只能在**最终结果**上修（流里的片段来不及修）。
   本站用「工具返回的真值」把答复里的订单金额改回去，
   实测：模型把 5 笔订单全写成 `0.00`，最终答复、落库、审计里全是真值。
3. **「中途出错」这件事，开源共识是「保留半截 + 标记未完成 + 错误走流内事件 + 不盲目重试」**；
   企业级再叠一层「dual-track（流展示 + 规范版入库）+ 幂等键 + 不可篡改审计」。
   本站已落 5 条（其中「不盲目重试」**框架 2.0.5 自己就做了**，实测有 WARN 日志），
   **还差 5 条**（见 §4.6），差的那几条恰好是「没做」比「做错」更危险的地方。

---

## 1. 任务一：`cs_audit_log` 的写入方

### 1.1 为什么写在【控制器】而不是治理中间件

**【读码】** 治理链上有 `AuditTrailMiddleware`（站 3），它能拿到最终答复 ——
但它**覆盖不了「中途断了」这一类**：

- 中途断掉时，框架**不会发**最终结果事件（`AgentResultEvent`）⇒ 中间件根本看不到「答到哪」；
- 只有控制器手里的**累积缓冲**知道用户已经看到了什么。

⇒ 写入点定在**控制器**：审计要回答的问题是「**用户实际看到了什么**」，
而不是「框架内部发生了什么」。

| 出口 | 落点 | 用户实际看到的是 |
|---|---|---|
| 同步 `/api/chat` | `ChatController#chat` | `reply.getTextContent()`（治理链改写后的最终答复） |
| SSE `/api/chat/stream` 正常收尾 | `ChatStreamController#sendDone` | 权威终稿（见 §3.3） |
| SSE `/api/chat/stream` 中途出错 | `ChatStreamController#sendError` | 逐片累积的那半截 |
| SSE 客户端主动断开 | `ChatStreamController#send`（写失败分支） | 同上 |

### 1.2 形状：SPI + 两个实现 + 按「有没有数据库」选

**【读码】** 照 customer_work 的 `AuditSink` 形状（接口 + 两个实现 + 选型）：

```
service/audit/AuditSink.java        ← SPI（record(userId, sessionId, action, detail)）
service/audit/JdbcAuditSink.java    ← 落 cs_audit_log
service/audit/LoggingAuditSink.java ← 无数据库时退化成日志
config/AuditConfig.java             ← 选型
dao/entity/AuditLogDO.java          ← PO
dao/mapper/AuditLogMapper.java      ← Mapper
```

**⚠️ 选型口径不是「Mapper 在不在」，而是「数据库开不开」**：

- `@MapperScan("com.example.mvp.dao.mapper")` 是**无条件**声明的 ⇒ Mapper Bean 一直都在；
- 真正决定「有没有库」的是本项目自己的开关 `mvp.datasource.enabled`。

⇒ `AuditConfig` 用 `@Value("${mvp.datasource.enabled:false}")` + `ObjectProvider<AuditLogMapper>`：
**没有数据源时退化成日志，不启动失败**（站 7 记过的坑）。

### 1.3 ⚠️ 写入必须带着身份上下文

**【读码】** `cs_audit_log` 有 `user_id` 列，而 DAO 层的 `UserScopeLineHandler`
（挂在 `TenantLineInnerInterceptor` 上）在 INSERT 时**自动补** `user_id = <当前身份>`。
应用**不显式写**这一列（显式写会与拦截器的值打架）。

⇒ 没有身份上下文时拦截器是 **fail-closed** 的（抛异常），
所以写入方用 `CurrentUserContext.callWith(userId, …)` 把身份「带着」写。

**【实测】这一步不是装饰** —— 真机跑起来时正好撞上：

```
WARN [sse] 落库失败 sessionId=…: 当前线程没有用户身份上下文
```

SSE 的回调跑在 `boundedElastic` worker 线程上，**ThreadLocal 不跟过去** ⇒
`cs_message` 的助手行写得进去（它显式带 `user_id`），
但 `cs_session` 的 touch 更新直接失败（它靠拦截器补 `user_id`）。

⇒ **修法**：SSE 路径的落库与审计都包在 `CurrentUserContext.callWith(lease.userId(), …)` 里。
审计之所以没被这条坑到，是因为 `JdbcAuditSink` 自己就带了身份 —— **写对了。**

### 1.4 ⚠️ 落库与审计必须是【两个 try】

草稿第一版把两者写在**同一个 try** 里 ⇒ 消息落库失败会把审计一起吃掉。
**审计是合规留痕，比消息体更重要** ⇒ 分开：

- 落库失败 → 只记日志，不影响审计；
- 审计失败 → 只记日志，**不许打断对话**（用户已经拿到答复了，不能因为留痕失败而让他看到错误）。

### 1.5 ⚠️ 客户端主动断开也要留痕

**【实测】** 这是站 17 漏掉的一条路径：`send()` 捕获 `IOException`（客户端断开）时，
只记了一行 debug 就把 `finished` 置位 ⇒ **既没落库、也没审计**，
而这恰恰是「已出网但没答完」最典型的一种。

⇒ 现在 `send()` 的失败分支会走同一套「落库 + 审计」，动作标 `CHAT_REPLY_INTERRUPTED`。

---

## 2. 任务一验收：真机逐字节比对

### 2.1 验收形态

**⚠️ 模型端当时是 429**（实测：`api.minimaxi.com` 返回
`429 rate_limit_error 已达到 Token Plan 用量上限 (2056)`；key 有效 —— 用错模型名会返回 404，
key 无效会返回 401，429 说明是**额度**问题不是 key 问题）。

⇒ 本站起了一个**本地假模型服务**（`scripts/fake-model-server.py`，OpenAI 兼容流式），
把应用的 `mvp.model.base-url` 指过去。这样：**不烧 token、还能精确制造**
「模型抄错金额」「上游吐一半就掐断」两种场景。

**复现顺序**（配置是运行时生成的，不进仓库）：
`scripts/probe-audit.py` 会按**当前用户的演示订单**生成 `scripts/fake-model.json`
（已 gitignore），假模型服务每次请求都重读它；
配置缺失时服务会退回空配置（不会崩，但也没有订单可查）。

三个场景（`scripts/probe-audit.py`）：

| 场景 | 制造方式 | 用户实际看到 |
|---|---|---|
| A 正常收尾 | 假模型第一轮调 `list_my_orders`，第二轮**故意把金额写成 0.00** | 完整答复（终稿里金额已修正） |
| B 上游半截断流 | 假模型把响应体截断（JSON 残缺） | 空（框架「正常收尾」出一个空答复） |
| C 上游吐一半就掐断 | chunked 吐一半正文后直接 RST 断链 | 那半截（85 字符） |

### 2.2 场景 A：正常收尾 —— 4 条 PASS

```
用户看到的(delta 累积) = '您有 5 笔订单：\n- SO202612084A486901：已完成，0.00 元，显示器支架\n…'
done 帧终稿            = '您有 5 笔订单：\n- SO202612084A486901：已完成，128.00 元，显示器支架\n…'

cs_audit_log : action=CHAT_REPLY  detail='…128.00 元…89.50 元…299.00 元…59.90 元…45.00 元…'
cs_message   : finish_reason=COMPLETED  content='…128.00 元…89.50 元…299.00 元…59.90 元…45.00 元…'

  PASS : delta 累积 != done 终稿（金额修正发生在终稿上）
  PASS : done 终稿 == 审计 detail
  PASS : done 终稿 == 消息表 content
  PASS : 金额已修正为真值
```

⇒ **用户最终看到的 == 落库的 == 审计记录的**（同一份字符串，逐字节一致）。

### 2.3 场景 B：上游半截断流 —— 「空终稿」也得能识别

**【实测】** 这一场景暴露了一个**真缺陷**：

上游半截断流时，OpenAI 兼容客户端只打一行
`Failed to parse SSE data - JSON error` 就把流当结束，
框架于是「**正常收尾**」出一个**空答复** ⇒
审计记成 `CHAT_REPLY`、消息表记成 `COMPLETED` ⇒
**合规复盘时完全看不出「这轮没答完」**（看起来像「用户问完我们答了空」）。

⇒ **规则：正常收尾必须有内容。空终稿一律记成「没答完」**：

- 落库 `finish_reason = ERROR`；
- 审计动作 `CHAT_REPLY_INTERRUPTED`；
- 前端额外收到一个 error 帧（「服务暂时不可用，请稍后重试」）——
  不然气泡是空的，用户什么都看不到。

实测结果：

```
cs_audit_log : action=CHAT_REPLY_INTERRUPTED  len=0
cs_message   : finish_reason=ERROR  content=''
error 帧     : {'message': '服务暂时不可用，请稍后重试'}
```

### 2.4 场景 C：上游吐一半就掐断 —— 用户看到的半截，逐字节落库 + 审计

```
用户收到            = '您有 5 笔订单：\n- SO20261208774DA601：已完成，0.00 元，显示器支架\n- SO20261208774DA602：已完成，0.00 元，显示器'   （85 字符）
cs_audit_log        : action=CHAT_REPLY_INTERRUPTED  len=85  detail=同上
cs_message          : finish_reason=ERROR  content=同上

  PASS : 用户已见的那半截 == 审计 detail（逐字节）
  PASS : 中断的动作标成 CHAT_REPLY_INTERRUPTED
```

⇒ **中断场景下三者同样逐字节一致**。

**⚠️ 一处要说清的边界**：浏览器气泡在中断时会在正文末尾**由前端追加**
`[流式错误] 服务暂时不可用，请稍后重试` —— 那是**前端自己的装饰**，不是服务端发的那份正文。
⇒ 审计/消息表记的是**服务端发出的那份正文**（85 字符）；
而气泡全文 = `detail` + 一句**固定文案**，**可由 (detail, action) 完整还原**。
（这条边界在 §4.1 的表下面再列一次，因为它正是「用户所见 = 落库 = 审计」这句话的精确边界。）

**⚠️ 但有一条要如实说**：这半截里的金额是 **0.00（错的）** ——
因为接地修正只作用在**最终结果**上，而这一轮**没有最终结果**。
⇒ **「用户看到的半截」可能是错的**，这是流式的固有性质（见 §3.5）。

### 2.5 浏览器侧最后一米（真实用户看到的那块屏幕）

**【实测】** 起前端 dev server（5180 → 8094 假模型后端），浏览器登录后发「我的订单有哪些」：

```
您有 5 笔订单：
SO20261208914E2501：已完成，128.00 元，显示器支架
SO20261208914E2502：已完成，89.50 元，显示器支架
SO20261208914E2503：已完成，299.00 元，显示器支架
SO20261208914E2504：已完成，59.90 元，显示器支架
SO20261208914E2505：已完成，45.00 元，显示器支架
```

⇒ **模型在流里写的是 `0.00`，气泡里显示的是真值** ——
done 帧的权威终稿覆盖了气泡（前端 `chat.ts` 的 done 分支）。

同一轮的三处落库（`session_id = u-fb2029f6c5914e25-f7b5bbfb`）：

| 位置 | 内容 | 长度 |
|---|---|---|
| 浏览器气泡 | 见上（5 笔，金额全是真值） | 206 |
| `cs_audit_log.detail`（action=CHAT_REPLY） | 与气泡同文 | **206** |
| `cs_message.content`（ASSISTANT / COMPLETED） | 与气泡同文 | **206** |

⇒ **用户所见 = 落库 = 审计，同一份 206 字符。**

---

## 3. 任务二：模型抄错金额（grounding check）

### 3.1 现象（站 17 实测）

```
- SO2026120888471A03：已完成，0.00 元，显示器支架
```

库里真值是 **299.00**（`psql` 实查）⇒ **工具返回的是对的，是模型把数字抄错了**
（典型的 token 复制失误）。

**这意味着**：把关键数值交给模型「排版」本身就是风险。
业界对这一层的做法叫 **grounding check**：
「检查答复里的每个数字/日期/ID 是否能在同一条 trace 的工具输出里找到」——
对 agent 来说参考值本来就在 trace 里（工具输出），这是**最便宜的一层校验**（纯匹配，零模型调用）。

### 3.2 本站的口径（刻意做窄）

`FactGroundingMiddleware`（order **124**，比脱敏 125 更内 ⇒ 出站时**先修正、后脱敏**）：

1. **只校验「订单号 → 订单金额」这一对** —— 有真值可比的字段；
2. **只改「模型抄错的订单金额」** → 换成工具返回的真值；
3. **任何拿不准的情况一律不动**（fail-safe：宁可放过，不可改坏）。

三条「宁可放过」的纪律：

| 纪律 | 为什么 | 依据 |
|---|---|---|
| **只信订单类工具**（`query_order_status` / `list_my_orders`） | 退款工具返回的是「**退款金额**」，拿它当真值会把答复改错 | 【读码】`RefundTools#describe` |
| **退款金额不参与校验** | 同一行里金额前有「退款」二字 ⇒ 那笔不是订单金额 | 【读码】同上 |
| **没有真值就不改** | 工具没被调用过 / 订单号对不上 ⇒ 原样放行 | — |

### 3.3 ⚠️ 两个实现坑（草稿第一版就踩了）

**坑 1：工具结果是【流式】吐出来的，必须先累积再匹配。**
工具结果以 `ToolResultTextDeltaEvent` 逐片到达，一条输出可能被切成好几片。
逐片匹配的话，「订单号」与「金额」分属两片就**永远配不上** ⇒ 真值学不到 ⇒
**校验静默失效，且不报任何错**。
⇒ 现在按工具名累积整段输出再匹配（`TurnFacts#learn`）。

**坑 2：订单号不一定全是数字。**
站 17 那次抄错的单号是 `SO2026120888471A03` —— **尾段含字母**（播种器用 userId 尾段拼单号）。
只认 `SO\d+` 的写法会**根本匹配不上**，校验同样静默失效。
⇒ 口径与 `ToolParamValidator.ORDER_NO` 对齐：`SO[0-9A-Z]{12,20}`。

### 3.4 为什么只修【最终结果】，不修流里的每一片

要在一片流里判断「订单号 + 金额」这对模式，得把窗口开到 40+ 字符（首字延迟明显变长）；
而最终结果是**一整段**，可以一次算清。

代价：**流式过程中可能短暂闪过一个错数字**，结束时被修正。
这正是业界说的 **dual-track（双轨）**：「流给用户看，落库/审计的是校验过的规范版本」。

⇒ 出口侧统一为：**done 帧带权威终稿**，前端用它覆盖气泡 ⇒
「用户最终看到的 == 落库的 == 审计记录的」是**同一份字符串**。

**【实测】** 场景 A 里 delta 累积是 `0.00`，done 终稿是 `128.00 / 89.50 / 299.00 / 59.90 / 45.00`；
前端 `chat.ts` 的 done 分支改成**用终稿覆盖气泡**（此前是「只用流里累积的内容，不覆盖」）。

### 3.5 ⚠️ 已知局限（如实记录）

1. **只认「订单号在前、金额在后」且金额带两位小数**的形状；
   「售价 0.00 元」这种没有「金额」标签的写法不会被改（宁可放过）。
2. **中断的那一轮没有最终结果 ⇒ 不做修正** ⇒ 落库与审计里可能留着抄错的金额（场景 C 实测）。
3. **流式过程中会短暂闪过错数字**（dual-track 的代价）。
4. **只覆盖订单金额**：日期、件数、百分比、物流单号都不校验（没有可比的真值）。

---

## 4. 任务三：「中途出错，已出网的内容怎么办」

### 4.1 我们现在做了什么（逐条）

| # | 做法 | 状态 | 依据 |
|---|---|---|---|
| 1 | **保留半截，不清空**：用户已经看到的内容留在气泡里 | ✅ 站 17 | 前端 `chat.ts` 失败分支 |
| 2 | **半截照样落库**，并标 `finish_reason=ERROR` | ✅ 站 17 | `cs_message.finish_reason` |
| 3 | **半截照样审计**，动作 `CHAT_REPLY_INTERRUPTED` | ✅ **站 18 新增** | `cs_audit_log.action` |
| 4 | **错误走流内事件**（error 帧），HTTP 状态码保持 200 | ✅ 站 17 / 站 18 修 | 见下 |
| 5 | **对用户只给一句话**，技术细节只进日志 | ✅ 站 17 / 站 18 扩 | `userFacingMessage` |
| 6 | **不盲目重试**已经出网的流 | ✅ **框架 2.0.5 自己就做了**（实测有 WARN 日志） | 见 §4.3 |
| 7 | **客户端断开也留痕** | ✅ 站 18 新增 | §1.5 |
| 8 | **空终稿识别为「没答完」** | ✅ 站 18 新增 | §2.3 |
| 9 | **错误时不写响应体**（避免「响应已提交还试图写 body」） | ✅ 站 18 新增 | 见下 |

> **⚠️ 「用户所见 = 落库 = 审计」的精确边界**
> 审计与消息表记的是**服务端发出的那份正文**（脱敏后、金额修正后）。
> 浏览器气泡在**正常收尾**时与它**逐字节相同**；
> 在**中断**时，气泡末尾会多一句**前端追加**的 `[流式错误] …`（固定文案）
> —— 它是 UI 装饰，不是服务端内容，但**可由 (detail, action) 还原**。
> 「用户实际看到什么」这个问题，答案分两层：**服务端发出去的**（落库、审计）
> 与 **UI 额外贴上去的**（前端装饰）。本站刻意只把前者落库。

### 4.2 ⚠️ 两个实测出来的坑（都是站 17 留下的）

**坑 A：`completeWithError` 会让 MVC 层试图再写一次响应体。**

**【实测 8093】** 模型 429 时日志里刷出：

```
ERROR GlobalExceptionHandler : [unexpected] No converter for [class java.util.LinkedHashMap]
       with preset Content-Type 'text/event-stream'
```

原因：错误**已经在流内报过了**（error 帧），HTTP 响应早已是 200 且已提交，
再让 MVC 的异步错误分发去渲染响应体 ⇒ 只能得到这种「响应已提交还试图写 body」的噪声。

⇒ 改成 `emitter.complete()`（正常收尾）。**这正是业界那条共识**：
**HTTP 200 之后不能靠状态码报错，错误必须走流内事件。**

**坑 B：框架的重试耗尽异常，消息里看不出是技术细节。**

`RetryExhaustedException.getMessage()` 只有一句 `Retries exhausted: 4/4` ——
没有 HTTP 状态码、没有 JSON、没有异常类名 ⇒ 站 17 的收敛规则漏掉了它，
原样甩给了用户。⇒ 收敛规则补上这个标记 + 异常类名前缀（`io.agentscope.*`）。

### 4.3 ✅「不盲目重试」——框架 2.0.5 自己就做了（实测）

**原先我以为这是个缺口，实测发现不是。**

**【实测】** 场景 C（上游吐一半正文就掐断）时，框架打出这样一行：

```
WARN io.agentscope.core.model.ModelUtils : Skipping retry of retryable error because
visible content was already emitted (retrying would duplicate it): model=…,
error=HTTP transport error during streaming: SSE/NDJSON stream failed: java.io.IOException: closed
```

⇒ **框架检测到「已经有可见内容出网」⇒ 跳过重试**，
理由与业界共识一字不差（「重试会重复内容」）。
所以用户只收到**一份**半截（85 字符），落库与审计也是那一份（实测逐字节一致）。

**【实测】** 反过来，**还没有内容出网**时框架**是会重试**的：
模型 429 时连打四遍 `Retrying model request (attempt 1/4 … 4/4)`，
最后以 `Retries exhausted: 4/4` 收场 ⇒ 这正是业界那条规则的另一半
（「零内容出网的失败可以在重试预算内重试」）。

⇒ **结论：这一条不用我们自己实现**（AgentScope 2.0.5 的 `ModelUtils` 已有这个判断）。
本站要做的是**它做完之后的那半步**：这一轮就此失败 ⇒
「这轮没答完」必须**在数据上可见**（半截落库 + `CHAT_REPLY_INTERRUPTED` + 错误帧），
且**用户要知道发生了什么**（错误文案收敛成一句话）。

**⚠️ 剩下的真缺口**：框架选择「不重试」是对的，但这一轮就**到此为止** ——
用户看到的是半截 + 一句「稍后重试」，**没有续写**。
Anthropic 文档的做法是「把已收到的半截连同『请继续』一起再发一次」
（§4.4 共识七）—— 本站**没做**，见 §4.6。

### 4.4 开源与业界共识（调研，2026-12）

> 下面每条都给了出处；**共识程度**用「多来源一致 / 单来源」标注。

**共识一：保留半截，但标成「未完成」。**
- WSO2《Streaming LLM responses: Patterns and pitfalls》：
  「**Show partial output as incomplete.**」「只信任 HTTP 状态码来判断流的开始；
  之后要看流里的 error 事件与各家的结束信号。」<https://wso2.com/api-platform/learn/llm-streaming-responses>
- Walter Pinem《Streaming LLM Responses Properly》：
  「**Keep the text received so far**」，并给出一个具体坑：
  Anthropic SDK 在流中途失败时抛的是 `APIStatusError(status_code=200)`，
  `except anthropic.OverloadedError` **接不住**。<https://walterpinem.com/?p=1252>
- OpenHelm：「**if streaming stops mid-response, save what you have and offer retry**」
  <https://openhelm.ai/blog/streaming-llm-responses-real-time-ux>

**共识二：机器消费的部分必须丢弃（partial JSON 不可用）。**
- 「**Partial JSON isn't valid JSON.** Either stream as raw text and parse at the end,
  or use function calling where the complete result arrives atomically.」
  （OpenHelm 同上）
- 「A2. Invoking tools on partial argument JSON. Causes invocations with malformed
  or missing parameters.」（Clawpedia 流式参考，列成了 Anti-Pattern）

**共识三：错误要走【流内事件】，HTTP 200 之后不能靠状态码。**
- Ably《Why Vercel AI SDK stream errors fail silently in production》：
  「**streamText sends the HTTP 200 … the HTTP status code is no longer available
  as an error channel**」「mid-stream errors are embedded in the stream protocol as
  typed events, **not thrown exceptions**」<https://ably.com/topic/ai-stack/vercel-ai-sdk-stream-error-handling>
- API429（Gemini/OpenAI 兼容 SSE 文档）：
  「Once an HTTP 200 OK header and the first `data:` chunk flush to the caller,
  an upstream rate-limit event, socket drop, or token cutoff **can no longer be
  communicated as a clean HTTP status code**」<https://api429.com/en/blog/gemini-streaming-responses-gateway-429-2026>
- WSO2 同上。

**共识四：不要盲目重试部分流。**
- API429：「**Once partial tokens have been rendered to the user, silently firing a
  full retry duplicates the beginning of the response**, confuses the UI, and spends
  input and output tokens twice. Only auto-retry pre-stream failures (HTTP 429/503
  before tokens arrive) or zero-delta drops within your retry budget.」
- Clawpedia 列成 Anti-Pattern：「A3. Auto-retry on every disconnect without
  classifying. Burns tokens and quota.」

**共识五：区分「流前失败」与「流中失败」两种恢复动作。**
- API429 给了一张状态表：
  - 预流拒绝（HTTP 429/503，**零 chunk**）⇒ **可**在重试预算内重试；
  - 空流 / 只有心跳后断开（HTTP 200 但**零内容 delta**）⇒ 可**一次**有界重试；
  - **已经有可见输出** ⇒ **不自动重试**，走「保留半截 + 标记未完成」。

**共识六：SDK 层给的是「区分开的两类回调」。**
- Vercel AI SDK：`onFinish`（完成，含错误结束原因）**不会**在 abort 时触发；
  abort 要用 `onAbort`，回调里能拿到**中止前已生成的完整文本**
  ⇒ 用它做「保存半截」。<https://www.alixixi.com/wz/362243.html>
- Vercel 官方排查文档（Ably 转述）：`onFinish` 不在 abort 时触发；
  `onError` 才是流内错误的入口。

**共识七：断流后要「续写」的话，得显式要求模型继续。**
- Anthropic 文档的做法：「send a new request whose user message carries the
  **partial reply** and an instruction to **continue**」。
  （本项目没做，见 §4.6。）

> **⚠️ 面试用的一手出处**（上面这些共识来自二手博客；被追问「出处」时给一手文档）：
> - WHATWG Server-Sent Events 规范（流协议本体：事件格式、结束标记、重连语义）
>   <https://html.spec.whatwg.org/multipage/server-sent-events.html>
> - Vercel AI SDK 排障文档（`onError` / `onAbort` / `onFinish` 三者的分工）
>   <https://ai-sdk.dev/docs/troubleshooting/stream-text-not-working>
> - Anthropic Claude 流式文档（流内事件与断流后的「续写」做法）
>   <https://docs.claude.com/en/docs/build-with-claude/streaming>
> - AWS Powertools for Lambda（Java）幂等工具（幂等键怎么推、状态存哪）
>   <https://docs.powertools.aws.dev/lambda/java/latest/utilities/idempotency/>
>
> ⚠️ 上面四个链接是**实测可达**（HEAD 200，2026-12-08）；
> 而各条共识的**具体表述**来自二手文章，引用时要说清是「社区共识」而不是「标准规定」。

### 4.5 企业级做法（调研，2026-12）

**企业级 = 开源共识 + 下面这几条「合规/可运维」的附加层。**

1. **dual-track：流展示一份 + 规范版入库一份（带 partial / unverified 标记）**。
   —— 这正是本站 §3.4 采用的做法（流给用户看，落库/审计是校验过的版本）。

2. **审计要能重建决策链，而不只是「输入 → 输出」。**
   - BTE Analytics：合规审计链要记 **五个维度**：
     **identity（谁/哪个 agent/哪个 key）、intent（原始请求）、plan（工具选择与参数）、
     execution evidence（时间戳、请求响应、事务 id）、outcome（最终状态与副作用）**。
     并强调：**「只记最终 allow/deny 的日志是不完整的」**。
     <https://bteanalytics.co/knowledge/what_are_the_best_practices_for_agentic_ai_audit_trails_in_enterprise_environments.php>
   - AI App Lab：**要记七类**（模型与版本、输入含系统提示与检索上下文、输出、用户身份、
     人工审批、访问的数据源、错误），并强调
     「**只记用户问题而忽略检索上下文，是最常见的缺口**」，
     且要用**追加写 + 哈希链**做防篡改。<https://app-lab.ai/blog/ai-agent-audit-trail>
   - Trussed AI（按 NIST SP 800-53 AU-3 展开）：每条记录要有
     **actor identity + timestamp + resource + policy rule evaluated + outcome**，
     且**人工 override 要与自动决策记在同一条流里**。<https://trussed.ai/resources/how-to-audit-ai-agent-guardrail-logs-for-completeness>
   - Elementum AI 提醒的那条更刺人：
     「**trace 可以显示 200 OK，而输出是错的**」——
     传统 APM 会把这种全报成成功。<https://www.elementum.ai/blog/ai-agent-monitoring-audit-logs-compliance>

3. **审计要不可篡改**：追加写 + 对象锁 + 哈希链（每条记录带上一条的哈希）。

4. **幂等键**：工具会重试、会重复调用 ⇒ 写操作必须幂等。
   AWS re:Post（Bedrock Agents 工具）：幂等键应当由**入参**推导，
   而不是每次调用一个 UUID。<https://www.repost.aws/questions/QUfEIzXU90SzmEFwuCvWy6vA/best-practices-for-idempotency-in-lambda-tools-for-amazon-bedrock-agents>

5. **超时与「静默卡死」**：连接超时**与**空闲超时（chunk 之间的间隔）要分开设；
   没有空闲超时的流会一直占资源。

6. **服务端别在客户端断开后继续烧钱**：把取消信号一路传到模型调用。

### 4.6 本站与「企业级」的差距（下一站清单）

| 缺口 | 现状 | 后果 | 该怎么补 |
|---|---|---|---|
| **断流后不续写** | 框架跳过重试后，这一轮就结束（用户看到半截 + 一句提示） | 长回答被打断后要从头再来 | 按 Anthropic 的做法：把半截 + 「请继续」再发一次；配合幂等键防重复 |
| **审计维度太窄** | 只记 `user_id / session_id / action / detail` | 复盘时重建不了决策链（工具调用、参数、策略判定都没有） | 按 BTE 的五维度扩字段：`trace_id`、工具调用与参数、命中的策略、人工 override |
| **审计不可篡改** | 普通表行，可 UPDATE/DELETE | 合规场景不够 | 追加写 + 哈希链（每行带上一行的哈希）或对象锁 |
| **半截没有「未完成」的显式标记** | 靠 `action` 字段区分（可查，但不是一个字段） | 消费方要自己判断 | 在 `detail` 之外加一个 `status`/`partial` 字段 |
| **审计写失败只打日志** | 失败即丢 | 静默丢留痕 | 失败要计数 + 告警（合规场景不能静默） |

---

## 5. 本站的改动清单

**新增**
- `service/audit/{AuditSink,JdbcAuditSink,LoggingAuditSink}.java`
- `config/AuditConfig.java`
- `dao/entity/AuditLogDO.java`、`dao/mapper/AuditLogMapper.java`
- `agent/middleware/FactGroundingMiddleware.java`
- 测试：`service/audit/AuditSinkTest.java`（7）、
  `controller/AuditConsistencyTest.java`（6）、
  `agent/middleware/FactGroundingMiddlewareTest.java`（9）
- 工具：`scripts/fake-model-server.py`、`scripts/probe-audit.py`（本地假模型 + 真机验收脚本）

**改**
- `controller/ChatController.java`：审计写入、落库/审计分两个 try、空终稿判为未答完
- `controller/ChatStreamController.java`：权威终稿、审计写入、客户端断开也留痕、
  `completeWithError` → `complete()`、落库带身份、`StringBuffer`（并发读安全）
- `agent/MvpGovernanceAssembler.java`：挂载接地校验（唯一装配入口）
- `agent/MvpMiddlewareOrders.java`：新增 `FACT_GROUNDING = 124`
- `mvp-web/src/store/chat.ts`：done 帧的权威终稿覆盖气泡

---

## 6. 验收数字

| 项 | 数 |
|---|---|
| 后端测试 | **233 条全绿**（站 17 是 209 ⇒ 本站 +24） |
| 前端测试 | **54 条全绿**（站 17 是 52 ⇒ 本站 +2） |
| 真机场景 | A/B/C 三场景全绿，逐字节比对通过 |
| 浏览器侧 | 气泡显示修正后的金额（128.00 等），与落库/审计同文 206 字符 |
| 审计表写入 | `cs_audit_log` 从 0 行变成有行（`user_id` 由拦截器自动补上） |

---

## 7. 边界与后续

- **模型额度**：验收时 MiniMax 是 **429 Token Plan 上限**，真机验收改用本地假模型；
  真实模型的端到端（站 17 那一套）需要额度恢复后补跑。
- **RAG 路线**仍未拍板（迁移 ragent 的 5 个类 vs AgentScope 2.0.5 原生 RAG）。
- **数字接地只覆盖订单金额**，日期/件数/百分比还没有真值可比。
- **续写（continue）**、**幂等键**、**审计五维度**、**哈希链**都还没做（§4.6）。
