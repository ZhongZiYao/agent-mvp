# agent-mvp 接下来怎么开发 —— 路线图（2026-12-07 定）

> 目标：**2026-12-13（周日）深度赋智 Atoms 全栈开发实习生面试前**，把项目落成能跑、能演示、能讲。
> 判断依据：JD 六条要求 + 简历缺口 + 框架 2.0.5 实测 API（本文档所有 API 事实均已 javap 核实）。
>
> **📌 执行状态（2026-12-07 当晚）**
> - ✅ **任务 1：Redis 状态持久化** —— 已完成。真机验证 **8 项断言全过**（版本 CAS / 跨实例落盘 / 会话列举）。
> - ✅ **任务 2：Docker + CI/CD** —— 已完成。镜像构建通过，**镜像内确认无 `.env`**、非 root 运行。
> - ✅ **任务 3：SSE 流式出口 + 前端打字机** —— 已完成。真机 SSE 端到端跑通（HTTP 200 / `text/event-stream` / 帧格式正确），
>   **并在浏览器里点过一遍**：脱敏真实生效（模型回显 `13800138000`，用户看到 `138****8000`）、控制台 0 报错、0 失败请求。
> - ⬜ **任务 4：RAG 知识检索** —— 待做（**面试前最有价值的一项**，因为简历技能栏已写「RAG 检索」）。
> - 测试规模：后端 **55 → 84 条**，前端 **7 → 24 条**，全部用假模型，不联网、不烧 token。

---

## 一句话路线

> **先补「CI/CD + 容器化 + Redis 持久化」这三样 JD 明说的硬缺口，
> 再补「SSE 流式」这个全栈体感的硬缺口，最后补「RAG」把简历技能栏坐实。**

理由：这四件事按「JD 命中度 × 面试可演示性 × 6 天可行性」排序，
而不是按框架站号排。站号是**学习顺序**，JD 缺口是**交付顺序**——两者在这里不完全重合。

---

## 一、为什么是这个顺序（对照 JD）

| 顺序 | 做什么 | 补 JD 哪条 | 为什么不能更晚 |
|---|---|---|---|
| **1** | **Redis 状态持久化** | 第 4 条「熟悉数据库（Redis 等）」 | JD 第 4 条是唯一带「**优先**」的技术项，缺它就是硬伤 |
| **2** | **Docker 化 + CI/CD** | 第 4 条「云原生（Docker/K8s）和 CI/CD 实践经验**优先**」 | 简历里 CI/CD **零字样**，且这是最容易补的一处 |
| **3** | **SSE 流式出口 + 前端打字机** | 第 2 条「前端开发与优化，提升用户体验与**性能表现**」 | 「全栈」岗位如果只有同步问答，前端含量不足 |
| **4** | **RAG 知识检索** | 第 6 条「对 AI/LLM/Agent 有基本认知」 | ⚠️ **简历技能栏已经写了「RAG 检索」，项目里却还没有** —— 这是被追问就露馅的点 |
| 5 | 多租户 + admin | 第 3 条「可扩展与安全性」 | 工程量大、6 天内做不完整；先不做，面试讲「框架真空区」即可 |

> ⚠️ **第 4 项优先级被我从原计划的第 5 位提上来**，原因很直接：
> 简历上写着「RAG 检索、多 Agent 协作编排」，面试官问「你在哪做的 RAG」时，
> agent-mvp 里没有对应的东西 ⇒ **要么做出来，要么简历改口径**。做出来更好。

---

## 二、框架侧已核实的事实（2026-12-07，javap 实测，非记忆）

> 这一节是本项目的核心资产：**每条都可用 `javap` 复现**。

### 2.1 core 2.0.5 的顶层包（20 个，实测）

```
agent  credential  event  exception  formatter  hook  interruption  memory
message  middleware  model  permission  rag  shutdown  skill  state  tool
tracing  util  workspace
```

**框架没有的**（= 站 7 的「框架真空」）：
`tenant` / `audit` / `ticket` / `handoff` / `csat` / `semanticcache` / `chatlog` —— 一个都没有。

### 2.2 state 包（站 5 的战场）

```java
public interface io.agentscope.core.state.AgentStateStore {
    static final long UNVERSIONED;
    void save(String, String, String, State);
    void save(String, String, String, List<? extends State>);
    <T extends State> Optional<T> get(String, String, String, Class<T>);
    <T extends State> List<T> getList(String, String, String, Class<T>);
    boolean exists(String, String);
    void delete(String, String);
    Set<String> listSessionIds(String);
    // —— 以下三个是 default 方法 ——
    default boolean supportsVersioning();
    default <T extends State> VersionedState<T> getVersioned(...);
    default long saveIfVersion(..., long);
}
```

