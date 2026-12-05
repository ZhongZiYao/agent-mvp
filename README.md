# agent-mvp —— AgentScope Java 单模块最小 Agent

用能跑的代码，把「一个 Agent 从装配到出站」这条链路走通。

**定位**：demo / 学习工程。不是生产系统——没有鉴权、幂等、多租户、后台管理。

**技术栈**：AgentScope Java 2.0.5 · Spring Boot 4.1.3 · Java 21 · WebFlux
**前端**：Vue 3.5 + TypeScript 6 + Vite 8 + Pinia 2
**测试**：后端 55 条 + 前端 7 条全绿，全部用假模型，不联网、不烧 token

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

- `OutboundFilter` —— AgentScope 事件流 → 用户可见正文的三条规则（纯函数，有测试）。当前同步出口不经过它，留着等流式加回来时直接用。
- `POST /api/chat` —— 同步对话一条路，`{"sessionId"?, "message"}` → `{"sessionId", "reply"}`。
- `GET /api/assembly` —— 看这个 Agent 身上到底装了什么。

### 前端（`mvp-web`）

单栏同步对话：Vue 3 + Pinia 状态机 + 手写 CSS。7 条 vitest 用例钉住状态流转。

---

## 二、待实现

按优先级：

1. **流式出口** —— SSE/WS 接回 `agent.streamEvents()`，让 `OutboundFilter` 上场，同时恢复打字机效果。
2. **真实业务数据** —— `OrderTools` 现在是假数据，需要接到真实订单/退款数据源。
3. **短期记忆持久化** —— `InMemoryAgentStateStore` 换成 MySQL/Redis 实现（`AgentStateStore` 接口不变）。
4. **知识检索（RAG）** —— 知识库挂载 + 检索注入。
5. **MCP 工具接入** —— 通过 `toolkit.registerMcpClient` 挂外部工具。
6. **接入层工程**（demo 刻意不做）—— 鉴权、幂等、多租户、后台管理。

---

## 三、怎么跑

### 后端

```powershell
Set-Location '<到 agent-mvp 的路径>'
$env:JAVA_HOME='D:\Program Files\JAVA\jdk-21'
$env:Path="$env:JAVA_HOME\bin;$env:Path"

mvn -B clean test          # 55 条，全用假模型，不联网
mvn -B clean package       # 产出 target/agent-mvp-0.1.0-SNAPSHOT.jar

# 接真模型：项目根目录建 .env（从 .env.example 复制）
#   MINIMAX_API_KEY=你的key
mvn -B spring-boot:run     # 起在 8088
```

`application.yml` 用 `spring.config.import: optional:file:.env[.properties]` 导入密钥，文件不存在也能启动（只是没 Key）。

接口（无鉴权）：

```
POST /api/chat        {"message":"我的订单 SO202611250001 到哪了？"}
                      {"sessionId":"demo-demo","message":"我刚才问的是哪个订单？"}
GET  /api/assembly
```

`src/test/http/mvp-api.http` 里每条都写好了，IDEA 里点绿三角就能跑。

### 前端

```powershell
Set-Location '<到 agent-mvp 的路径>\mvp-web'
npm install --no-audit --no-fund
npm run dev        # http://localhost:5176（proxy → 8088）
npm run test       # vitest run，7 条
npm run build      # vue-tsc -b && vite build
```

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
│   │   ├── InMemoryAgentStateStore    短期记忆
│   │   ├── OutboundFilter             出站过滤
│   │   └── SimpleAgentFactory         裸版最小 Agent（对照用）
│   ├── config/                        ModelConfig · ModelConfiguration · AgentProperties · JacksonConfig
│   └── model/                         SwappableModel（模型热替换）
├── src/main/resources/application.yml
├── src/test/java/com/example/mvp/    13 个测试类 / 55 条
├── src/test/http/mvp-api.http
├── mvp-web/                         前端（同步对话 / 7 条测试）
└── scripts/                         check-minimax.ps1 · mock_openai.py
```

装配层全部手写，**不用官方 `agentscope-spring-boot-starter`**——它只给 3 个 bean（`Memory` / `Toolkit` / `ReActAgent`）且不提供 `Model` bean，手写才看得出边界在哪。
