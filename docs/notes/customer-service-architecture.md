# 智能客服项目 —— 结构规划（2026-12-07 定）

> 目标：以 **Spring MVC** 重构出一个「可上线的智能客服系统」，
> 基础设施全部 docker compose 编排，参照**苍穹外卖**的数据库容器起法。
> 分层与模块结构参照 **ragent**（你熟悉的项目）与 **customer_work**（业务参照）。
>
> **本文档的所有技术事实均已核实**（javap 反编译 / 目录实地勘察 / 依赖树），
> 不是照抄任何一方。

---

## 〇、三个参照物各自的贡献（明确边界，不混）

| 参照物 | 借鉴什么 | **不**借鉴什么 |
|---|---|---|
| **苍穹外卖**（截图） | **基础设施编排**：devops 分组、`sky-mysql`(mysql:8.0, 3306:3306)、`sky-redis`(redis:7-alpine, 6379:6379) 的命名与端口约定 | 其业务代码 |
| **ragent** | **工程骨架**：多模块划分、`framework` 放全局基础设施、`controller/request` + `controller/vo` + `dao/entity` + `dao/mapper` + `service` + `service/impl` 的分层、Spring MVC 的写法 | 其 Postgres/RocketMQ/MinIO 那一整套（对本项目过重） |
| **customer_work** | **业务语义**：智能客服的能力边界（会话、工具、记忆、落库、审计、转人工、CSAT…） | 其 WebFlux 技术栈与 2 千多个测试的规模 |
| **agent-mvp** | **已验证的资产**：22 个后端类 + 12 个前端文件（治理中间件链、装配层、SSE 出口、打字机前端） | 其「单模块框架边界学习」定位 |

---

## 一、★ 关键技术事实：改 MVC 的真实成本（已核实）

这是**整个重构里唯一有技术风险的地方**，先讲清楚：

### 1.1 框架底层是 Reactor，与 WebFlux 无关

```java
// io.agentscope.core.agent.CallableAgent
default Mono<Msg> call(Msg msg, RuntimeContext ctx);
default Mono<Msg> call(Msg msg);

// io.agentscope.core.agent.StreamableAgent
default Flux<Event> stream(Msg msg, StreamOptions options);
```

`javap` 实测：`agentscope-core` 的 jar 里**没有任何 servlet / mvc / jakarta 相关类**
⇒ **框架不管 Servlet 侧**。

### 1.2 结论：MVC 完全可行，桥接点只有两处

| 需求 | WebFlux 写法 | **Spring MVC 写法** | 成本 |
|---|---|---|---|
| 同步问答 | `Mono<Msg>` 直接返回 | `Mono<Msg>.block()` 或 `.subscribe()` + 收集 | ⚠️ **必须 `subscribeOn(boundedElastic())`** |
| 流式输出 | `Flux<ServerSentEvent>` 直接返回 | **`SseEmitter` + `flux.subscribe(...)` 手动推** | 需要写一个桥接类 |

> ⚠️ **`.block()` 的坑（agent-mvp 已经踩过一次，注释里有记录）**：
> WebFlux 下在 Netty event-loop 上 `block()` 直接炸；
> MVC 下虽然不会炸 event-loop，但**会占住 Tomcat 工作线程** ——
> 模型调用耗时 3~30 秒，占满就等于服务不可用。
> **正解：把 Agent 调用放到独立线程池（`boundedElastic` 或自建业务线程池），MVC 线程只等结果。**

### 1.3 框架的中间件链与 MVC 无冲突

`MiddlewareBase` 是**纯接口 + Reactor**，不依赖 Servlet ⇒
**agent-mvp 已验证的 4 个治理中间件（脱敏/拦截/审计/工具审计）可以原样平移**。

---

## 二、模块结构（参照 ragent，裁剪到本项目体量）

