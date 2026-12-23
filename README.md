# agent-mvp —— AgentScope Java 单模块最小 Agent

用能跑的代码，把「一个 Agent 从装配到出站」这条链路走通。

**定位**：AgentScope Java 单模块 Agent 示例工程，后端 Spring Boot + WebFlux，前端 Vue 3。

**技术栈**：AgentScope Java 2.0.5 · Spring Boot 4.1.3 · Java 21 · Spring MVC（站 7 从 WebFlux 换掉）
**前端**：Vue 3.5 + TypeScript 6 + Vite 8 + Pinia 2 + Element Plus（站 9）
**持久化**：PostgreSQL 17 + pgvector（业务库与向量库同库）· Redis（框架扩展件，自带版本 CAS）· Docker 多阶段构建 · GitHub Actions
**测试**：后端 483 条 + 前端 85 条（客服端 60 + 管理台 25）全绿，全部用假模型，不联网、不烧 token

> 📌 **现状总览与差距清单**（2026-12-12 重做）：`docs/notes/agent-mvp-status-and-gaps.md`
> —— 已完成工作（分 9 个模块）+ 与 ragent / customer_work 的逐项差距 + 建议顺序。
> ⚠️ 下面「二、待实现」是**早期版本**，以那份总览为准。

---

## 一、现在实现了什么

### Agent 装配（`MvpAgentFactory`）

一个 `ReActAgent`，装 11 个零件：

| 零件 | 作用 |
|---|---|
| `OpenAIChatModel`（`SwappableModel` 包装） | 模型接入，可运行时热替换 |
│   │   ├── OrderTools                 业务工具（查 cs_order 真表）
| `MvpGovernanceAssembler` | 治理唯一入口：中间件链 + 冲突策略 + `contextFor` |
| `permissionContext` | 框架 `PermissionEngine` 的权限判定 |
| `InMemoryAgentStateStore` | 短期记忆（会话状态） |
| `modelExecutionConfig` / `maxIters` / `enablePendingToolRecovery` | 执行参数与中断恢复 |
| `describe()` | 导出装配快照，供 `GET /api/assembly` 查看 |

### 治理（9 个自写中间件 + 1 个框架自带）

| 中间件 | order | 作用 |
|---|---|---|
| `AuditTrailMiddleware` | 150 | 审计留痕（最外 ⇒ 出站看到的是最终发出的内容） |
| `RedactionMiddleware` | 125 | 出站脱敏（按 text block 整段缓冲 + 尾部保持） |
| `FactGroundingMiddleware` | 124 | 数字接地校验（比脱敏更内 ⇒ 先修正、后脱敏） |
| `InputGuardMiddleware` | 120 | 入站拦截，命中即短路 |
| `ToolGuardMiddleware` | 118 | 工具入参护栏（执行前改写入参） |
| `LoopGuardMiddleware` | 115 | 循环守卫（只观测不改写） |
| `UserMemoryMiddleware` | 111 | 长期记忆注入（人设之后、第一条用户消息之前） |
| `ContextCompactionMiddleware` | 110 | 整轮上下文预算（裁剪 + 压缩，见下） |
| `ToolAuditMiddleware` | 100 | 工具调用审计 |
| `FinalAnswerFilterMiddleware` | 框架自带 | 最终答复过滤 —— **默认不挂**（它会把 delta 缓冲到整轮结束，打字机效果全没了） |

order 数值只决定执行顺序（框架按 `order()` 降序重排 ⇒ 数值越大越靠外），定义在 `MvpMiddlewareOrders`。

### 长期记忆（站 32 阶段二，写侧；对齐 ragent）

**跨会话记什么、怎么记、什么时候不记**——一条发言进来，后台判一次「有没有值得长期记住的事实」。

| 部件 | 作用 |
|---|---|
| `memory/LongTermMemoryJudge` | 裁决器：调模型判「什么值得记」（只输出 action/targetId/content） |
| `memory/LongTermMemoryLearner` | 学习器：五道写入门禁 + 增量游标 + CAS 提交 |
| `memory/LongTermMemoryEdit` | 编辑计划：判重 / 防重复指向 / 容量淘汰 |
| `memory/LongTermMemoryLock` | 用户级锁（**正确性靠游标 CAS，不靠锁**） |
| `cs_long_term_memory` | 记忆表（**不进** DAO 过滤白名单 ⇒ 用户隔离在 SQL 层自动生效） |

