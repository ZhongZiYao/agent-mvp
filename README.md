# agent-mvp —— AgentScope Java 落地心智模型（单模块最小可运行 Agent）

> 这个 demo 的**唯一目的**：用能跑的代码，把「一个 Agent 从装配到出站」的每一层摊开，
> 并逐项回答 **AgentScope Java 到底给了什么、哪些必须自己写**。
>
> **它刻意不追求工程完备**：没有鉴权、没有幂等、没有 WebSocket、没有多租户、没有后台管理。
> 那些是**接入层工程**，与「Agent 心智模型」无关。

**技术栈**：AgentScope Java 2.0.5 · Spring Boot 4.1.3 · Java 21 · WebFlux
**前端**：Vue 3.5 + TypeScript 6 + Vite 8 + Pinia 2
**测试**：后端 **55** 条 + 前端 **7** 条全绿，全部用假模型，不烧 token、不联网

---

## 一、保留的六层（这就是「Agent 心智模型」）

```
模型接入      ModelConfig / SwappableModel / AgentProperties
    ↓
Agent 装配    MvpAgentFactory.create()      —— 11 个零件 + describe() 快照
    ├─ Toolkit + OrderTools                → 工具调用 / ReAct 循环
    ├─ MvpGovernanceAssembler.applyTo()    → 中间件链 + order 协商
    ├─ permissionContext()                 → 框架 PermissionEngine
    └─ InMemoryAgentStateStore             → 短期记忆（会话状态）
    ↓
出站过滤      OutboundFilter.textDeltas()   —— AgentScope 事件 → 用户可见正文
    ↓
HTTP 入口     POST /api/chat  +  GET /api/assembly
```

**每一层都对应一个「框架给了什么 / 我们写了什么」的判定**，逐条都有测试钉住。

---

## 二、仓库结构

```
agent-mvp/
├── pom.xml                   单模块（Boot 4.1.3 + agentscope-bom 2.0.5 + Java 21）
├── .env / .env.example       密钥（.env 本地不入库）
├── src/main/java/com/example/mvp/
│   ├── MvpApplication.java       启动类（包扫描，不用 @AutoConfiguration）
│   ├── ChatController.java       POST /api/chat —— 同步一条路
│   ├── AgentAssemblyController.java  GET /api/assembly —— 装配快照
│   ├── agent/                    ★ Agent 心智模型的主体
│   │   ├── MvpAgentFactory           装配层：11 个零件 + describe()
│   │   ├── MvpGovernanceAssembler    治理唯一入口（中间件 + 冲突策略 + contextFor）
│   │   ├── MvpMiddlewareOrders       order 契约（数值 = 执行顺序）
│   │   ├── AuditTrailMiddleware      审计留痕（order 150，最外）
│   │   ├── RedactionMiddleware       出站脱敏（order 125，按 text block 缓冲）
│   │   ├── InputGuardMiddleware      入站拦截（order 120，命中即短路）
│   │   ├── ToolAuditMiddleware       工具调用审计（order 100）
│   │   ├── OrderTools                业务工具（@Tool / @ToolParam）
│   │   ├── InMemoryAgentStateStore   短期记忆（自建 AgentStateStore）
│   │   ├── OutboundFilter            出站过滤三条规则（纯函数）
│   │   └── SimpleAgentFactory        裸版最小 Agent（对照用）
│   ├── config/                   ModelConfig · ModelConfiguration · AgentProperties · JacksonConfig
│   └── model/                    SwappableModel（自建 Model 装饰器：热替换）
├── src/main/resources/application.yml
├── src/test/java/com/example/mvp/   13 个测试类 / 55 条
├── src/test/http/mvp-api.http      IDEA 直接点 ▶ 就能跑
├── mvp-web/                    前端（同步对话，7 条测试）
└── scripts/                    check-minimax.ps1 · mock_openai.py
```

**刻意不用官方 `agentscope-spring-boot-starter`** —— 它只给 3 个 bean
（`Memory` / `Toolkit` / `ReActAgent`），且不提供 `Model` bean。
装配层全部手写才看得出边界在哪。

---

## 三、跑

```powershell
Set-Location '<到 agent-mvp 的路径>'
$env:JAVA_HOME='D:\Program Files\JAVA\jdk-21'
$env:Path="$env:JAVA_HOME\bin;$env:Path"

mvn -B clean test          # 55 条，全用假模型，不联网
mvn -B clean package       # 产出 target/agent-mvp-0.1.0-SNAPSHOT.jar

# 接真模型
$env:MINIMAX_API_KEY='<你的 key>'
mvn -B spring-boot:run
```

