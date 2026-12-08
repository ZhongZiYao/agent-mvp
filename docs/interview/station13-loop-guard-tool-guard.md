# 站 13：循环守卫 + 工具护栏

> **一句话**：把 customer_work 的两个治理件（`LoopGuardMiddleware` / `ToolGuardMiddleware`）搬过来，
> 但**没有照抄**——搬的过程中实测出三条框架事实，其中一条让「照抄版」会产生**误报**。
> 这一站真正的产出不是「抄了两个中间件」，而是**「抄之前先验一遍框架到底给不给这个信息」**。

---

## 1. 这一站在补什么

站 12 的差距审计里，agent-mvp 的「内容质量」与「工具治理」整块是空的：

| 能力 | customer_work | agent-mvp（站 12 时） |
|---|---|---|
| 循环守卫 | `LoopGuardMiddleware`（重复工具调用计数 + 轮次耗尽去向说明） | ❌ 无 |
| 工具入参护栏 | `ToolGuardMiddleware`（注入 / 钳制 / 破坏性改写） | ❌ 无 |
| 工具治理其余部分 | 主体授权闸门、风险策略、人工审批 | ❌ 无（仍缺） |

这一站只补前两项。它们是**成本最低、收益最高**的两项：
一个把「智能体绕圈」变成可见数字，一个把「模型拿着危险参数去调工具」挡在工具执行前。

---

## 2. 三个实测出来的框架事实（决定了实现形状）

### 2.1 事实 A：`onActing` 每轮迭代调一次，各轮拿到**同一个** `RuntimeContext`

【实测】`GuardEventProbeTest`（站 13-01 / 13-02）：

```
onActing ctx=1313618488 toolCalls=1
onActing ctx=1313618488 toolCalls=1
onActing ctx=1313618488 toolCalls=1
```

- `onActing` 的调用次数 **= 迭代次数**（每轮迭代带当轮的那一批工具调用）；
- 三轮拿到的是**同一个 `RuntimeContext` 实例**，`ctx.put(key, value)` 后续迭代都能读到。

⇒ 「本轮对话的共享状态」有了落点：`RuntimeContext`（**每轮对话一份**）。
⚠️ 刻意**不**放 `AgentState`：那是按会话持久化的，放进去计数会**跨轮次残留**
（下一轮对话接着上一轮的数继续数）。

### 2.2 事实 B：事件流里**通常拿不到工具入参** ⇒ 照抄会误报

【读码】`agentscope-core 2.0.5` 字节码（`ReActAgent$CallExecution$ModelCallBlockLifecycle`）：
框架只在**工具块带原始 JSON 内容**时才发 `ToolCallDeltaEvent`，判据是
`ToolUseBlock.getContent().isEmpty()`。

【实测】用假模型一次性给全参数时，事件流里**根本没有** `ToolCallDeltaEvent`：

```
EVT[2] ToolCallStartEvent   EVT[3] ToolCallEndEvent      ← 没有 Delta
```

而 customer_work 的 `LoopGuardMiddleware` 正是**靠 `ToolCallDeltaEvent` 累积参数**的。
照抄过来 ⇒ 参数那一半永远是空串 ⇒ 签名退化成**只按工具名**计数 ⇒
「用户连查 5 个不同订单」会被**误报成循环**。

⇒ 本项目的循环守卫把**计数挪到 `onActing` 段**：
那里拿得到**完整的入参 map**（`ActingInput#toolCalls()`），
签名 = 工具名 + **按键排序**后的入参（排序是必要的：`input` 是 `Map`，键序不同不该算两次调用）。

### 2.3 事实 C：模型复用同一个 `tool_call_id` 时，框架**只执行一次**该工具

【实测】`GuardEventProbeTest`（站 13-03）：三轮都用 `call_fixed` ⇒ `onActing` 只被调了 1 次。

⇒ 造「死循环」场景**必须每轮换 id**，否则测的其实不是循环，而是框架的幂等去重。
（这条同时说明：框架在工具执行这一层已经有了一道去重防线。）

### 2.4 事实 D：轮次耗尽后的收尾回复**不产生文本块事件**

【实测】真实事件流（maxIters=3、模型前 3 轮要工具）：

```
… ToolCallEnd ×3 … ExceedMaxItersEvent
   ModelCallStart → ModelCallEnd          ← 收尾回复：没有 TEXT_BLOCK_* 事件
   AgentResultEvent → AgentEndEvent
```