★ 站 32 阶段九：**游标**挂在 `ChatSessionService#recordUser`（入口，消息落库之前），
**后台学习**挂在 `ChatSessionService#recordAssistant`（**轮次结束**）——
同步出口与 SSE 出口的**汇合处** ⇒ 两条路天然都覆盖。
默认关（抽取要调一次模型）；开启：`MVP_LONG_TERM_MEMORY_ENABLED=true`。

**读侧（阶段三）**：`agent/middleware/UserMemoryMiddleware`（order 111）把记忆块插在
**人设之后、第一条用户消息之前**，一次对话只读一次库（快照缓存进 `RuntimeContext`）；
`GET/DELETE /api/memories` + H5「我的长期记忆」面板 ⇒ **用户可见可删**
（记忆是从用户自己的话里抽的，用户看不到也删不掉就是「系统偷偷记着用户说过的话」）。

**相关性召回**（阶段三补）：按当前问题挑该注入哪几条记忆 ⇒ 打分复用检索侧的 IDF 加权
（同一个 `BigramMatcher.bigrams` 切分）；判定是「命中 ≥2 个 gram，**或**单个 gram 但它是稀有词」
—— ★ 第一版「命中 1 个就算」被真机日志抓到两个误召回（问「寄中通」召回「寄顺丰」、
问「发票抬头」召回「收货地址」，共同 gram 是「邮政」「杭州」）⇒ 会把**互相矛盾**的记忆喂给模型。

**三方对比**（ragent / customer_work / agent-mvp）：`docs/notes/long-term-memory-3way-comparison.md`
—— agent-mvp 抄对了「记忆怎么记、怎么用」，但**没抄「记忆怎么合规」**
（customer_work 有同意/保留期/导出/撤回四件套，缺一件就是上线前的合规硬伤）。

**「记住这件事」工具**（阶段五）：`remember_memory` —— 模型在对话里判断「用户明确要求记住」时
**当场**调它写入（0 延迟），而不是干等后台抽取 10~40 秒。
★ 对齐 ragent 的 `flush_memory` 与 customer_work 的框架 `recordToMemory` ⇒ 三家都有「模型当场写」这条路。
★ 工具**始终注册**：模型看不见它时它只会说空话；看得见但被拒绝时它会**如实说「当前无法保存」**。

**清空 vs 在飞抽取的竞态**（阶段六）：清空时**同时把游标推进到当前水位**
⇒ 正在飞行的后台抽取提交时 CAS 必然失败 ⇒ 记忆不会被写回来。
（实测修复前「清空后又被写回 2 条」，修复后 45 秒仍是 0 条。）

**端到端演示**：`scripts/demo_long_term_memory.py`（一条命令跑完「记录 → 跨会话召回 → 删一条 → 清空」四个环节，
输出即证据）+ 3 分钟讲稿 `docs/notes/long-term-memory-demo-script.md`（含口播稿与故障预案）。

**合规与生命周期**（阶段四，抄 customer_work + ragent）：**清空全部记忆**（用户一句自然语言就能擦除）、
**保留期 90 天 + 定时清理**、**用户可见可删**（列表 / 逐条删 / H5 面板）、
裁决提示词的**两条红线**（不记指令 / 记抽象形态）。
★ 站 32 阶段十：**用户级「记忆开关」已下线**（长期记忆默认永远开着；用户控制的是「看与删」）。
★ 其中「不记指令」修掉了一个真实风险：原提示词鼓励记「以后都…」这类话
⇒ 用户能把指令永久写进记忆，而记忆每次都被注入 ⇒ 永续越权通道。

**默认口径**：预算 `context-window-chars` 默认 **100000**（MiniMax 1M 窗口下宽裕）；
注入口径 = **全量注入**（ragent 口径：长期记忆的量不大，全量带进去**不会漏**）。
★ 站 32 阶段八已**删掉分类与召回**（`category` 标签、身份类无条件注入、IDF 召回）——
  量大时再按 Mem0/Zep 的「Search → Rerank → Construct」扩展。

**两条写入路径的分工**（阶段九 / 九.5，对齐 ragent 的 `REPLY_TO_MESSAGE_ID`）：
记忆有**两条写入路径**（工具当场写 / 后台裁决写），都会拿到同一条发言 ⇒ 会重复写。
★ 工具把**本轮消息的业务消息号**记进 `source_message_id`（来源可追溯）。
★ **后台不再跳过工具处理过的消息** ⇒ 工具只记了消息里的一件事时，**另一件由后台补上**
  （宁可多记，不能漏记）；重复由「同一件事不写两遍」的内容判重挡住。
