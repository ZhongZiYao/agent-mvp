# 站 32 阶段一：整轮上下文总预算（对齐 ragent）

> 起因（用户原话）：「**记忆管理还缺挺多东西的，我希望对齐 ragent 来实现吧！**」
>
> 站 32 上一轮修的是「答复被截断」，收口点是**单条**检索块的注入上限（800 字）。
> 但那句话背后还有半句没说：**一轮上下文到底有多大，谁在管？**
> 本阶段把「散落的单条上限」收成**一个总预算 + 两道闸门**，
> 并把口径、裁剪器、摘要计量三件事按 ragent 的做法对齐。

---

## 0. 结论

1. ★ **在改造前，本项目的「一轮上下文总预算」其实并不存在**。
   计量只数文本块，而**工具结果正文、思考块、工具入参全都不算**
   —— 实测同一个真实会话：旧口径 **966 字符**，新口径 **7746 字符**，
   差了 **8 倍**；裁剪门 4000 时，**旧口径下这个会话根本不会触发任何治理**。
2. ★ **总预算 = 一个数派生两道门**（对齐 ragent 的 `AgentMemoryProperties`）：
   `contextWindowChars`（默认 8000）⇒ 裁剪门 0.5×、压缩门 0.8×、保留段 0.2×。
   换模型只需要动这一个数。
3. ★ **两道门的顺序是「贵的后做、便宜的先做」**：
   过压缩门 ⇒ 调模型做摘要；摘要不成立 ⇒ **退回裁剪**；
   没到压缩门但过了裁剪门 ⇒ 只裁。**裁剪纯本地、不调模型、不花钱 ⇒ 默认开**；
   压缩要调模型 ⇒ **默认关**。
4. ★ **工具结果裁剪器**（`AgentContextTrimmer`，对齐 ragent）：
   只裁**老**的工具结果、只裁**白名单**工具（默认 `search_policy`）、
   **保留配对 id**、**不删消息**，正文换成占位
   `[历史工具结果已省略，原长 142 字符，原入参 {…}，需要时可重新调用]`。
5. ★ **摘要的计量换成 `AgentContextChars` 口径**（含工具结果与思考块），
   素材体量、压缩前后体量、摘要目标长度全部走同一把尺子。
6. ★ **挖出并修了两个真缺陷**：
   ① **压缩会把系统提示词一起丢掉**（压缩后模型这一轮看不到人设）；
   ② **空摘要会把整段历史换成空白**（带 thinking 的模型可能把 `max_tokens`
   全花在思考上，正文一个字写不出来）。
   两条都补了回归测试。
7. ★ **踩到一个「单测全绿、真机启动就炸」的坑**：给 `@ConfigurationProperties` 的
   record 加第二个构造器 ⇒ 绑定器不走 record 规范构造器 ⇒
   `No default constructor found`。单测是直接 `new` 的，**绕开了绑定路径**。
8. 真机数字（本地 qwen3:8b，6 轮真实对话）：
   裁剪回收 194 字符（3 条老工具结果）；
   压缩 3 次：**7748→5229 / 8298→5576 / 7973→6656 字符**，落库 3 条留痕，
   压缩后的两轮答复**仍严格遵守人设**（查不到就说查不到、建议联系人工）。
9. ⚠️ **一个已知的、无解的边界**：**思考块占预算、但两道闸门都动不了它**
   —— 裁剪不碰思考块（会破坏推理链），压缩把思考块剥掉（ragent 同一口径）。
   实测本项目 qwen3:8b 的思考块占了上下文的 **68%**（5255 / 7746）。

---

## 1. 起点：「上下文有多大」这件事，之前是算错的

### 1.1 改造前的计量

```java
// ContextCompactionMiddleware#totalChars（改造前）
for (Msg msg : messages) {
    String text = msg.getTextContent();
    if (text != null) total += text.length();
}
```

而 `Msg#getTextContent()` 的框架实现是（**javap -c 实测**）：

```java
content.stream()
       .filter(TextBlock.class::isInstance)
       .map(TextBlock::getText)
       .collect(Collectors.joining("\n"));
```

⇒ **只有 `TextBlock` 算数**。于是：

| 内容 | 旧口径算不算 | 实测（探针） |
|---|---|---|
| 用户 / 助手正文 | ✅ | 10 字 → 10 |
| **工具结果正文**（`ToolResultBlock`） | ❌ | 70 字 → **0** |
| **工具入参**（`ToolUseBlock`） | ❌ | — |
| **思考块**（`ThinkingBlock`） | ❌ | — |

