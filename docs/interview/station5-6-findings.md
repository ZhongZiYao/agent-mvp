# 站 5 / 站 6 实测结论（可带走的证据）

> **这份文档是「面试时能拿出来讲的东西」。**
> 完整版边界清单（1508 行）在 `docs/learning/agentscope-java-boundary-checklist.md` ——
> 那个目录被 `.gitignore` 刻意排除（"学习文档本地自用，一律不推仓库"），
> **所以这里抽出站 5 / 站 6 的结论入库**，保证证据能随仓库走。
>
> 采集日期：2026-12-07
> 方法：**每条结论都有可复现命令或真机记录**，不是结论陈述。

---

## 一、站 5：会话状态持久化

### 1.1 框架给什么（javap 反编译实测，非文档转述）

| 实现 | `supportsVersioning()` | 依据 |
|---|---|---|
| `AgentStateStore` 接口 default | false | 接口上的 default 方法 |
| `InMemoryAgentStateStore`（core） | **true** | javap 实测 |
| `RedisAgentStateStore`（扩展件） | **true** | javap 反编译：方法体是 `iconst_1; ireturn` —— **硬编码无条件 true** |

`RedisAgentStateStore` 的版本化是**真 CAS**，不是打标记：

```java
public long saveIfVersion(String userId, String sessionId, String key, State state, long expectedVersion);
public <T extends State> VersionedState<T> getVersioned(String userId, String sessionId, String key, Class<T>);
```

底层用 **Lua 脚本**做原子比较-写入（`RedisStateVersionSupport.SAVE_SCRIPT`）。

> **结论：不需要自己写 Redis 持久化。** 框架扩展件把三客户端（jedis / lettuce / redisson）、
> 键布局版本（V0 / V1）、版本 CAS 全写好了。
> **本项目写的是「选型 + 装配」，不是持久化本身。**

### 1.2 真机验证（8 项断言全过）

```bash
docker run -d --name agent-mvp-redis -p 6379:6379 redis:7.4-alpine --appendonly yes
mvn -B clean compile
mvn -B dependency:build-classpath -Dmdep.outputFile=target/cp-run.txt -Dmdep.includeScope=runtime
java -cp "target/classes;$(cat target/cp-run.txt)" com.example.mvp.verify.RedisRealCheck
```

```
[PASS] supportsVersioning() 为 true
[PASS] 写入后能读回
[PASS] 另一个实例能读到（证明真的落盘，不是内存假象）
[PASS] 读到的版本号 > 0（框架真在做版本化）
[PASS] 用正确版本 CAS 写入成功
[PASS] 用过期版本 CAS 被拒绝（返回 -1）
[PASS] 被拒绝的写入没有覆盖原值
[PASS] 能列出该用户下的会话
```

真机还验证了两件事：

- Redis 里真实落盘的键布局：`agent-mvpdemo/<session>:agent_state`（状态）、
  `:agent_state:ver`（版本号）、`:_keys`（索引）。
- **多轮对话记忆跨请求生效**：
  第 1 轮问「订单 SO202611250001 到哪了」→ 第 2 轮问「我刚才问的是哪个订单？」，
  模型正确回忆出订单号。

### 1.3 切到 Redis 后才暴露的两个约束

**约束 1：`State` 必须能被 Jackson 双向往返。**
`RedisAgentStateStore` 用 `JacksonJsonCodec` 把 State 序列化成 JSON 落盘：

| 缺什么 | 报错 |
|---|---|
| public getter | `InvalidDefinitionException: No serializer found ... no properties discovered` |
| 无参构造器 | `MismatchedInputException: cannot deserialize from Object value` |

> ⚠️ **这两个约束在 `InMemoryAgentStateStore` 上完全不会暴露**（它直接存对象引用）。
> **「换实现后行为一致」这句话是有代价的** —— 这是本轮唯一一处「换实现改变了约束」的地方。

**约束 2：显式 Bean 会悄悄顶掉自动配置。**
本工程显式注册了 Jackson 2 的 `ObjectMapper`，而 Boot 4 的自动配置产出的是 Jackson 3 的
`JsonMapper`（`@ConditionalOnMissingBean` ⇒ 本类一旦存在就覆盖它）。
**类型写错时应用照样启动，只是运行期行为诡异。**

### 1.4 真机启动抓到的 Bean 冲突

自建的 `InMemoryAgentStateStore` 原本带 `@Component` ⇒ **无条件注册**；
后来加「按 profile 选实现」的选型层，那个层也产出一个 `AgentStateStore`
⇒ **两个候选，启动直接失败**：

```
No qualifying bean of type 'AgentStateStore' available:
expected single matching bean but found 2: inMemoryAgentStateStore, redisStateStore
```