★ 关键配套：后台学习的触发点必须落在**轮次结束**（否则它在本轮工具写入之前就开跑）。
★ 后台决策的**来源消息号由模型自己选**，服务端校验它属于本批才写入
  （校验不过 ⇒ 那条来源留空、事实照记 ⇒ 宁可多记也不漏记）。
【实测】一条含两件事的消息 ⇒ 两件事最终都在记忆里；重复条数 ≤ 2；来源逐条核对正确。
详见 `docs/notes/station32-long-term-memory-no-loss.md`。

**默认开启**：`mvp.long-term-memory.enabled` 默认 **true**（要关：`MVP_LONG_TERM_MEMORY_ENABLED=false`）——
抽取在后台异步跑、有 3 条发言的门槛 ⇒ 不挡用户、也不会每次都调模型。

**分类标签**：★ 站 32 阶段八**已删掉**（`V11` 删表）——
原先的「身份 / 偏好 / 约束」分类 + 身份类无条件注入 + IDF 召回，现在统一为**全量注入**：
量不大时全量带进去**不会漏**，分类/召回留到量大时再按 Mem0/Zep 的「Search → Rerank → Construct」扩展。

★ 真机（本地 qwen3:8b）：4 句带偏好的对话 ⇒ 4 条记忆入库；第二次学习「本批=3 条、变更=0 条」
⇒ 增量与判重都生效。详见 `docs/notes/station32-long-term-memory-write.md`。

### 上下文预算（站 32 阶段一，对齐 ragent）

**一个数派生两道门**——换模型只需要改 `mvp.memory.context-window-chars`：

```
一轮上下文总预算（默认 100000 字符，口径含文本/思考/工具调用/工具结果）
     ├─ > 裁剪门(0.5×) ⇒ 把【老工具结果正文】换成占位（纯本地，不调模型，默认开）
     └─ > 压缩门(0.8×) ⇒ 调模型做摘要（花钱，默认关；不成立则退回裁剪）
```

| 类 | 作用 |
|---|---|
| `agent/context/AgentContextChars` | 上下文体量口径（字符数当 token 的粗代理） |
| `agent/context/AgentContextTrimmer` | 工具结果裁剪器（只裁老结果 / 只裁可重取的工具 / 保留配对 id） |

★ 实测：同一个真实会话，**旧口径 966 字符（不过门）vs 新口径 7746 字符（两道门都过）**——
工具结果与思考块是旧口径完全看不见的部分。
详见 `docs/notes/station32-context-budget.md`。

### 出站与接口

- `OutboundFilter` —— AgentScope 事件流 → 用户可见正文的三条规则（纯函数，有测试）。
- `POST /api/chat` —— 同步对话，`{"sessionId"?, "message"}` → `{"sessionId", "reply"}`。
- `POST /api/chat/stream` —— **流式对话（SSE）**，帧协议 `delta` / `done` / `error`。
  与同步出口**共用同一个 `OutboundFilter`**，不另写一套过滤规则。
- `GET /api/assembly` —— 看这个 Agent 身上到底装了什么（含当前用的状态存储实现）。

### 状态存储（站 5）

按 profile 选实现，**装配层对实现完全无感**：

| profile | 实现 | 来源 |
|---|---|---|
| `memory`（默认） | `InMemoryAgentStateStore` | 自建（带真正的版本 CAS） |
| `redis` | `RedisAgentStateStore` | **框架扩展件**，自带 Lua 脚本级版本 CAS |

> 结论：**持久化不用自造**。框架已把三客户端（jedis/lettuce/redisson）、键布局版本、版本 CAS 写好了，
> 本项目只做「选型 + 装配 + 配置」。
> ⚠️ 但切到 Redis 后有个内存版不会暴露的约束：`State` 必须**能被 Jackson 双向往返**
> （public getter + 无参构造器），因为框架用 JSON 落盘。

### 前端（`mvp-web`）

Vue 3 + TypeScript + Vite + Pinia + Element Plus（**零新增依赖**）：
客服端（`mvp-web`）登录 / 单栏**流式**对话 / **长期记忆面板**（看与删，站 32 阶段十）；
管理台（`mvp-admin`）知识库 / **管理看板** / **变更审计** / **账号与角色**。
**124 条** vitest 用例（客服端 78 + 管理台 46）钉住状态流转、SSE 解析、面板回显与看板口径。