### 1.2 真机实测：同一个会话，两把尺子

真实会话（`s32trim-1796895014.417418`，6 轮，本地 qwen3:8b + 本地知识库），
从 Redis 里把状态上下文捞出来逐块计：

| 口径 | 字符数 | 裁剪门 4000 | 压缩门 6400 |
|---|---|---|---|
| 旧（只数文本块） | **966** | ❌ 不过 | ❌ 不过 |
| 新（`AgentContextChars`） | **7746** | ✅ 过 | ✅ 过 |
| └ 其中思考块 | 5255（68%） | | |
| └ 其中工具调用 + 工具结果 | 1525（20%） | | |

⇒ **同一个上下文，旧口径下永远不会触发任何治理，新口径下两道门都过。**
这就是「总预算不存在」的意思。

### 1.3 站 32 上一轮为什么没发现

上一轮加的是**工具侧**的单条封顶（`mvp.rag.injection-max-chars`，默认 800），
它管的是「**一次**检索进来多少」；
而「**跨轮累积**」（聊得越久，历史检索结果堆得越多）**没有任何闸门**——
因为闸门要靠「上下文总多大」这个数，而那个数一直是错的。

---

## 2. 对齐对象：ragent 的三件套

本阶段对齐 ragent 的这四个类（`agent/src/main/java/com/nageoffer/ai/ragent/agent/memory/`）：

| ragent | 本项目 | 语义 |
|---|---|---|
| `AgentContextChars` | `agent/context/AgentContextChars` | 上下文体量口径（字符数当 token 的粗代理） |
| `AgentContextTrimmer` | `agent/context/AgentContextTrimmer` | 工具结果裁剪器 |
| `AgentContextCompactionMiddleware` | `agent/middleware/ContextCompactionMiddleware` | 两道门的接线点 |
| `AgentMemoryProperties` | `config/MemoryProperties` | 一个预算数派生两道门 |

**不是照抄**，是「按同一语义重写一遍」：框架不同（本项目 core 2.0.5 / Spring MVC），
ragent 那边还有长期记忆、意图树、SSE 取消等一大堆本项目没有的东西。

---

## 3. 做了什么

### 3.1 口径类 `AgentContextChars`

```java
public static int total(List<Msg> context)   // 一轮上下文的总字符数
public static int of(Msg msg)                 // 单条消息
public static int ofOutput(ToolResultBlock)   // 工具结果（递归进 output）
public static int ofBlock(ContentBlock)       // 单个块
```

| 块类型 | 计入 |
|---|---|
| `TextBlock` | 正文字符数 |
| `ThinkingBlock` | 思考文本字符数 |
| `ToolUseBlock` | 工具名长度 + 入参 `toString()` 长度 |
| `ToolResultBlock` | 其 `output` 里各块之和（递归） |
| 其它 | 0 |

**为什么用字符数不用 token 数**：token 数要一个额外的分词器依赖，
而分词器必须与线上模型一致（换模型就得换口径）⇒ 用字符数做粗代理，
**换模型时只需要调一个数**（`mvp.memory.context-window-chars`）。
代价是中英混排时字符数与 token 数不成固定比例（实测中文 **1 token ≈ 1.36 汉字**）。

### 3.2 预算：一个数派生两道门

```yaml
mvp.memory:
  context-window-chars: 8000    # 一轮上下文的总预算
  trim-trigger-ratio: 0.5       # 裁剪门 = 4000
  compact-trigger-ratio: 0.8    # 压缩门 = 6400
  keep-recent-ratio: 0.2        # 保留段 = 1600
  keep-recent-cycles: 2         # 往前保几个已闭合的工具循环
  evictable-tools: search_policy # 允许裁剪的工具白名单
  trim-enabled: true            # 裁剪：默认开（不调模型）
  compaction-enabled: false     # 压缩：默认关（要调模型）
```

★ **为什么是 0.5 / 0.8**：裁剪便宜（纯本地）、压缩贵（一次模型调用 + 阻塞首字）
⇒ 便宜的先做；留 0.2 的余量给压缩期间的模型调用，
否则「压缩还没做完，上下文就先撑爆了」。