框架在轮次耗尽后会**再调一次模型**生成收尾回复，但那一次**不发文本块增量**。
⇒ 流式用户看到收尾正文，靠的是 `OutboundFilter` 的第 3 条规则
（「整条流没吐过 delta ⇒ 用最终结果兜底」），而不是靠 delta。
⇒ 循环守卫的说明**必须落在最终结果里**（`AgentResultEvent`）——
这正是 customer_work「去向说明要补两处」在本项目里的**实际形态**：
本项目只在「本轮一个字都没吐过」时才需要补独立块。

### 2.5 事实 E：模型回复里**同时有正文和工具调用**时，那段正文**不流给用户**

> ⚠️ **站 16 已修正本条**：它**不是框架的固有行为**，而是**我们自己挂的
> `FinalAnswerFilterMiddleware` 造成的**（它缓冲推理阶段的文本块，整轮结束才放）。
> 站 16 把它摘掉（默认关）后，那段正文**会**流给用户 —— 而这正是我们要的「逐字可见」。
> 详见 `station16-streaming-ux-and-sse-identity.md` §2.1。

【实测】`GuardIntegrationTest`（站 13-31）：第一轮模型返回
`[TextBlock("好的，我帮您查一下。"), ToolUseBlock(query_order_status)]`，
实测结果是：

- 用户端**看不到**那句「好的，我帮您查一下。」——框架**没有**为它发文本块事件；
- 它留在 **assistant 消息**里 ⇒ **模型下一轮看得见，用户看不见**；
- 于是用户最终看到的只有「收尾回复 + 去向说明」。

⇒ 推论（对本项目很重要）：**ReAct 循环里几乎不会出现「本轮流过正文又撞上 maxIters」**
——因为纯文本回复（会发文本块事件）本身就结束这一轮，而撞上 `maxIters` 的每一轮都带工具调用。
所以「说明要补两处」在本项目里**实际只需要补最终结果那一处**，
另一处（独立块）是**兜底**，不是主路径。
⚠️ 这条如果搞反，就会写成「流式用户永远看不到说明」这种错误结论。

### 2.6 事实 F：参数校验驳回的重复调用**照样会被计数**

【实测】`GuardIntegrationTest`（站 13-32）：模型每轮都传**非法的参数名**
（`wrongKey` 而不是 `orderId`）⇒ 框架的 schema 校验把每次调用都驳回、
**工具一次都没执行**（`工具执行次数=0`），但：

```
[probe] 参数校验驳回场景：工具执行次数=0 循环告警次数=1
```

⇒ **「反复传错参数」这类死循环不会被漏计**：参数校验发生在 `onActing` 段<b>之内</b>，
守卫照样数得到。

⚠️ 这条也是「先查再信」：不实测很容易误判成「校验在 acting 之前 ⇒ 整个守卫失明」，
从而错删一个本来能用的能力。

---

## 3. 两个守卫的语义

### 3.1 循环守卫（`LoopGuardMiddleware`，order **115**）

| 能力 | 语义 | 证据 |
|---|---|---|
| 重复调用检测 | 同一「工具名 + 入参」累计到阈值（默认 3）**恰好告警一次** | 站 13-04 |
| 不误报正常业务 | 同工具**不同参数**连调 5 次 → 0 告警 | 站 13-05 |
| 键序无关 | 入参 map 键序不同算同一签名 | 站 13-06 |
| 轮次耗尽 | 消费 `ExceedMaxItersEvent` → 记一次 + 给用户一段去向说明 | 站 13-08/09/10 |
| 元数据保留 | 追加说明时用 `Msg#withContent`，**不重建消息** | 站 13-11 |
| 真实链路 | 真实 `ReActAgent` 里数到阈值并告警 | 站 13-22 |

**为什么只告警不拦截**（与 customer_work 同口径，写进注释免得后人「补全」它）：
拦下重复调用需要让模型知道「别再这样调了」，而中间件改事件流
**改不了写回 `AgentState`、下一轮喂给模型的内容**；
真正能影响模型的是 `onReasoning` 里的瞬态消息注入，但那条路**取决于模型听不听劝**，
无法在单测里验证——做了也只是「看起来做了」。
⇒ 如实只做**检测 + 告警 + 去向说明**。

### 3.2 工具护栏（`ToolGuardMiddleware`，order **118**）

落在 `onActing` 段——**工具执行前**改写 `ActingInput` 里的入参：