★ 管理台**只对管理员（ADMIN）开放**：非管理员在登录这一层就被挡住（且不落本地 token）；
系统里还没有管理员时，**第一个注册的账号自动成为管理员**（判定放在一条 SQL 里 ⇒ 并发下只有一个能成功）。

---

## 二、待实现

> ⚠️ 这份清单写于**早期**（RAG 与长期记忆都还没做）。以
> `docs/notes/agent-mvp-status-and-gaps.md`（2026-12-12 重做）为准。
> 当前状态：**1、2 已完成**；3~5 仍缺。

按优先级：

1. ~~**知识检索（RAG）**~~ —— ✅ **已完成**（站 19~34：混合检索 + RRF + 漏斗三段 + 精排 + 证据闸门 + 管理台 + MQ 异步切块；
   评测分**检索口径**（R@1/@3/@5 + 误召回 + 答案完整率）与**答复口径**（端到端，答复正确率 99.0%）。）
2. ~~**真实业务数据**~~ —— ✅ **已完成**（站 7：`OrderTools` 查 `cs_order` 真表）。
3. **MCP 工具接入** —— 通过 `toolkit.registerMcpClient` 挂外部工具（ragent 有 `AgentMcpClients` + `McpToolProxy` 可对照）。
4. **接入层工程** —— 鉴权 ✅ / 幂等 ❌ / 多租户 ❌ / 后台管理 ✅（知识库 + 管理看板 + 变更审计 + 账号与角色）。
5. **多 Agent 编排** —— 站 7 的框架真空区（core 有 `SubagentEventBus`，无编排器）；★ 用户已定「先不做」。
6. **AG-UI 出口** —— customer_work 有（`customer-channel`），我们没有。
7. **转人工 / 人工审批** —— customer_work 有 `handoff` / `approval` 能力，我们没有。

---

## 三、怎么跑

### 后端

```powershell
Set-Location '<到 agent-mvp 的路径>'
$env:JAVA_HOME='D:\Program Files\JAVA\jdk-21'
$env:Path="$env:JAVA_HOME\bin;$env:Path"

mvn -B clean test          # 296 条，单测全用假模型，不联网、不烧 token
mvn -B clean package       # 产出 target/agent-mvp-0.1.0-SNAPSHOT.jar

# 接真模型：项目根目录建 .env（从 .env.example 复制）
#   MINIMAX_API_KEY=你的key
mvn -B spring-boot:run     # 起在 8088
```

`application.yml` 用 `spring.config.import: optional:file:.env[.properties]` 导入密钥，文件不存在也能启动（只是没 Key）。

**★ 站 24：没有云端额度时，用本机模型跑通全链路（零 Key、零下载）**

```powershell
ollama serve                                        # 本机已有 qwen3:8b 与 bge-m3:latest
$env:MVP_MODEL_BASE_URL='http://127.0.0.1:11434/v1' # 指到本机（回环地址 ⇒ 不需要 API Key）
$env:MVP_MODEL_MODEL='qwen3:8b'
$env:MVP_DATASOURCE_ENABLED='true'
mvn -B spring-boot:run
```

> 本地端点允许没有 Key（本地模型服务不鉴权）；**云端端点漏配 Key 仍然启动即失败**。
> 代价：CPU 上 8B 模型每轮 12~13 s —— 适合离线自测与演示，不是生产延迟方案。
> ⚠️ **MiniMax 额度恢复前，yml 默认的云端端点是不通的** ⇒ 要跑通就带上上面那两个 env。

接口：

```
POST /api/chat         {"message":"我的订单 SO202611250001 到哪了？"}
                       {"sessionId":"demo-demo","message":"我刚才问的是哪个订单？"}
POST /api/chat/stream  同上，但返回 SSE：event:delta / event:done / event:error
GET  /api/assembly
```

### 站 28：知识管理面（上传文档 → 进 RAG）

```bash
docker compose up -d minio rmqnamesrv rmqbroker   # 对象存储 + 消息队列（异步切块）
export MVP_KNOWLEDGE_ENABLED=true                   # ★ 默认关：这个面要两个外部依赖
export ROCKETMQ_NAME_SERVER=127.0.0.1:9876          # 不给 ⇒ 切块自动退回【同步】
mvn -B spring-boot:run
```