**修法**：去掉 `@Component`，由选型层统一创建。
**「谁创建哪个实现」只由选型层决定，不允许类自己偷偷注册** ——
站 3「治理装配唯一入口」那条纪律在状态存储侧的对应物。

### 1.5 框架里那些标了 `forRemoval` 的类怎么绕开

| 废弃类 | 绕开方式 |
|---|---|
| `memory.LongTermMemory` | 同包的 `Memory` / `LongTermMemoryMode` / `LongTermMemoryTools` / `AgentStateMemoryView` / `InMemoryMemory` / `StateBackedMemory` / `StaticLongTermMemoryHook` 都可用 |
| `rag.Knowledge` | `rag.KnowledgeRetrievalTools` + `rag.model.Document` + `rag.model.RetrieveConfig`；`RAGMode` 有 `GENERIC`（框架自动检索注入）/ `AGENTIC`（模型自己调检索工具）/ `NONE`，**走 `AGENTIC` 就不依赖废弃类** |

> `javap -v` 实测确认：`rag.Knowledge` / `memory.LongTermMemory` / `hook.Hook`
> 在 **2.0.5 里仍然全部标着 `@Deprecated` + `forRemoval=true`，一个都没撤**。

---

## 二、站 6：流式出口（SSE）

### 2.1 框架只给「事件」，不给「出口」

`event` 包给的是一整套事件（文本增量、思考增量、工具调用、工具结果、最终结果、子智能体事件……）。
**哪些该给用户看，是我们决定的。**

### 2.2 ★ 一个「能力只接在一条路上」的实例（本轮自己抓到的）

站 6 开工前全量搜索发现：**`OutboundFilter` 只被 `OutboundFilterTest` 调用，
没有任何生产出口用它。**

站 3 写它的时候是当「纯函数」写的，站 4 真接前端时走的是另一套逻辑。
**这与 customer_work 反复踩的同一个形状一模一样**（早期「只有流式做过滤、非流式命中缓存时原文直出」），
只是这次在 demo 里被自己抓到了。

**修法**：SSE 端点与同步端点**共用同一个 `OutboundFilter`**（`ChatStreamController` 里
`.transform(OutboundFilter::textDeltas)`）—— **不另写一套规则**。

### 2.3 真机端到端验证

```
HTTP 200 | content-type: text/event-stream;charset=UTF-8
[  3.27s] event:delta
[  3.27s] data:{"text":"您的订单 SO202611250001 已发货，预计明天（2026-12-08）送达，请注意查收哦。"}
[  3.31s] event:done
[  3.31s] data:{"sessionId":"sse-real-1","reply":"您的订单 SO202611250001 已发货，…"}
```

**浏览器里点过一遍**（不是只看后端）：

| 检查项 | 结果 |
|---|---|
| 用户气泡（紫色右对齐）/ 助手气泡（白色左对齐）/ 状态「已完成」 | ✅ 渲染正确 |
| **流式脱敏** | ✅ **模型回显了完整手机号 `13800138000`，用户看到的是 `138****8000`** |
| 控制台 | ✅ **0 error / 0 warning** |
| 网络面板 | ✅ **0 失败请求** |

> 站 4 挖出的 PII 泄漏漏洞（治理只接在同步出口上）**在 SSE 上闭环验证通过**。

### 2.4 ★ 一个必须讲清的取舍：流式正文「整块到达」

实测帧序列里**只有 1 个 delta 帧** —— 因为 `RedactionMiddleware` **按 text block 缓冲、
块结束才整段脱敏后放出**。

这是**隐私保证优先于逐字延迟**的刻意取舍：手机号是 11 位数字，
**极可能被切在两个 delta 里**（框架实测就是逐字吐 delta），
任何单片都匹配不上 `1[3-9]\d{9}` ⇒ 原文原样出站。
而「保留尾部 N 个字符等一等」也不成立 —— **正则长度无界，任何有限窗口都无法证明某个前缀永远不会在后续 chunk 里拼成手机号**。

> **逐字打字机效果与「绝不漏 PII」不可兼得，本项目选了后者。**
> 面试若被问「为什么不是逐字」，这就是答案。

### 2.5 SSE 帧解析必须是增量的

一个 chunk 可能切在帧中间；CRLF 换行时帧尾是 `\r\n\r\n`，
用 `lastIndexOf('\n\n')` 会切错位置 ⇒ 丢帧 / 重复帧。

**正确做法**：解析器返回 `{frames, rest}`，**按字符偏移推进**，残余留给下一块。
（`mvp-web/src/api/sse.ts` 的 `parseChunk`，13 条 vitest 用例覆盖边界。）

### 2.6 为什么不用 `@WebFluxTest` 切片测

Spring Boot 4 把切片测试注解拆到了独立模块（`spring-boot-webflux-test`），
本项目**刻意不引入** —— 那会让 CI 多一个依赖、多一个失败点，违背「零外部依赖」的门禁纪律。