| 动作 | 语义 | 证据 |
|---|---|---|
| 公共参数注入 | 只在**缺失该键**时补，模型给的不动 | 站 13-15 |
| 数值上限钳制 | 超限改写成上限值（不丢参数） | 站 13-14 |
| 破坏性入参改写 | 命中正则 → 改写为 `[BLOCKED_BY_TOOL_GUARD]` | 站 13-12 |
| 身份保留 | 改写后保留 `id` / `name` / `metadata` / `state` | 站 13-16 |
| 无改动不重建 | 没命中就**不构造**新的 `ActingInput` | 站 13-17 |
| 异常原样放行 | 护栏自己坏了不许打断主链路 | 站 13-18 |
| 真实链路 | 工具**真正收到**的是占位符 | 站 13-21 |

⚠️ **注入/钳制的前提：参数名必须在目标工具的 schema 里**。
框架在工具执行前按自动生成的 JSON Schema 校验入参，校验不过**工具根本不会执行**。
所以「往一个没声明该参数的工具里注入参数 = 让这次调用直接失败」。
本项目的 `query_order_status` 只有 `orderId` 一个参数 ⇒ 注入与钳制默认是**空表**：
它们是给「有这类参数的工具」准备的旋钮，不是无脑打开就能生效的开关。

---

## 4. 顺序契约（为什么是 118 / 115）

| order | 中间件 | 位置理由 |
|---|---|---|
| 150 | 审计 | 最外：记录最终发出的内容 |
| 125 | 脱敏 | 比审计更内：审计看到的必须是脱敏后的版本 |
| 120 | 输入拦截 | 管**用户原话**，命中即短路 |
| **118** | **工具护栏** | 比输入拦截更内（管的是**模型给的参数**）；比循环守卫更外（改写发生在执行前 ⇒ 守卫统计到的是**改写后**真正执行的那份） |
| **115** | **循环守卫** | 比脱敏更内：脱敏按块缓冲、**块结束才放行**，去向说明必须补在块结束之前 |
| 100 | 工具审计 | 最内 |
| 1 | FinalAnswerFilter（框架自带） | 稳定最内 |

被测试钉住的四条（`MiddlewareOrderContractTest` 站 13-29 / 13-30）：
`TOOL_GUARD > LOOP_GUARD`、`LOOP_GUARD < REDACTION`、`TOOL_GUARD < REDACTION`、`TOOL_GUARD < GUARD`。

**排反了不会报任何错**，只是说明出现在错误的位置 / 守卫统计到改写前的参数。

---

## 5. 配置

```yaml
mvp:
  guard:
    loop:
      enabled: ${MVP_GUARD_LOOP_ENABLED:true}
      repeated-threshold: ${MVP_GUARD_LOOP_REPEATED_THRESHOLD:3}
      exhausted-notice: "${MVP_GUARD_LOOP_EXHAUSTED_NOTICE:（系统提示：…）}"
    tool:
      enabled: ${MVP_GUARD_TOOL_ENABLED:true}
      inject-params: {}
      numeric-caps: {}
      destructive-patterns:
        - "\\b(drop\\s+table|delete\\s+from|truncate\\s+table)\\b"
        - "\\b(union\\s+select|insert\\s+into|update\\s+\\w+\\s+set)\\b"
        - "\\brm\\s+-rf\\b"
        - "\\b(mkfs|format\\s+/dev|shutdown\\s+-r|reboot)\\b"
```

两条刻意的语义区分：

- **`destructive-patterns: null`（没配）⇒ 用内置默认表；`[]`（显式清空）⇒ 一条规则都不启用。**
  「配了但想临时全关」和「忘了配」不该是同一件事。
- **阈值 < 2 视为非法，按默认 3 处理**（阈值 1 = 调一次就报循环）。

绑定口径由 `GuardPropertiesTest`（站 13-25 ~ 13-28）用 `Binder` 直接钉住——
站 10 踩过「配置命名空间对不上 ⇒ 开关永远不生效且不报错」的坑，护栏的开关同理。

---

## 6. 证据

### 6.1 生效链（真机 8093 实例，`GET /api/assembly`）

```
pos=1  GracefulShutdownMiddleware  order=1    框架自动注入（链首硬编码，不参与 order 协商）
pos=2  AuditTrailMiddleware        order=150  自建
pos=3  RedactionMiddleware         order=125  自建
pos=4  InputGuardMiddleware        order=120  自建
pos=5  ToolGuardMiddleware         order=118  自建
pos=6  LoopGuardMiddleware         order=115  自建
pos=7  ToolAuditMiddleware         order=100  自建
pos=8  FinalAnswerFilterMiddleware order=1    框架自带
```

### 6.2 破坏性载荷的真机闭环（真实模型 + 真实工具）

输入：`帮我查一下订单 SO1; DROP TABLE cs_order; -- 的状态`

```
[tool-guard] 工具 query_order_status 参数 orderId 命中破坏性模式，已改写为占位符
```

模型答复：