```
customer-service/                        ← 新项目根
├── pom.xml                             父 POM（dependencyManagement + modules）
│
├── cs-framework/                       ← 全局基础设施层（对应 ragent/framework）
│   ├── exception/                      AbstractException / ClientException / ServiceException
│   ├── errorcode/                      BaseErrorCode + 各域错误码枚举
│   ├── convention/                     Result<T> 统一响应
│   ├── web/                            GlobalExceptionHandler / 全局异常
│   ├── interceptor/                    登录态、幂等键、追踪 ID 拦截器
│   ├── aspect/                         AOP：操作日志、耗时统计、幂等
│   ├── database/                       MyBatis-Plus 配置 + MetaObjectHandler
│   └── mybatis/                        分页插件、TypeHandler
│
├── cs-agent/                           ← Agent 能力层（本项目核心）
│   ├── core/agent/                     Agent 装配（AgentFactory）
│   ├── core/governance/                治理中间件链 + order 契约
│   ├── core/memory/                    短期记忆（Redis）+ 长期记忆
│   ├── core/tool/                      工具集 + 权限
│   ├── core/rag/                       知识库检索
│   ├── core/model/                     模型装配（可热替换）
│   └── core/outbound/                  出站过滤（同步/流式共用同一套规则）
│
├── cs-system/                          ← 业务域：会话与消息
│   ├── controller/request/             入参 DTO
│   ├── controller/vo/                  出参 VO
│   ├── dao/entity/                     PO
│   ├── dao/mapper/                     MyBatis-Plus Mapper
│   ├── service/ + service/impl/        业务逻辑
│   └── converter/                      PO ↔ VO
│
├── cs-business/                        ← 业务域：订单 / 退款 / 知识库
│   └── （结构同上，按 order / refund / knowledge 分包）
│
├── cs-bootstrap/                       ← 启动模块（对应 ragent/bootstrap）
│   ├── Application.java
│   └── resources/                      application.yml + Flyway 迁移
│
├── cs-web/                             ← 前端（Vue 3 + TS + Vite + Pinia）
│
├── deploy/
│   ├── docker-compose.yml              ← 基础设施编排（参照苍穹外卖）
│   ├── mysql/                          initdb 脚本（建库建表）
│   └── Dockerfile
│
└── docs/
    ├── architecture/                   架构与边界说明
    └── learning/                       框架边界实证（沿用 agent-mvp 的方法论）
```

### 2.1 为什么这样分（每层的职责一句话）

| 模块 | 职责 | 依赖方向 |
|---|---|---|
| `cs-framework` | 与业务无关的横切能力（异常/响应/拦截/AOP/ORM 配置） | **不依赖任何业务模块** |
| `cs-agent` | Agent 通用能力（装配/治理/记忆/工具/RAG/出站） | 只依赖 framework |
| `cs-system` / `cs-business` | 具体业务域 | 依赖 agent + framework |
| `cs-bootstrap` | 启动与装配 | 依赖全部业务模块 |
| `cs-web` | 前端 | 通过 HTTP 调 bootstrap |

> **依赖方向是单向的**：`framework ← agent ← business ← bootstrap`。
> 这条纪律是「不乱」的根本保证 —— 上层可以依赖下层，**反向依赖一律禁止**。

### 2.2 包内分层（ragent 的惯例，落地到每个业务域）

```
com.example.cs.<domain>/
├── controller/            入口，只做参数校验与调用 service
│   ├── request/           入参（XxxRequest）
│   └── vo/                出参（XxxVO）
├── service/                接口
│   └── impl/               实现
├── dao/                    数据访问
│   ├── entity/             PO（表映射）
│   └── mapper/             Mapper（MyBatis-Plus）
├── dto/                    内部传输对象
├── converter/              PO ↔ VO 转换
├── constant/               常量与枚举
└── (exception 放 framework，不在业务域内散落)
```

> ⚠️ **异常类的归属**：**技术性异常**（参数非法、权限不足、资源不存在）→ `cs-framework/exception`；
> **业务异常**（订单已退款、退款超期）→ 放在**对应业务域**的 `exception` 包内，
> 但**必须继承 framework 的 `AbstractException`** ⇒ 全局处理器能统一捕获，业务域又保持自治。

---

## 三、基础设施编排（参照截图里的苍穹外卖起法）

截图事实：`devops` 分组下有 `sky-redis`（redis:7-alpine，6379:6379）与 `sky-mysql`（mysql:8.0，3306:3306）。

本项目的对应编排（**命名沿用同一套风格**）：