**替代方案**：直接调用端点方法，断言它返回的 `Flux<ServerSentEvent>` 的契约
（事件名、负载结构、帧顺序、流末收尾）。
HTTP 层「变成 SSE 文本」由框架的 `ServerSentEventHttpMessageWriter` 保证 —— 那是框架的事。

---

## 三、两条被实测推翻的误判（这一节最值得讲）

### 3.1 误判一：「中文一律 400」⇒ 差点改错 Jackson 版本

**现象**：`POST /api/chat` 传英文能通，传中文一律 `400 Bad Request`；空 body 反而成功。

**我的第一反应**：Boot 4 用 Jackson 3、而项目注册了 Jackson 2 的 `ObjectMapper`
⇒ 解码器类型不匹配 ⇒ **把 `JacksonConfig` 改成了 Jackson 3 的 `JsonMapper`**。

**A/B 对照推翻了这个判断**：改前 / 改后 / **改动前的原始版本**三者行为**完全一致**
⇒ 说明 400 跟我的改动无关，是**原本就存在**的现象。

**真因**：**Windows Git Bash 的 `curl -d` 把中文按本地编码发送**（不是 UTF-8 字节）；
`curl --data-binary @file` 或 Python 的 UTF-8 请求体立刻就通。

**处理**：`JacksonConfig` **改回原样** —— 它本来就没 bug，改它反而偏离了 customer_work 的对照口径。
这次误判与更正写进了该类的 Javadoc。

> **教训：「只有中文出错」不等于「服务端编码器版本不对」。**
> 客户端实际发出的**字节序列**要先确认过，再去怀疑服务端。
> **A/B 对照（连原始版本一起比）是最快的推翻手段。**

### 3.2 误判二：★ 差点留下一段「凭推理写」的 UI 代码

**推理**：顶栏是 flex + space-between，两侧 `flex: 0 0 auto`（不可收缩），
`.chip` 带 `white-space: nowrap` ⇒ **390px 必然横向溢出**
⇒ **加了一条「窄屏隐藏会话号」的断点**。

**实测推翻**（`mvp-web/narrow-check.html`，dev server 可访问，可复现）：

| 容器宽度 | 顶栏 scrollWidth | clientWidth | 是否溢出 | 品牌名实际宽度 |
|---|---|---|---|---|
| 390px | 386 | 386 | **否** | 137px |
| 360px | 356 | 356 | **否** | 107px |
| 320px | 316 | 316 | **否** | 67px |

**原因**：`.brand` 的 `min-width: 0` 让 flex **正确收缩**了品牌名。
**我推理的前提「`flex: 0 0 auto` 不可收缩」本身是错的**。

**处理**：**断点被撤掉**，核对工具留在仓库里。

> **教训（与站 3 / 站 4 的教训同源）**：
> **「按推理加的代码」和「按实测加的代码」，在代码评审时看起来一模一样 ——
> 只有后者配得上「结论都是实测出来的」这条纪律。**
> 这次是**差点**留下：写完立刻用浏览器量了三档宽度才发现不对。
> **写完 UI 改动后必须做一次真实测量**，不能只靠读 CSS。

---

## 四、面试里怎么讲这批东西（可直接用）

**一句话版**：

> 我用 AgentScope Java 做了一个能跑的 Agent 系统，重点不是调 API，而是**逐项核实框架的边界**——
> 框架给了什么、哪些是真 CAS、哪些类已废弃、哪些治理必须自己写。
> 过程中靠 javap 反编译 + 真机 Redis + 浏览器实测把结论钉死，
> **也推翻过自己两次误判**。

**三个追问点**：

1. 「你怎么知道框架给的版本化是真的？」
   → 「javap 反编译看到方法体是 `iconst_1; ireturn`（硬编码 true），
   且底层是 Lua 脚本的原子比较-写入；我还在真 Redis 上验了「过期版本写入被拒绝且不覆盖原值」。」

2. 「你说你解决了 PII 泄漏，怎么解决的？」
   → 「按 text block 缓冲、块结束整段脱敏再放出唯一安全 delta、流末兜底 fail-closed。
   **代价是打字机效果消失** —— 这是隐私优先于延迟的取舍。
   而且这个漏洞不是我发现的，是**站 4 联调时挖出来的**：站 3 的测试全部走同步出口，
   流式出口从没被测过 —— 典型的『能力只接在了一条路上』。」

3. 「你做过什么 AI 工具提效？」
   → 「我把『AI 写代码怎么验』这件事本身工程化了：
   假模型 + 不联网 + 不烧 token 的门禁（84 条后端 + 24 条前端）、
   契约守卫测试、边界清单里的可复现命令。
   **AI 负责写，我负责判它对不对。**」