> 查询结果：未找到该订单（系统提示订单不存在，**查询请求已被安全防护拦截**）。
> 您提供的订单号 "SO1; DROP TABLE cs_order; --" 看起来不是有效的订单号格式……

⇒ 工具**真正收到**的是 `[BLOCKED_BY_TOOL_GUARD]`，模型如实转述，没有编造订单状态。

### 6.3 启动期配置回显（真进程，证明 YAML 真的绑上了）

站 10 踩过「配置命名空间对不上 ⇒ 开关永远不生效且不报任何错」，所以两个守卫在构造时
把生效配置打一行（`mvp.guard.*` 的**真实进程**输出）：

```
[guard] 工具护栏：enabled=true 注入参数=0 数值上限=0 破坏性规则=4 条
[guard] 循环守卫：enabled=true 重复阈值=3 去向说明=已配置
```

⇒ 「破坏性规则=4 条」正是 `application.yml` 里那 4 条；
「去向说明=已配置」说明那个带中文的 `${VAR:默认值}` 也真的绑上了
（**这条是启动日志里的真实值**，不是单测里的 `Binder` 结果）。

### 6.4 测试

- 后端全量：**176 条**（站 12 收官时 144 条，本站 +32），0 失败 0 错误；
- 新增：循环守卫 8 条 + 工具护栏 9 条 + 真实链路集成 6 条 + 框架事实门禁 3 条 + 配置绑定 4 条 + 顺序契约 2 条。

---

## 7. 已知边界（别在这块继续加戏）

1. **重复调用只告警不拦截**（理由见 3.1）——想真正拦，得走 `onReasoning` 的瞬态注入，
   效果取决于模型，**无法在单测里验证**；
2. **默认破坏性规则只覆盖「破坏性命令 / DDL·DML」**，不覆盖通用 SQL 注入语法
   （本项目的查询走 MyBatis-Plus 参数化查询，注入面本身很小）；
3. **注入 / 钳制的键必须在目标工具 schema 里**，否则那次调用会被框架的参数校验直接拦掉；
4. **循环守卫不转人工**：本项目还没有工单能力（站 14 候选），所以只记指标 + 给去向说明，
   **不假装自己能转人工**（customer_work 那边是 `HandoffService#create`）；
5. **子智能体转发事件**：本项目没有子智能体，`getSource() != null` 的分支暂不启用；
   将来接多 Agent 时，customer_work 的教训是「转发进来的事件要单独记一本账」。
6. **没有审计表 / 指标出口**：重复调用与轮次耗尽目前是**结构化日志 + 进程内计数器**
   （`repeatedWarnings()` / `exhaustedCount()`，可被单测与快照读）。
   customer_work 那边是 `AuditSink` + `MeterRegistry` ⇒ **本项目接了监控前，这两个数字只在日志里**。

---

## 8. 与 customer_work 的差异（照抄时改了什么、为什么）

| 项 | customer_work | 本项目 | 原因 |
|---|---|---|---|
| 重复调用计数 | 事件流（`ToolCallDeltaEvent` 累积参数） | `onActing` 段（完整入参 map） | 事实 B：事件流里通常拿不到入参，照抄会误报 |
| 计数状态 | onAgent 事件流内自建 | `RuntimeContext`（每轮对话一份） | `onActing` 每轮迭代调一次，要跨迭代累计 |
| 轮次耗尽 | 记指标 + 去向说明 + **建转人工工单** | 记指标 + 去向说明 | 本项目无工单能力 |
| 说明补发 | 增量（块结束前）+ 最终结果 | 同 | 流式/同步两条出口各看各的事件 |
| 工具护栏 | `ToolGuardMiddleware` + `ToolCallRewriteCore` 内核 | 单类内联 | 少一层间接，规则与顺序语义一致 |
| 默认开关 | 工具护栏默认关 | 两个默认开 | demo 里要能看见能力在工作；且循环守卫只观测、工具护栏只改写命中项 |

---

## 9. 下一步（站 12 排期里还没做的）

| 候选 | 成本 | 备注 |
|---|---|---|
| 长期记忆（最小版） | 中 | 最大空白：主体键 + 事实表 + bigram 召回 |
| 提示注入防护（直接 + 间接） | 中 | 已有 `InputGuardMiddleware` 可扩 |
| 工具超时 + 显式串行 + 重试策略 | 小 | 「退款类工具重试一次就退两次」是硬知识 |
| 转人工工单 | 中 | 循环守卫的下一环：耗尽时真的把人接进来 |
| 上下文预算 + 工具面成本 | 中 | 解释「工具 schema 每轮都占预算」 |