★ **遗留阈值全部退化为「显式覆盖」**：`compaction-trigger-chars` 等旧项
一旦显式配置就优先于派生值，没配置才走推导 ⇒ 老部署行为不变。

### 3.3 裁剪器 `AgentContextTrimmer`

对齐 ragent 的七条语义：

1. **按工具循环切分上下文**（带 `tool_use` 的 assistant 消息开启一个循环，
   遇到用户消息或纯文本回答即闭合）；
2. **保护三部分**：本轮（最后一个用户消息之后的循环）、未闭合的循环
   （还有 `tool_use` 没等到结果）、最近 N 个已闭合循环；
3. **只裁白名单工具** —— 裁剪必须是**可重新获取**的：
   `search_policy` 可以再检索一次，订单状态 / 退款进度是**当时的快照**、不可重取
   ⇒ 裁掉它们等于让模型永远拿不到那份事实；
4. **保留配对 id**（`tool_use.id` 与 `tool_result.id` 必须继续配得上，
   否则下一轮模型看到的是「有调用没结果」）；
5. **不删消息、不改条数**，只换结果正文；
6. **占位带原入参 + 「需要时可重新调用」** —— 否则模型会以为那次查询没结果，
   于是要么重复调用，要么凭前文的转述作答；
7. **占位比原文还长就不裁**（`reclaimable > 0` 才动手）。

重建消息用 `Msg#withContent` 而不是 `Msg.builder()`：
**javap -c 实测** `withContent` 保留 id / name / role / metadata / timestamp / usage，
而 `Msg.builder()` 重建会**丢掉 metadata**（框架把结束原因写在 metadata 里，
丢了会静默退回默认值 —— customer_work 站 23 踩过这个坑）。

### 3.4 中间件：两道门的接线

```java
onReasoning:
    total = AgentContextChars.total(messages)
    if (压缩开 && total > 压缩门 && 末条是用户消息)  → 压缩（失败 ⇒ 退回裁剪）
    else if (裁剪开 && total > 裁剪门)                → 裁剪
    else                                              → 原样
```

★ **「末条必须是用户消息」**：本轮刚开始、还没有工具结果时才压，
压掉的是上一轮的历史；工具循环中间不压（否则会切碎 `tool_use`/`tool_result` 配对）。

★ **切点只落用户轮起点**（ragent 口径）：用户消息一定在工具循环之外
⇒ 切点两侧不会把一次工具调用拆散。
（改造前按「保留最近 N 条消息」切，会把两者拆散。）

★ **压缩后必须把框架前缀拼回去**：
探针实测**上行列表 = system + 状态上下文**，
且除 system 外**与状态上下文是同一批对象**（identity 相同）。
压缩改了消息条数 ⇒ 必须整段重建上行列表 ⇒ **前缀（system）必须拼回去**。

---

## 4. 真机实测

### 4.1 环境

- 模型：本地 `qwen3:8b`（Ollama 的 OpenAI 兼容端点，`http://127.0.0.1:11434/v1`）
- 知识库：本地 68 块政策语料 + 用户上传文档
- 应用：8093 端口，`mvp.chat-log.store=jdbc`，`mvp.state.store=redis`

### 4.2 裁剪（压缩关闭）

```
[compaction] 工具结果裁剪完成，sessionId=s32trim-… 回收 69 字符，命中 1 条消息
[compaction] 工具结果裁剪完成，sessionId=s32trim-… 回收 55 字符，命中 1 条消息
[compaction] 工具结果裁剪完成，sessionId=s32trim-… 回收 70 字符，命中 1 条消息
```

被替换掉的占位（从 Redis 状态里捞出来的原文）：

```
[历史工具结果已省略，原长 142 字符，原入参 {topK=1, category=退款, query=退款的钱多久能到账}，需要时可重新调用]
```

⇒ 占位三要素齐：**原长**、**原入参**、**可重新调用**。

### 4.3 压缩（`MVP_MEMORY_COMPACTION_ENABLED=true`）

```
[compaction] sessionId=s32compact-… 7748 → 5229 字符（素材 3130 字 / 摘要 517 字 / 目标 800 字）
[compaction] sessionId=s32compact-… 8298 → 5576 字符（素材 2864 字 / 摘要 659 字 / 目标 800 字）
[compaction] sessionId=s32compact-… 7973 → 6656 字符（素材 1746 字 / 摘要 1088 字 / 目标 800 字）
```