```yaml
# deploy/docker-compose.yml
services:
  # —— MySQL 8.0（对应 sky-mysql）——
  mysql:
    image: mysql:8.0
    container_name: cs-mysql
    environment:
      MYSQL_ROOT_PASSWORD: ${MYSQL_PASSWORD:-123456}
      MYSQL_DATABASE: customer_service
    ports: ["3306:3306"]
    volumes:
      - mysql-data:/var/lib/mysql
      - ./mysql/init:/docker-entrypoint-initdb.d:ro   # 建库建表脚本
    healthcheck:
      test: ["CMD", "mysqladmin", "ping", "-h", "localhost", "-p${MYSQL_PASSWORD:-123456}"]
      interval: 10s
      timeout: 5s
      retries: 10

  # —— Redis 7（对应 sky-redis，用 alpine 版）——
  redis:
    image: redis:7-alpine
    container_name: cs-redis
    command: ["redis-server", "--requirepass", "${REDIS_PASSWORD:-123456}"]
    ports: ["6379:6379"]
    volumes: [redis-data:/data]
    healthcheck:
      test: ["CMD", "redis-cli", "-a", "${REDIS_PASSWORD:-123456}", "ping"]
      interval: 10s
      timeout: 5s
      retries: 5

volumes:
  mysql-data:
  redis-data:
```

### 3.1 与苍穹外卖的差异（有意为之，不是漏了）

| 项 | 苍穹外卖 | 本项目 | 理由 |
|---|---|---|---|
| Redis 密码 | 无 | **有** | agent-mvp 的 Redis profile 已验证带密码场景更接近生产 |
| 额外中间件 | 无 | **无** | ragent 那套（PG/RocketMQ/MinIO/Nacos/XXL-Job）对本项目**过重** |
| 命名 | sky-* | **cs-*** | 本项目前缀，避免与本机其它容器冲突 |

> **刻意不引入的东西**（每个都有代价）：
> Nacos（配置中心 —— 本项目配置量小，`application.yml` + 环境变量足够）、
> XXL-Job（调度 —— 首版无定时任务）、
> MinIO（对象存储 —— 首版无文件上传）、
> PostgreSQL+pgvector（RAG 向量库 —— 首版用 `InMemoryStore`，框架自带）。
>
> **每个多加一个中间件 = CI 和本地各多一个失败点。** customer_work 的 CI 就踩过
> 「MinIO 镜像某天拉不到 ⇒ 一条测试都没跑 ⇒ 红灯被误当成代码回归」。

---

## 四、数据库表设计（智能客服最小集）

参照 customer_work 的业务实体，裁剪到最小可用：

| 表 | 作用 | 关键字段 |
|---|---|---|
| `cs_session` | 会话 | user_id / session_id / 渠道 / 状态 / 落库时间 |
| `cs_message` | 消息 | session_id / 角色 / 内容 / 结束原因 / token 用量 |
| `cs_order` | 订单（工具的真实数据源） | order_no / 状态 / 金额 / 收货信息 |
| `cs_refund` | 退款 | order_no / 金额 / 状态 / 审批人 |
| `cs_knowledge` | 知识库（RAG） | 标题 / 内容 / 向量 / 来源 |
| `cs_audit_log` | 审计（治理留痕落库） | 会话 / 动作 / 详情 / 时间 |

> ⚠️ **`cs_order` 的存在很关键**：agent-mvp 的 `OrderTools` 现在是**假数据**
> （按订单号末位判断状态）。接了 MySQL 之后，工具查的是**真实表** ——
> 这正是「智能客服最基础的功能」的落点，也是从 demo 到系统的关键一步。

---

## 五、跨 WebFlux → MVC 的迁移清单（agent-mvp 资产平移）

| agent-mvp 的类 | 新归属 | 改动 |
|---|---|---|
| `MvpAgentFactory` | `cs-agent/core/agent/AgentFactory` | 改名 + 按 ragent 惯例分包 |
| `MvpGovernanceAssembler` + 4 个中间件 | `cs-agent/core/governance/` | 原样平移（**框架无 Servlet 依赖**） |
| `OutboundFilter` | `cs-agent/core/outbound/` | 原样平移，**同步与 SSE 共用** |
| `MvpStateStoreConfig` | `cs-agent/core/memory/` | 保留 profile 切换 |
| `SwappableModel` / `ModelConfig` | `cs-agent/core/model/` | 原样平移 |
| `OrderTools` | `cs-business/order/service/` | **假数据 → 真表查询**（新增 Mapper） |
| `ChatController` | `cs-system/controller/` | **MVC 改造** |
| `ChatStreamController` | `cs-system/controller/` | **SSE 改造：WebFlux 返回 Flux → MVC 用 SseEmitter** |
| `MvpMiddlewareOrders` | `cs-agent/core/governance/` | 原样平移 |
| 前端 12 个文件 | `cs-web/src/` | 原样平移（**HTTP 接口不变**） |