### 2.3 ★ 站 5 第一个问题的答案：版本号 CAS 框架已经给了

**边界清单站 5 问**：「框架默认实现返回 `-1` = 不支持版本，那 customer_work 自建的 Redis 版能不能替掉？」

实测结论（**纠正边界清单的旧记录**）：

| 实现 | `supportsVersioning()` | 说明 |
|---|---|---|
| `InMemoryAgentStateStore` | **true** | 框架内存版就支持版本化 |
| `RedisAgentStateStore`（扩展件） | **true** | 且实现了真正的 CAS |
| `AgentStateStore` 接口默认 | false | 只有接口上的 default 是「不支持」 |

`RedisAgentStateStore` 的版本化是**真 CAS**，不是打标记：

```java
public boolean supportsVersioning();
public <T extends State> VersionedState<T> getVersioned(String, String, String, Class<T>);
public long saveIfVersion(String, String, String, State, long);   // ← CAS
```

底层用 **Lua 脚本**做原子比较-写入：

```java
public final class RedisStateVersionSupport {
    public static final String SAVE_SCRIPT;      // ← Lua
    public static String versionKey(String);
    public static long parseVersion(String, String);
    public static List<String> saveScriptArgs(String, long, String);
}
```

> **结论：不需要自己写 Redis 持久化。** 框架扩展件把三客户端（jedis / lettuce / redisson）、
> 键布局版本、版本 CAS 都写好了 —— 这正是边界清单「复盘 A」里标记为「大概率重复」的那一项。
> **站 5 的正确动作是「接入 + 验证」，不是「自建」。**

### 2.4 RedisAgentStateStore 的 Builder（实测签名）

```java
RedisAgentStateStore.builder()
    .keyPrefix(String)
    .keyLayoutVersion(KeyLayoutVersion)
    .jedisClient(UnifiedJedis)          // 或
    .lettuceClient(RedisClient)         // 或
    .lettuceClusterClient(RedisClusterClient)  // 或
    .redissonClient(RedissonClient)     // 或
    .clientAdapter(RedisClientAdapter)
    .build();
```

### 2.5 ★ 站 5 第二个问题的答案：长期记忆的 `forRemoval` 能绕开

`memory` 包实测有 6 个类：

```
Memory  LongTermMemory  LongTermMemoryMode  LongTermMemoryTools
AgentStateMemoryView  InMemoryMemory  StateBackedMemory  StaticLongTermMemoryHook
```

- `memory.LongTermMemory` **仍标 `forRemoval`**（边界清单旧记录属实）→ **绕开它**，
  用 `InMemoryMemory` / `StateBackedMemory` / `AgentStateMemoryView` 这条不废弃的路。
- `LongTermMemoryTools` 提供**工具化**的记忆读写 → 写入靠模型调工具，
  读取靠 `StaticLongTermMemoryHook` 注入 —— 与 ragent 项目里验证过的「长期记忆只读注入、写入靠模型调 `flush_memory`」是同一形状。

### 2.6 ★ 站 5 第三个问题的答案：RAG 的 `forRemoval` 能绕开

`rag` 包实测：

```
rag/GenericRAGHook  rag/Knowledge  rag/KnowledgeRetrievalTools  rag/RAGMode
rag/model/Document  rag/model/DocumentMetadata  rag/model/RetrieveConfig
```

- `rag.Knowledge` **仍标 `forRemoval`** → **绕开它**。
- `RAGMode` 三个值：`GENERIC` / `AGENTIC` / `NONE`
  - `GENERIC`：框架自动检索并注入
  - `AGENTIC`：模型自己调 `KnowledgeRetrievalTools` 检索 ← **不依赖 `Knowledge` 的路径**
- `KnowledgeRetrievalTools` + `Document` + `RetrieveConfig` 是**可用的非废弃 API 面**。

> 记忆里的教训直接适用：**废弃类不碰，但同包的非废弃类能用。**
> `rag-simple` 扩展件（2.0.4/2.0.5）提供 reader/chunker/embedding 一整套。

### 2.7 工具侧（站 5 顺带）

`tool` 包里有 `McpClientBuilder`（stdio / SSE / StreamableHttp 三种传输）、`Toolkit`、`ToolExecutor`、
`tool/builtin/TodoTools`、`tool/subagent/SubAgentTool` —— **MCP 接入是框架原生能力**，
不需要自己实现 MCP 协议。

---

## 三、本次要做的四件事（具体到文件和验证方式）

### 任务 1：Redis 状态持久化（站 5 主体）