起在 `8088`。**没有鉴权**，直接调：

```
POST /api/chat        {"message":"我的订单 SO202611250001 到哪了？"}
                      {"sessionId":"demo-demo","message":"我刚才问的是哪个订单？"}
GET  /api/assembly    看这个 Agent 身上到底装了什么
```

`src/test/http/mvp-api.http` 里每条都写好了，在 IDEA 里点绿三角就跑。

### 起前端

```powershell
Set-Location '<到 agent-mvp 的路径>\mvp-web'
npm install --no-audit --no-fund
npm run dev        # http://localhost:5176（proxy → 8088）
npm run test       # vitest run，7 条
npm run build      # vue-tsc -b && vite build
```

> ⚠️ **vitest 必须在真实路径下跑** —— 通过 junction / 软链路径运行时模块解析会失败。
>
> ⚠️ **`vite.config.ts` 的 proxy 是必需的**：后端零 CORS 配置，前端必须经 Vite dev server 转发 `/api`。
> 后端地址可用 `VITE_API_TARGET` 覆盖。

---

## 四、配置密钥

项目根目录的 `.env`（从 `.env.example` 复制）：

```
MINIMAX_API_KEY=你的key
```

`application.yml` 用 `spring.config.import: optional:file:.env[.properties]` 把它导进来。
`optional:` 前缀保证文件不存在时应用照常启动，只是没有 Key。

---

## 五、这一版砍掉了什么，以及为什么

| 砍掉 | 行数 | 理由 |
|---|---|---|
| 鉴权（`TokenService` / `AuthController` / `AuthWebFilter`） | 261 | 接入层工程，与 Agent 怎么工作无关 |
| 幂等（`ChatDispatchService` 的 clientMsgId / 受理号 / DUPLICATE） | 100 | 同上 |
| WebSocket（4 个类） | 446 | 同上；流式通道带来帧协议、心跳、重连 |
| 会话归属（`SessionIds` 前缀校验） | 59 | 属多租户安全 |
| 前端 WS / SSE / 幂等 UI / 装配面板 / 通道切换 | ~1200 | 同上 |
| `OutboundFilter` 的调用方 | — | 只留同步后 `agent.call()` 不走事件流，**该类保留并测试，等流式出口加回来时直接用** |

**测试从 76 条降到 55 条** —— 删掉的 21 条正是鉴权与幂等的。

**保留的**：`MvpAgentFactory` 装的 11 个零件一个没少
（`permissionContext` / `stateStore` / `modelExecutionConfig` / `maxIters` /
`enablePendingToolRecovery` 全在）—— 它们正是「框架给了什么、我们写什么」这个边界问题的答案。

---

## 六、几个值得记住的框架边界（都有测试钉住）

### ① 中间件挂载顺序 ≠ 执行顺序

框架在 `ReActAgent.Builder#build()` 最后会按 `order()` **降序重排**。
所以：**不要自己预排序**（会被整体覆盖），执行顺序只由 `order()` 决定。

`GracefulShutdownMiddleware` 更特殊 —— 它的 `order()` 是框架默认的 1，
却被 `ReActAgent` 构造函数**硬塞到链首**，不参与 order 协商。
**你注册一个 order=999 的中间件也压不过它。**

### ② `maxRetries` 与 `modelExecutionConfig` 同时设，后者赢

`GenerateOptions.mergeOptions` 是**字段级**合并，而 `executionConfig` 是一个**原子字段**。
`modelExecutionConfig` 一旦非 null，就把 `maxRetries` 推导出来的那个整体替换掉了。
**两个都设 = 只有一个生效，且不报错。**

### ③ 工具参数由框架按 JSON Schema 校验

`@Tool` + `@ToolParam` → 框架自动生成 schema → 用 `networknt json-schema-validator` 校验。
校验失败**工具不执行**，错误以 `tool_result` 回灌给模型让它自己纠正：

```
Error: Parameter validation failed for tool 'query_order_status': : 未找到所需属性"orderId"
```

### ④ ReAct 一次提问 ≠ 一次模型调用