留痕落库（`cs_agent_context_compaction`）：

| id | generation | material_msg_count | material_chars | summary_chars | before | after |
|---|---|---|---|---|---|---|
| 2 | 1 | 4 | 3130 | 517 | 7748 | 5229 |
| 3 | 2 | 4 | 2864 | 659 | 8298 | 5576 |
| 4 | 3 | 4 | 1746 | 1088 | 7973 | 6656 |

★ **压缩后的两轮答复仍严格遵守人设**（第 5 轮「价保怎么申请」、
第 6 轮「优惠券能叠加吗」）：
模型答「目前平台政策分类中未明确包含『价保』相关规则」「当前系统未开放该分类的政策检索权限」
并建议联系人工 —— 这正是人设里「工具查不到就说查不到，不要凭印象答规则」那条约束在起作用
⇒ **系统提示词没丢**（丢了的话这条约束就没了）。

★ 压缩那一轮的耗时明显变长（17~21s → 40~44s）：
摘要调用**同步阻塞本轮首字**（ragent 的同一口径）。

### 4.4 token 与字数的换算（实测）

| 场景 | max_tokens | finish | completion_tokens | 正文 |
|---|---|---|---|---|
| 一句话回答 | 200 | length | 200 | **0 字** |
| 一句话回答 | 2000 | stop | 413 | 34 字 |
| 摘要任务 | 2000 | stop | 218 | 86 字 |

⇒ ① **1 token ≈ 1.36 汉字**（800 token 产出 1088 字摘要）；
⇒ ② **带 thinking 的模型会把 `max_tokens` 的绝大部分花在思考上**
（一句话回答 413 token 里 388 是思考，正文只剩 25）；
⇒ ③ 因此摘要请求必须给**思考留余量**，
本实现用 `maxTokens = 目标字数 + 600`（600 是实测出来的思考占用上界）。

---

## 5. 踩过的坑（五条，全部实测）

### 5.1 「单测全绿、真机启动就炸」：record 加第二个构造器

```
Error creating bean with name 'mvp.memory-com.example.mvp.config.MemoryProperties':
Failed to instantiate [com.example.mvp.config.MemoryProperties]: No default constructor found
```

★ **原因**：给 `@ConfigurationProperties` 的 record 加了第二个「便利构造器」之后，
绑定器看到多个构造器就不再走 record 的规范构造器，改去找默认构造器。
★ **为什么单测看不出来**：单测是直接 `new MemoryProperties(...)` 的，
**绕开了 Spring 的绑定路径** ⇒ 只有真机启动才暴露。
★ **解法**：删掉便利构造器（零调用方），并在类的 javadoc 上写死这条纪律。

### 5.2 压缩把系统提示词一起丢了

★ **框架事实（探针实测）**：`state.contextMutable()` **不含 system**；
上行列表 = `system` + 状态上下文。
改造前的压缩重建上行列表时**只重建了状态上下文那一段** ⇒
压缩发生的那一轮，**模型看不到系统提示词**（人设、输出格式、能力边界全丢）。
★ 而这在改造前**测不出来**：当时的假模型只断言「有答复」，不看模型收到了什么。
★ **修法**：`resolvePrefix` 取出框架前缀（按引用逐条比对，失配则退回裁剪），
压缩后 `rebuilt = prefix + 压缩后的上下文`。
★ **回归测试**：`keepsSystemPromptAfterCompaction` 断言
压缩后模型看到的第一条消息 `role == SYSTEM`。

### 5.3 空摘要会把整段历史换成空白

★ **成因（实测）**：带 thinking 的模型可能把 `max_tokens` 全花在思考上
（`max_tokens=200` 时正文 0 字）⇒ 摘要是空串。
★ **为什么已有的守卫拦不住**：「摘要不比原文短 ⇒ 放弃压缩」那条守卫
对空串是**放行**的（0 < 素材字数）⇒
一次空摘要就把整段历史换成了空白 ⇒ 模型后面拿着「空白历史」推理，错的还不知道错在哪。
★ **修法**：补「摘要为空 ⇒ 放弃压缩」（ragent 的同一处防护，
`AgentContextCompactor:82`）。
★ **回归测试**：`emptySummaryIsRejected`。

### 5.4 `finish_reason == null` 的处置与 ragent 不同