**做什么**
1. `pom.xml` 加 `agentscope-extensions-redis`（BOM 已管版本，**不写版本号**）
2. 新增 `MvpStateStoreConfig`：按配置选 `InMemory` / `Redis`，Redis 用 `RedisAgentStateStore.builder()`
3. `MvpAgentFactory` 的 `stateStore` 依赖改为「按 profile 注入」，**装配逻辑不变**
4. `application.yml` 加 `mvp.state.store: memory | redis` + `mvp.redis.*`

**怎么验证（关键：不烧 token）**
- 单测：`RedisAgentStateStore` 的 CAS 语义 —— `saveIfVersion` 版本不匹配时**必须返回 -1 且不覆盖**
- 单测：两个 store 实例指向同一 Redis，第二个能读到第一个写的 state（**证明真的落盘了，不是内存假象**）
- 单测：stateStore 换了实现后，**`MvpAgentFactory` 的装配快照不变**（装配层对实现无感）
- 真机：`docker run redis` + 改配置 + 重启应用 + 问一句 + 重启再问 → 记忆还在

**边界结论要写进文档**：框架给了什么（接口 + 两个实现 + 版本 CAS + Lua 脚本），
我们只写什么（**选型 + 装配 + 配置**）。

---

### 任务 2：Docker + CI/CD

**做什么**
1. `Dockerfile`（多阶段：build 阶段用 maven 镜像跑 `mvn package`，runtime 阶段只带 jar）
   —— ⚠️ **不要 `COPY . .` 把 `.env` 带进镜像**，`.env` 必须在 `.dockerignore` 里
2. `docker-compose.yml`：app + redis（供真机演示）
3. `.github/workflows/ci.yml`：`mvn clean test` + `npm ci && npm test && npm run build`
   —— **零密钥、零烧 token**（假模型），CI 里不需要任何 secret
4. `.dockerignore`

**怎么验证**
- 本机 `docker build` 成功 → `docker compose up` → 真机打一次请求
- CI YAML 用 `actionlint` 或本地 `yamllint` 查语法；**本地跑一遍与 CI 相同的命令**作为等价验证

> ⚠️ **注意 CI 的已知坑**（来自 customer_work 项目的教训）：
> 「CI 红了先看是哪一步红的，别当成代码回归」—— MinIO 镜像失效曾让 CI 在第一步就挂掉。
> 我们的 CI **只依赖 Maven Central + npm**，不依赖任何外部容器镜像，
> 这本身就是「少一个失败点」的设计。

---

### 任务 3：SSE 流式出口（站 6 主体，全栈体感）

**做什么**
1. 后端：`GET /api/chat/stream`（SSE），消费 `agent.streamEvents()`
   —— ⚠️ **必须复用 `OutboundFilter` 的三条规则**，不能另写一套过滤
2. 前端：`EventSource` / `fetch` + ReadableStream → 打字机效果
3. 前端 store 加 `streaming` 状态

**怎么验证（这里有个必须踩的坑）**
> **站 4 已经挖出过同一个坑**：站 3 的脱敏中间件只改写了 `AgentResultEvent`，
> 流式出口把原手机号直出了。**修复方式是「按块缓冲 + 块结束整段脱敏 + 流末兜底 fail-closed」。**
>
> 本次做 SSE 时**必须先写一个「流式出口不得出现原始手机号」的回归测试**，
> 而不是写完再补 —— 这正是「能力只接在了被测试的那条路上」这个教训的用法。

- 后端单测：SSE 帧序列的形状（开始 / 增量 / 结束 / 错误）
- 后端单测：**流末兜底** —— 流被截断时也不能漏脱敏
- 前端单测：增量拼接 → 最终文本 == 同步路径的文本（**两条出口必须一致**）

---

### 任务 4：RAG 知识检索

**做什么**
1. 用 `rag-simple` 扩展件 + `KnowledgeRetrievalTools`（**绕开废弃的 `Knowledge`**）
2. 一份真实的知识库（电商售后政策，Markdown）
3. Agent 挂上检索工具

**怎么验证**
- 单测：检索命中 / 不命中两条路径（**不依赖真实 embedding 模型** → 用确定性假检索）
- 真机：问一个只有知识库里才有的问题，答案要引用知识库内容

---

## 四、每一步的「完成判据」（不许含糊）