`ToolCallFlowTest` 钉住了消息级真相：第 1 次模型调用 messages=2（system/user）+ tools schema；
第 2 次 messages=4（多了 `assistant[ToolUseBlock]` 和 `tool[ToolResultBlock]`）。
这条直接决定后面所有关于**限流 / 计费 / 缓存**的判断。

### ⑤ 出站脱敏按 text block 缓冲 —— 打字机效果是刻意的代价

`RedactionMiddleware` 不能「每来一个 delta 就脱敏一次」—— 手机号是 11 位数字，
**极可能被切在两个 delta 里**，任何单片都匹配不上正则。
所以它按 text block 整段缓冲、块结束时放出唯一安全 delta。

**代价是打字机效果消失**（正文整块到达）。这是隐私保证优先于逐字延迟的取舍。

### ⑥ 响应式链路里不能 `.block()`

`ChatController` 第一版写的是 `agent.call(...).block()`，在 WebFlux 下直接炸：

```
IllegalStateException: block()/blockFirst()/blockLast() are blocking,
which is not supported in thread reactor-http-nio-2
```

REST 端点跑在 Netty 事件循环线程上。正确写法是
`subscribeOn(Schedulers.boundedElastic())` + 返回值用 `Mono` 表达，**全程不 `.block()`**。

### ⑦ 前端：改原始对象不触发更新

`messages.value.push(rawObj)` 之后，直接改 `rawObj` **值变了但不触发重渲染**。
必须从 `messages.value` 重新读一次（拿到响应式代理）再改。
`chat.test.ts` 最后一条用例就是钉这个的。

---

## 七、排错速查

| 现象 | 根因 | 处理 |
|---|---|---|
| **模型收到 `???? ?? SO202611250001 ????`** | 测试端编码问题，不是应用：PowerShell 5.1 的 `-Body '中文'` 按 ANSI 发送 | 用 `--data-raw` + `charset=utf-8`，或 `-d @file.json`（文件存 UTF-8） |
| **400 Bad Request，且 body 短了几字节** | PowerShell 5.1 剥掉了传给原生 exe 的双引号 | 用 `--data-binary "@file.json"` |
| 500 + 日志 `authorized_error` / `login fail ... (1004)` | Key 不被服务端接受（不是模型 ID 问题） | 跑 `scripts\check-minimax.ps1` 自查 |
| 500 + 日志 `缺少模型 API Key` | 环境变量和 `.env` 都没读到 | 运行配置里写全 `MINIMAX_API_KEY=xxx`；或改 `.env` |
| 启动失败 `No qualifying bean of type 'ObjectMapper'` | **Boot 4 迁到 Jackson 3**（`tools.jackson.*`），自动配置给的是 Jackson 3 的 ObjectMapper | demo 已显式声明 Jackson 2 的 bean（`JacksonConfig`） |
| 500 + `model not found` / 404 | 模型 ID 不在账号可用列表 | 跑自查脚本，照抄 `/v1/models` 返回的 ID 填 `mvp.model.model` |
| `Unable to access jarfile E:\Program` | 路径含空格，`Start-Process -ArgumentList` 不自动加引号 | 自己加：`'"' + $jarPath + '"'` |

### 模型名只配一处

`OpenAIChatModel` 有两个模型名字段，框架用 `mergeOptions` 合并：
请求时的 `GenerateOptions.modelName` 优先，没有则回退到 builder 的。
本 demo 只在 builder 设（`ModelConfig.build()` 的 `.modelName(model)`）。

**最终该填哪个 ID，以 `/v1/models` 返回的列表为准。**

### MiniMax 端点

| 项 | 值 |
|---|---|
| 国内端点 | `https://api.minimaxi.com/v1` |
| 国际端点 | `https://api.minimax.io/v1` |
| Key 环境变量 | `MINIMAX_API_KEY` |
| 长度参数 | 用 **`max_completion_tokens`**（官方已弃用 `max_tokens`） |

---

## 八、本地 mock（不发外网、不花钱，看清真实请求体）

```powershell
python scripts\mock_openai.py 9999
# 另一个终端
mvn -B spring-boot:run -Dspring-boot.run.arguments=--mvp.model.base-url=http://localhost:9999/v1
```

mock 会把 AgentScope 发出的完整请求体打印出来 —— 那是「工具 schema 由框架自动生成」
「system role 完整保留」「`max_completion_tokens` 由 Formatter 转换」这三条的硬证据。