### 5.1 SSE 桥接（唯一需要新写的部分）

```java
// cs-system/controller/ChatStreamController
@PostMapping("/api/chat/stream")
public SseEmitter stream(@RequestBody ChatRequest request) {
    SseEmitter emitter = new SseEmitter(0L);   // 0 = 不超时
    // ⚠️ Agent 调用必须离开 MVC 工作线程 —— 模型调用可能耗时数十秒
    agentFactory.create(userId, sessionId)
        .streamEvents(message, ctx)
        .transform(OutboundFilter::textDeltas)
        .subscribeOn(Schedulers.boundedElastic())   // ← 关键：不占 Tomcat 线程
        .subscribe(
            delta -> emitter.send(SseEmitter.event().name("delta").data(payload)),
            error -> emitter.completeWithError(error),
            () -> emitter.complete());
    return emitter;
}
```

> ⚠️ **两条纪律**：
> ① `subscribeOn(boundedElastic())` **不能省** —— 否则 Tomcat 工作线程被模型调用占住；
> ② **出站过滤仍是同一个 `OutboundFilter`** —— 不能因为换了 MVC 就另写一套过滤规则
> （customer_work 踩过「非流式漏过滤、原文直出」的坑）。

---

## 六、测试纪律（沿用 agent-mvp 的方法论，不打折）

| 要求 | 理由 |
|---|---|
| 单测**不联网、不烧 token** | CI 零 secret 零失败点 |
| 假模型 + 假 embedding | 同上 |
| **每加一条出口就要有针对它的治理断言** | 站 4 踩过「治理只接在一条路上」 |
| 真机验证走浏览器 | 站 6 踩过「按推理写 UI，被实测推翻」 |
| 结论必须可复现 | 边界清单里的每条都带命令 |

---

## 七、明确不做（避免摊大饼）

| 不做 | 理由 |
|---|---|
| Nacos / XXL-Job / MinIO / PG+pgvector | 每个都是额外的失败点，首版不需要 |
| 多租户 / admin 控制台 | customer_work 有，但那是成熟期的事 |
| 转人工工单流 / CSAT / 主动推送 | 首版只做「问答 + 工具 + 记忆 + 落库 + 审计」 |
| 前端引入 UI 库 | 现有手写 CSS 够用 |

---

## 八、与对外讲解的关系（这才是这个项目的真正目的）

对着深度赋智 Atoms「全栈开发实习生」JD 逐条对：

| JD 要求 | 本项目对应 |
|---|---|
| 全栈研发全流程 | 多模块 + 前后端 + compose 编排 |
| 前端开发与优化 | Vue 3 + TS + 流式打字机 |
| 后端架构、高性能、可扩展、安全 | Spring MVC + 分层 + 异常/拦截/AOP |
| 熟悉数据库与 API 设计 | MySQL 8.0 + MyBatis-Plus + 统一 Result |
| 云原生与 CI/CD | Dockerfile + compose + GitHub Actions |
| 对 AI/LLM/Agent 有认知 | AgentScope Java 装配 + 治理中间件 + 记忆 + RAG |

**并且这个项目能直接回答官网 FAQ 那个必问题**：
「你在实际工作中如何使用 AI 工具？」
→ **AI 写代码，我负责判它对不对** —— 门禁、契约守卫、边界清单、假模型测试、真机验证。

---

## 九、待你确认的三个决策

见问卷。**确认后立刻开工**，按这个顺序：

1. **骨架**（多模块 + compose + 分层包 + 异常/拦截/AOP + 一条跑通的对话链路）
2. **平移** agent-mvp 资产（含 SSE 的 MVC 桥接）
3. **接真数据**：`cs_order` 表 + `OrderTools` 从假数据改成真表查询
4. **补 RAG**：MiniMax embedding 适配器 + 知识库
5. **CI 与文档**：门禁 + 架构文档 + 边界清单