| 任务 | 判据 |
|---|---|
| Redis 持久化 | ① 单测证明 CAS 语义正确 ② 两个实例共享数据 ③ 装配快照不变 ④ 真机重启后记忆还在 ⑤ 文档写清框架边界 |
| Docker + CI | ① 本机 build + compose 起得来 ② CI 命令本地等价跑通 ③ 镜像里没有 `.env` |
| SSE 流式 | ① 流式与同步**文本一致** ② **流式不漏脱敏**（先写测试） ③ 前端有打字机 |
| RAG | ① 检索命中/不命中双路径有测试 ② 真机答案引用知识库 |

> **判据全部可复现**：每条都写明「用哪条命令能验证」。
> 这与 agent-mvp 一贯的「假模型 + 不联网 + 不烧 token」纪律一致。

---

## 五、明确不做（避免摊大饼）

| 不做 | 理由 |
|---|---|
| 多租户 / admin 控制台 | 站 7，工程量最大，6 天做不完整；面试讲「框架真空区」更划算 |
| WebSocket 接入 | 站 4 已结清：SSE 没有受理回执、幂等命中前端看不出来。**但那是客服场景的结论**，本项目是 demo，SSE 够用 |
| K8s / Helm | 硬凑会被追问崩；Docker + compose 已经能回答「云原生」 |
| AG-UI 适配 | 框架有扩展件，但那是另一个方向的产物，与本项目「心智模型」主线不符 |
| 前端引入 UI 库 | 现在手写 CSS 够用；面试看的是**交互完成度**，不是组件库 |

---

## 六、风险与对策

| 风险 | 影响 | 对策 |
|---|---|---|
| **Redis 扩展 2.0.5 引入后与 core 2.0.5 版本冲突** | 编译失败 | BOM 统一管版本；先 `mvn dependency:tree` 验证，再写代码 |
| **本机没有运行中的 Redis 容器** | 真机验证做不了 | Docker 可用（29.3.0），`docker run redis` 即可；**单测必须能在无 Redis 时也跑**（用 Testcontainers 或跳过） |
| **SSE 又一次漏脱敏** | 面试演示当场翻车 | **先写回归测试再写实现**（站 4 的教训） |
| **6 天做不完四件** | 面试没有成品 | 顺序已按优先级排；**做到第 3 件就能停**（前 3 件已覆盖 JD 硬缺口） |
| **简历改了但项目没跟上** | 面试问细节露馅 | 简历改动**等对应任务落地后再做**（尤其 RAG 那条） |

---

## 七、产出物清单（面试时能拿出来的东西）

```
agent-mvp/
├── Dockerfile                    ← 多阶段构建（非 root，.env 不入镜像）
├── docker-compose.yml            ← app + redis
├── .dockerignore                 ← 挡 .env / target / node_modules
├── .github/workflows/ci.yml      ← 后端 + 前端 + 镜像三道门禁（零 secret）
├── src/main/java/com/example/mvp/
│   ├── config/MvpStateStoreConfig.java   ← 站 5：按 profile 选状态存储
│   ├── ChatStreamController.java         ← 站 6：SSE 出口
│   └── agent/RedisRealCheck.java         ← 站 5 真机验证程序
├── mvp-web/src/
│   ├── api/sse.ts                ← 站 6：SSE 帧解析（增量，纯函数）
│   ├── api/chatStream.ts         ← 站 6：流式客户端
│   └── store/chat.ts             ← 站 6：打字机状态机
├── docs/learning/agentscope-java-boundary-checklist.md  ← 追加站 5/6 实测结论
└── docs/interview/                      ← 本轮：调研 + 简历评估 + 本路线图
```

---

## 八、执行中实际踩到的六个坑（比计划更有价值）

> 这一节是本轮最该记住的东西 —— **计划写得再对，也比不上一条实测出来的坑。**

### 坑 1：`new RedisAgentStateStore.builder()` 编译不过

javac 报「找不到符号：**类** builder」—— 措辞是「类」不是「方法」。
原因：`new X.builder()` 里 javac 把 `builder` 解析成**被实例化的类型**。
正确写法是 `RedisAgentStateStore.builder()`（**不加 `new`**）。

> **诊断技巧**：javac 的错误措辞会误导。同一段代码里
> 「找不到符号：类 builder」实际含义是「这个 token 被当成了类型名解析」，
> 而不是「方法不存在」。**最小复现比读错误信息快得多** ——
> 我用 `javac` 单独编译 3 行探针，5 分钟定位。

### 坑 2：两个 `AgentStateStore` Bean ⇒ 启动直接失败

自建的 `InMemoryAgentStateStore` 带 `@Component` ⇒ 无条件注册；
新加的选型层也产出一个 ⇒ 两个候选。
**修法**：去掉 `@Component`，由选型层统一创建。
**「谁创建哪个实现」只由选型层决定** —— 站 3「治理装配唯一入口」纪律在状态存储侧的对应物。