- `POST /api/knowledge/documents`（multipart，**仅管理员**）⇒ 立刻返回 PENDING，
  消费端异步完成「解析 → 抽规则 → 落库 → 建索引」⇒ 状态变 READY；
- 规则落进 `cs_knowledge`（**关键词路也查得到**），分块落进 `cs_knowledge_vector`；
- 读侧不变：模型照旧用 `search_policy` 工具检索，答复里带来源文件名。

> ⚠️ **Windows Git Bash 的 `curl -d` 会把中文按本地编码发送**（不是 UTF-8）⇒ 服务端回 400。
> 用 `curl --data-binary @file.json` 或 Python 的 UTF-8 请求体。**这是客户端的问题，不是服务端。**

### 站 10：PostgreSQL + pgvector（真机）

```powershell
docker compose up -d postgres          # PG 17 + pgvector（5432），init 脚本自动建表 + 灌种子数据
$env:MVP_DATASOURCE_ENABLED='true'     # 默认 false —— 不装数据库也能跑起来
$env:MVP_CHAT_LOG_STORE='jdbc'         # 默认 memory
mvn -B spring-boot:run
```

连接信息（本地）：`127.0.0.1:5432`，库 `customer_service`，账号 `postgres` / `123456`。

> ⚠️ 换库不只是改连接串：DDL 方言（`AUTO_INCREMENT`→identity、`ON UPDATE`→触发器）、
> 排序规则语义（`utf8mb4_unicode_ci`→`CITEXT`）、类型映射（`json`→`TEXT`/`jsonb`）都要跟着走。
> 换库前还在 MySQL 上实测踩过一次字符集坑（官方镜像加载 init 脚本时客户端按 latin1 声明字节
> ⇒ 种子数据中文双重编码）—— PG 的数据库编码固定 UTF-8，这类问题从根上消失。
> 详见 `docs/notes/station10-postgres-migration.md`。

### 本地启动配置放在 `.env`（IDEA 里点「运行」也生效）

`spring.config.import` 把 `.env` 当 properties 文件导入，于是这些开关不必靠 shell 环境变量：

```
MVP_DATASOURCE_ENABLED=true   # 数据库装配（OrderService / UserAccountService）
MVP_CHAT_LOG_STORE=jdbc       # 消息落 cs_message
MVP_STATE_STORE=redis         # 短期记忆外置
REDIS_PASSWORD=123456
MVP_JWT_SECRET=...            # JWT 签名密钥（换值 → 旧 token 全部失效）
```

> ⚠️ 这些键对应的属性名是 `mvp.datasource.enabled` / `mvp.chat-log.store` / `mvp.auth.jwt-secret`
> —— **必须写在 `mvp:` 命名空间下**。站 10 之前它们误写在 `spring:` 下，
> 而代码读的是 `mvp.*` ⇒ 开关全部失效；只是因为当时一直用 OS 环境变量启动
> （环境变量源有「下划线→点」映射）才歪打正着。详见
> `docs/notes/station10-postgres-migration.md` 的 5.5 节。

### 站 5：Redis 状态持久化（真机）

```powershell
docker run -d --name agent-mvp-redis -p 6379:6379 redis:7.4-alpine --appendonly yes
$env:MVP_STATE_STORE='redis'      # 默认是 memory
mvn -B spring-boot:run

# 真机验证程序（连真 Redis，8 项断言：版本 CAS / 落盘 / 会话列举）
#   用 java -cp target/classes;<runtime classpath> com.example.mvp.agent.RedisRealCheck
```

> 装配快照 `GET /api/assembly` 里的 `stateStore` 字段会显示当前实现（`InMemoryAgentStateStore` / `RedisAgentStateStore`）。

### 前端

```powershell
Set-Location '<到 agent-mvp 的路径>\mvp-web'
npm install --no-audit --no-fund
npm run dev        # http://localhost:5176（proxy → 8088）
npm run test       # vitest run，60 条
npm run build      # vue-tsc -b && vite build
```

### Docker + CI

```powershell
docker build -t agent-mvp:ci .        # 多阶段构建：build 阶段跑测试，runtime 只带 jar
docker compose up                     # app + postgres(pgvector) + redis，密钥从 .env 注入，不进镜像
```