ragent 把 `finishReason == null` 也判为失败（只有 `stop` 算写完）。
本项目判为**成功但告警** —— 因为不同供应商对 `finish_reason` 的填充并不一致，
一旦某家不填就**静默关掉压缩**，而那是更难发现的问题。
⇒ **这是本阶段与 ragent 唯一一处刻意的行为差异**，写在代码注释里。

### 5.5 「按条截断」这个回退被移除了

改造前压缩失败会退化为「按条截断」（把超长的单条消息拦腰砍断）。
★ **本阶段改为「退回工具结果裁剪」**，理由：
按条截断会把用户和助手的话拦腰砍断（上下文里出现半句话），
**比「长一点但完整」的上下文危险得多**。
⇒ 遗留配置项 `compaction-max-message-chars` 保留（兼容既有部署）但**不再使用**。

---

## 6. 与 ragent 的差异（明确列出）

| 项 | ragent | 本项目 | 为什么 |
|---|---|---|---|
| `finish_reason == null` | 判失败 | 判成功 + 告警 | 供应商填充不一致 ⇒ 宁可放过也不能静默关掉压缩 |
| 回退路径 | 压缩失败 → 裁剪 | 同（裁剪 → 放弃） | 本项目原来还有一层「按条截断」，已移除 |
| 摘要目标长度 | 0.1×预算，夹 [1500,6000] | 0.1×预算，夹 [400,2000] | 预算量级不同（1.2M vs 8000） |
| 裁剪白名单 | `search_knowledge` | `search_policy` | 本项目的工具名 |
| 长期记忆 | 有（写侧 + 读侧） | **无** | 框架的 `LongTermMemory` 在 2.0.5 已 `Deprecated`+`forRemoval` ⇒ 必须自建表，**留到阶段二/三** |

---

## 7. 遗留与下一步

1. ⚠️ **思考块占预算但两道闸门都动不了它**（实测占 68%）。
   裁剪不碰（破坏推理链），压缩剥掉（ragent 同一口径）。
   ⇒ 对带 thinking 的模型，**预算要按「思考 + 正文」重新估**，
   本项目 8000 的默认值实测只有约 2500 是真正可治理的。
2. **阶段二：长期记忆「写」侧** —— 表 + 学习器 + 裁决器 + 落盘器 + 锁 + 容量 +
   来源类型 + 写入门禁（对齐 ragent 的 `AgentMemoryProperties` 那套）。
3. **阶段三：长期记忆「读」侧** —— 召回 + 用户可见可删 + 注入预算。
4. `cs_agent_context_compaction` 的 `material_chars` 口径**从站 32 阶段一起变了**
   （旧口径不含工具结果与思考块）⇒ 跨站比较这张表时要注意。

---

## 8. 涉及文件

| 文件 | 变化 |
|---|---|
| `agent/context/AgentContextChars.java` | 新增：上下文体量口径 |
| `agent/context/AgentContextTrimmer.java` | 新增：工具结果裁剪器 |
| `agent/middleware/ContextCompactionMiddleware.java` | 改造：两道门 + 新口径 + 保住 system 前缀 + 空摘要守卫 |
| `config/MemoryProperties.java` | 改造：预算与派生（**只能有一个构造器**） |
| `config/ChatConfig.java` | 改造：中间件无条件注册（裁剪默认开、压缩默认关） |
| `application.yml` | 新增 `mvp.memory.*` 预算项 |
| `agent/context/AgentContextCharsTest.java` | 新增 6 条 |
| `agent/context/AgentContextTrimmerTest.java` | 新增 8 条 |
| `agent/middleware/ContextCompactionMiddlewareTest.java` | 重写：6 条 → 14 条 |

**全量测试：404 条全绿**（基线 382 + 本阶段新增 28 − 被替换掉的 6）。

---

## 附：口径更正（站 32 阶段七）

⚠️ **本文的实测是「预算 8000」下测的**。
站 32 阶段七把默认预算放大到 **100000**（MiniMax 上下文 1M ⇒ 10 万字符只占一小部分），
⇒ 派生门变成「裁剪门 50000 / 压缩门 80000 / 保留段 20000」
⇒ **本文这些场景（上下文 7746 字符）不再触发裁剪**。

⇒ 要复现本文的数字，把 `mvp.memory.context-window-chars` 设回 **8000** 即可
（裁剪门随之回到 4000）。详见 `station32-default-full-injection.md`。