### 坑 3：切到 Redis 后 `State` 必须能被 Jackson 双向往返

| 缺什么 | 报错 |
|---|---|
| public getter | `InvalidDefinitionException: No serializer found ... no properties discovered` |
| 无参构造器 | `MismatchedInputException: cannot deserialize from Object value` |

**内存版完全不会暴露这个约束**（它直接存对象引用）。
⇒ **「换实现后行为一致」这句话是有代价的**，这是本轮唯一一处「换实现改变了约束」。

### 坑 4：「中文一律 400」差点被我误判成 Jackson 大版本问题

真机验证时 `POST /api/chat` 传英文能通、传中文一律 400。
我一度判定是「Boot 4 用 Jackson 3，而项目注册了 Jackson 2 的 `ObjectMapper`」，
**并把 `JacksonConfig` 改成了 Jackson 3**。

**A/B 对照推翻了这个判断**：改前 / 改后 / **改动前的原始版本**三者行为**完全一致** ——
说明 400 跟我的改动无关，是**原本就存在**的现象。

**真因**：Windows Git Bash 的 `curl -d` 把中文按**本地编码**发送（不是 UTF-8 字节）；
`curl --data-binary @file` 或 Python 的 UTF-8 请求体立刻就通。

> **教训：「只有中文出错」不等于「服务端编码器版本不对」。**
> 客户端实际发出的**字节序列**要先确认过，再去怀疑服务端。
> 我把 `JacksonConfig` 改回了原样 —— 它本来就没 bug，改它反而偏离了 customer_work 的对照口径。
> 这个误判与更正也写进了 `JacksonConfig` 的注释里。

### 坑 5：SSE 帧解析不能用「找最后一个空行」

一个 chunk 可能切在帧中间；CRLF 换行时帧尾是 `\r\n\r\n`，
用 `lastIndexOf('\n\n')` 会切错位置 ⇒ 丢帧/重复帧。
**正确做法**：解析器返回 `{frames, rest}`，**按字符偏移推进**，残余留给下一块。

### 坑 6：`mvn -o`（离线）会把新加的传递依赖卡住

加了 `agentscope-extensions-redis` 后，redisson 传递引入 netty 4.2.20 的三个构件本地没有，
`-o` 离线模式直接失败，报「Cannot access aliyun-public in offline mode」。
**联网跑一次即可补齐**（Spring Boot 4.1.3 管理的 netty 版本恰好也是 4.2.20.Final，**并无版本冲突**）。

### 坑 7：★ 差点留下一段「凭推理写」的 UI 代码，被实测推翻

我按 CSS 推理认为顶栏在窄屏会溢出（`flex: 0 0 auto` + `white-space: nowrap`），
**加了一条「窄屏隐藏会话号」的断点**。用浏览器实测三档宽度（390 / 360 / 320px）：
**全部不溢出** —— 因为 `.brand` 的 `min-width: 0` 让 flex 正确收缩了品牌名。

**断点已撤掉**，核对工具留在 `mvp-web/narrow-check.html`
（**只在 dev server 可见**，生产构建不含 —— 避免把内部核对工具带进交付产物；
访问方式 `npm run dev` 后开 `http://localhost:5176/narrow-check.html`）。

> 这条与坑 4（误判 Jackson）是同一类错误的两个版本：
> **坑 4 是「误判问题存在」，坑 7 是「误判问题不存在」** ——
> 后者更危险，因为它会往仓库里塞一段「看起来更专业」的代码。
> **写完 UI 改动必须做一次真实测量**，不能只靠读 CSS。

---

## 九、与面试的衔接（每件东西怎么讲）

| 做完的东西 | 面试里怎么讲（一句话） |
|---|---|
| Redis 持久化 | 「框架的扩展件把版本 CAS 和 Lua 原子写都写好了，我没有自造轮子；我验证的是**换实现后装配层无感**」 |
| Docker + CI | 「测试全用假模型，CI 不需要任何密钥、零烧 token —— 这让**门禁可以真正常驻**」 |
| SSE 流式 | 「我第一版实现的流式出口漏了脱敏，**是站 4 的联调发现的**；修复后先写回归测试再改实现」 |
| RAG | 「框架把 `Knowledge` 标了 `forRemoval`，我绕开它走 `KnowledgeRetrievalTools` + `RAGMode.AGENTIC`」 |

> 这四句合起来回答了官网 FAQ 那个必问题：
> **「你在申请和面试中如何使用 AI 工具？」**
> —— AI 写代码，我做**边界核实 + 契约守卫 + 回归测试 + 事实复现**。
