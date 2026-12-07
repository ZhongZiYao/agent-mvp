# agent-mvp —— AgentScope Java 单模块最小 Agent

用能跑的代码，把「一个 Agent 从装配到出站」这条链路走通。

**定位**：AgentScope Java 单模块 Agent 示例工程，后端 Spring Boot + WebFlux，前端 Vue 3。

**技术栈**：AgentScope Java 2.0.5 · Spring Boot 4.1.3 · Java 21 · WebFlux
**前端**：Vue 3.5 + TypeScript 6 + Vite 8 + Pinia 2
**持久化**：Redis（框架扩展件，自带版本 CAS）· Docker 多阶段构建 · GitHub Actions
**测试**：后端 84 条 + 前端 24 条全绿，全部用假模型，不联网、不烧 token

---

## 一、现在实现了什么

### Agent 装配（`MvpAgentFactory`）

一个 `ReActAgent`，装 11 个零件：

| 零件 | 作用 |
|---|---|
| `OpenAIChatModel`（`SwappableModel` 包装） | 模型接入，可运行时热替换 |
| `Toolkit` + `OrderTools` | 工具定义与调用（`@Tool` / `@ToolParam`，schema 由框架生成） |
| `MvpGovernanceAssembler` | 治理唯一入口：中间件链 + 冲突策略 + `contextFor` |
| `permissionContext` | 框架 `PermissionEngine` 的权限判定 |
| `InMemoryAgentStateStore` | 短期记忆（会话状态） |
| `modelExecutionConfig` / `maxIters` / `enablePendingToolRecovery` | 执行参数与中断恢复 |
| `describe()` | 导出装配快照，供 `GET /api/assembly` 查看 |

### 治理（4 个自写中间件 + 1 个框架自带）

| 中间件 | order | 作用 |
|---|---|---|
| `AuditTrailMiddleware` | 150 | 审计留痕 |
| `RedactionMiddleware` | 125 | 出站脱敏（按 text block 整段缓冲） |
| `InputGuardMiddleware` | 120 | 入站拦截，命中即短路 |
| `ToolAuditMiddleware` | 100 | 工具调用审计 |
| `FinalAnswerFilterMiddleware` | 框架自带 | 最终答复过滤 |

order 数值只决定执行顺序（框架按 `order()` 降序重排），定义在 `MvpMiddlewareOrders`。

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

单栏**流式**对话：Vue 3 + Pinia 状态机 + 手写 CSS。24 条 vitest 用例钉住状态流转与 SSE 解析。

---

## 二、待实现

按优先级：

1. **知识检索（RAG）** —— 知识库挂载 + 检索注入（绕开已标 `forRemoval` 的 `rag.Knowledge`，
   走 `KnowledgeRetrievalTools` + `RAGMode.AGENTIC`）。
2. **真实业务数据** —— `OrderTools` 现在是假数据，需要接到真实订单/退款数据源。
3. **MCP 工具接入** —— 通过 `toolkit.registerMcpClient` 挂外部工具。
4. **接入层工程** —— 鉴权、幂等、多租户、后台管理。
5. **多 Agent 编排** —— 站 7 的框架真空区（core 有 `SubagentEventBus`，无编排器）。

---

## 三、怎么跑

### 后端

```powershell
Set-Location '<到 agent-mvp 的路径>'
$env:JAVA_HOME='D:\Program Files\JAVA\jdk-21'
$env:Path="$env:JAVA_HOME\bin;$env:Path"

mvn -B clean test          # 84 条，全用假模型，不联网
mvn -B clean package       # 产出 target/agent-mvp-0.1.0-SNAPSHOT.jar

# 接真模型：项目根目录建 .env（从 .env.example 复制）
#   MINIMAX_API_KEY=你的key
mvn -B spring-boot:run     # 起在 8088
```

`application.yml` 用 `spring.config.import: optional:file:.env[.properties]` 导入密钥，文件不存在也能启动（只是没 Key）。

接口：

```
POST /api/chat         {"message":"我的订单 SO202611250001 到哪了？"}
                       {"sessionId":"demo-demo","message":"我刚才问的是哪个订单？"}
POST /api/chat/stream  同上，但返回 SSE：event:delta / event:done / event:error
GET  /api/assembly
```

> ⚠️ **Windows Git Bash 的 `curl -d` 会把中文按本地编码发送**（不是 UTF-8）⇒ 服务端回 400。
> 用 `curl --data-binary @file.json` 或 Python 的 UTF-8 请求体。**这是客户端的问题，不是服务端。**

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
npm run test       # vitest run，24 条
npm run build      # vue-tsc -b && vite build
```

### Docker + CI

```powershell
docker build -t agent-mvp:ci .        # 多阶段构建：build 阶段跑测试，runtime 只带 jar
docker compose up                     # app + redis，密钥从 .env 注入，不进镜像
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
│   │   ├── OutboundFilter             出站过滤
│   │   ├── RedisRealCheck             站 5 真机验证程序（连真 Redis）
│   │   └── SimpleAgentFactory         裸版最小 Agent（对照用）
│   ├── config/                        ModelConfig · ModelConfiguration · AgentProperties
│   │                                  · JacksonConfig · MvpStateStoreConfig（站 5 选型层）
│   ├── ChatStreamController           站 6：SSE 出口
│   └── model/                         SwappableModel（模型热替换）
├── src/main/resources/application.yml
├── src/test/java/com/example/mvp/    16 个测试类 / 84 条
├── src/test/http/mvp-api.http
├── mvp-web/                         前端（流式对话 / 24 条测试）
│   └── narrow-check.html            窄屏布局核对工具（仅 dev server 可见，不进生产构建）
├── Dockerfile                       多阶段构建（非 root，.env 不入镜像）
├── docker-compose.yml               app + redis
├── .github/workflows/ci.yml         后端 + 前端 + 镜像三道门禁（零 secret）
└── scripts/                         check-minimax.ps1 · mock_openai.py
```

装配层全部手写：`Model` bean、中间件链、权限上下文、状态存储、装配快照逐项自己装配，
每一步都对应一处的框架边界。**持久化不自造**——框架扩展件已给 Redis 实现（自带 Lua 级版本 CAS）。