- `Dockerfile` —— 多阶段；**`.env` 被 `.dockerignore` 挡在镜像外**；运行阶段用非 root 用户。
- `.github/workflows/ci.yml` —— 后端 `mvn test` + 前端 `npm ci && npm test && npm run build` + 镜像构建。
  **零 secret、零烧 token**（测试全用假模型）⇒ CI 可以真正常驻。
- ⚠️ CI **刻意不依赖任何外部容器镜像**（customer_work 踩过「MinIO 镜像失效 ⇒ 一条测试都没跑」的坑）。

### 本地 mock（不发外网、不花钱）

```powershell
python scripts\mock_openai.py 9999
mvn -B spring-boot:run -Dspring-boot.run.arguments=--mvp.model.base-url=http://localhost:9999/v1
```

mock 会把 AgentScope 发出的完整请求体打印出来。

---

## 四、仓库结构

```
agent-mvp/
├── pom.xml                        单模块（Boot 4.1.3 + agentscope-bom 2.0.5 + Java 21）
├── .env / .env.example            密钥（.env 不入库）
├── src/main/java/com/example/mvp/
│   ├── MvpApplication.java            启动类
│   ├── ChatController.java            POST /api/chat
│   ├── AgentAssemblyController.java   GET /api/assembly
│   ├── agent/                         ★ Agent 主体
│   │   ├── MvpAgentFactory            装配层
│   │   ├── MvpGovernanceAssembler     治理唯一入口
│   │   ├── MvpMiddlewareOrders        order 契约
│   │   ├── AuditTrailMiddleware       审计留痕（150）
│   │   ├── RedactionMiddleware        出站脱敏（125）
│   │   ├── InputGuardMiddleware       入站拦截（120）
│   │   ├── ToolAuditMiddleware        工具调用审计（100）
│   │   ├── OrderTools                 业务工具（假数据）
│   │   ├── InMemoryAgentStateStore    短期记忆（自建，带版本 CAS）
│   │   ├── context/                    站 32 阶段一：上下文预算
│   │   │   ├── AgentContextChars       体量口径（文本/思考/工具调用/工具结果）
│   │   │   └── AgentContextTrimmer     工具结果裁剪器
│   │   ├── memory/                     站 32 阶段二：长期记忆（写侧）
│   │   │   ├── LongTermMemoryJudge     裁决器（调模型判「什么值得记」）
│   │   │   ├── LongTermMemoryLearner   学习器（五道门禁 + 增量游标 + CAS）
│   │   │   ├── LongTermMemoryEdit      编辑计划（判重/容量淘汰）
│   │   │   └── LongTermMemoryLock      用户级锁
│   │   ├── UserMemoryMiddleware        站 32 阶段三：长期记忆注入（读侧，111）
│   │   ├── OutboundFilter             出站过滤
│   │   ├── RedisRealCheck             站 5 真机验证程序（连真 Redis）
│   │   └── SimpleAgentFactory         裸版最小 Agent（对照用）
│   ├── config/                        ModelConfig · ModelConfiguration · AgentProperties
│   │                                  · JacksonConfig · MvpStateStoreConfig（站 5 选型层）
│   ├── ChatStreamController           站 6：SSE 出口
│   └── model/                         SwappableModel（模型热替换）
├── src/main/resources/application.yml
├── src/test/java/com/example/mvp/    85 个测试类 / 495 条
├── src/test/http/mvp-api.http
├── mvp-web/                         客服端前端（流式对话 / 60 条测试）
│   └── narrow-check.html            窄屏布局核对工具（仅 dev server 可见，不进生产构建）
├── mvp-admin/                       管理台前端（知识库管理 / 25 条测试）
├── postgres/init/01-schema.sql      PG schema + 种子数据（8 张表，含向量表与 HNSW 索引）
├── Dockerfile                       多阶段构建（非 root，.env 不入镜像）
├── docker-compose.yml               app + postgres(pgvector) + redis
├── .github/workflows/ci.yml         后端 + 前端 + 镜像三道门禁（零 secret）
└── scripts/                         check-minimax.ps1 · mock_openai.py
                                    · annotate_golden_set.py（生成并自校验答复判据）
                                    · e2e_answer_eval.py（端到端答复口径评估 · --rejudge 可只重判）
```

装配层全部手写：`Model` bean、中间件链、权限上下文、状态存储、装配快照逐项自己装配，
每一步都对应一处的框架边界。**持久化不自造**——框架扩展件已给 Redis 实现（自带 Lua 级版本 CAS）。
