# 站 7 —— 从 demo 到系统：Spring MVC 改造与真实业务数据

> ⚠️ **站 10 更新**：本文记录的是站 7 当时的形态，存储用的是 **MySQL**。
> 站 10 已换成 **PostgreSQL 17 + pgvector**（业务库与向量库同库），
> 换库过程与踩坑见 `station10-postgres-migration.md`。
> 本文以下内容保留站 7 的历史原貌（作为演进证据）。
>
> 采集日期：2026-12-07

> 采集日期：2026-12-07
> **本文档的每条结论都是实测**（javap 反编译 / 真机启动 / 真实模型调用 / 真实 MySQL 查询），
> 不是照抄文档，也不是凭推理。
> 面试时这份文档是「我把 demo 改造成系统」的完整证据链。

---

## 〇、这一站做了什么（一句话）

> **把 agent-mvp 从「一个 WebFlux 单模块 demo」改造成「一个 Spring MVC 分层工程，
> 工具查的是真实数据库表，基础设施由 docker compose 编排」。**

改造前后：

| | 改造前 | 改造后 |
|---|---|---|
| Web 栈 | WebFlux（Netty + Reactor） | **Spring MVC（Tomcat + Servlet）** |
| 包结构 | 顶层堆 22 个类 | **common / config / controller / exception / interceptor / aspect / dao / service / model** |
| 订单数据 | **假数据**（按订单号末位猜状态） | **查 `cs_order` 真表** |
| 响应结构 | 各接口各返回各的 | **统一 `Result<T>`** |
| 异常处理 | 无 | **全局异常处理器 + 业务异常体系** |
| 请求追踪 | 无 | **拦截器 + traceId + 响应头** |
| 慢操作可见性 | 无 | **AOP 耗时切面** |
| 基础设施 | 只有 Redis | **MySQL 8.0 + Redis 7（compose 编排，参照苍穹外卖）** |

---

## 一、★ 换 Web 栈的真实成本（实测，最有价值的一段）

### 1.1 先说结论：换 MVC 是【划算的】，但有三处必须自己写

框架底层是 Reactor（`call()` 返回 `Mono`、`streamEvents()` 返回 `Flux`），
**换 MVC 并不能甩掉 Reactor** —— 只是把它从「Web 的那一层」挪到「框架调用的那一层」。

**真正需要自己写的只有三处**：

| # | 要写什么 | 为什么框架不写 |
|---|---|---|
| 1 | 同步出口：`subscribeOn(boundedElastic())` + `block(timeout)` | 框架不碰 Servlet 线程 |
| 2 | 流式出口：`SseEmitter` + 手动 `subscribe()` 推帧 | 框架只给 Reactor，不给 Servlet |
| 3 | 桥接测试：`SseFrame` 值对象 | MVC 的 emitter「推出去就没了」，不可回看 |

### 1.2 ⚠️ 最危险的一处：问题从「立刻炸」变成「慢慢坏」

**WebFlux 版**：`agent.call(...).block()` 写在 event-loop 上会**直接炸**：

```
IllegalStateException: block()/blockFirst()/blockLast() are blocking,
which is not supported in thread reactor-http-nio-2
```

**MVC 版**：Tomcat 工作线程**不是** Reactor 的 event-loop，
`block()` **不会抛任何异常** —— 它只是安静地占住线程。
模型调用耗时数十秒 ⇒ 工作线程被占 ⇒ 攒够线程池 ⇒ **整个服务不可用，而且没有任何报错**。

> **这是换栈之后最该记住的一条**：
> **「从会报错变成不会报错」不是问题消失了，是问题变得更难发现。**
> 正确写法：`subscribeOn(Schedulers.boundedElastic())` 把订阅链挪出 Tomcat 线程，
> MVC 线程只等结果；并且**必须有超时**（本项目 60 秒）——
> 超时是「模型侧卡死时线程被永久占住」的唯一兜底。

### 1.3 SSE 的 MVC 写法（实测可用）

```java
@PostMapping(value = "/api/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
public SseEmitter stream(@RequestBody ChatRequest request) {
    SseEmitter emitter = new SseEmitter(0L);          // 0 = 不超时（推理时长不可预估）
    AtomicBoolean finished = new AtomicBoolean(false); // done 只发一次
    StringBuilder accumulated = new StringBuilder();   // 每次请求一份（不能是字段）

    agent.streamEvents(message, ctx)
          .transform(OutboundFilter::textDeltas)      // ★ 复用同一个过滤纯函数
          .subscribeOn(Schedulers.boundedElastic())   // ★ 关键：不占 Tomcat 线程
          .subscribe(
              delta -> send(emitter, SseFrame.delta(delta), accumulated, finished),
              error -> sendError(emitter, error, finished, sessionId),
              ()    -> sendDone(emitter, accumulated, finished, sessionId));
    return emitter;
}
```

**三条纪律**：
1. **Agent 调用必须离开 Tomcat 工作线程**（见 1.2）；
2. **出站过滤仍是同一个 `OutboundFilter`** —— 不能因为换了 Web 栈就另写一套规则
   （customer_work 踩过「早期只有流式做过滤、非流式命中缓存时原文直出」的坑，根因正是两套规则）；
3. **收尾必须做** —— 流结束 / 抛错 / 客户端断开三条路径都要 `emitter.complete()`，
   否则连接一直挂着占资源。

### 1.4 ★ 为什么把「帧」抽成 `SseFrame` 值对象

MVC 的 `SseEmitter` 是「**推出去就没了**」—— 帧一旦 send 就写进响应流，**测试没法回头断言**。
WebFlux 版返回 `Flux<ServerSentEvent>`，测试 `collectList().block()` 就拿到了全部帧。

换到 MVC 后这个「可观测性」丢了。三个选项：

| 选项 | 结论 |
|---|---|
| 反射 `ResponseBodyEmitter` 的私有字段 | ❌ 测试耦合实现细节，Spring 换版本字段名就变 |
| 引 MockMvc 的异步支持（`asyncDispatch`） | ⚠️ 能用，但比被测逻辑本身还长，且违背「零外部依赖」纪律 |
| **把「帧是什么」从「怎么发」里拆出来** | ✅ **`SseFrame` 是自己的值对象，测试直接断言它** |

**这样测的是有意义的地方**：
- `SseFrame` —— 帧的契约（事件名 + 负载），直接断言；
- `OutboundFilter` —— **治理规则的唯一所在**，直接断言（这是「流式不漏脱敏」的真断言点）；
- 端点方法 —— 只断言「返回类型是 `SseEmitter`」。

> 「用户真的看到脱敏后的内容」由**真机浏览器验证**兜底 —— 单测证明不了这件事。

---

## 二、★ Spring Boot 4 拆包踩的三个坑（实测，报错都具有误导性）

Boot 4 把自动配置按技术栈**拆成了独立模块**，坐标不再由主 starter 传递。
**三个坑的报错信息都指向错误的地方**，这是它们难查的原因。

### 坑 1：`spring-boot-starter-aop` 在 Boot 4 里不存在了

```text
'dependencies.dependency.version' for org.springframework.boot:spring-boot-starter-aop:jar is missing
```

- **事实**：Maven Central 上该坐标**止于 3.5.16**，4.x 全部缺失。
- **正解**：直接引 `org.aspectj:aspectjweaver`（AOP 自动配置已并进 `spring-boot` 主模块）。

### 坑 2：JDBC 自动配置被拆走 ⇒ `sqlSessionFactory` 报错

```text
Property 'sqlSessionFactory' or 'sqlSessionTemplate' are required
```

- **事实**：`DataSourceAutoConfiguration` 被移到独立的 `spring-boot-jdbc` 模块，
  **主 starter 不再传递它** ⇒ 整个 `DataSource` 都没被创建。
- **正解**：显式引 `spring-boot-starter-jdbc`。
- **⚠️ 报错为什么误导**：它报在 **Mapper** 上，看起来像 MyBatis-Plus 的问题，
  根因却是「缺一个 starter，DataSource 压根没建」。

### 坑 3：★ MyBatis-Plus 的 starter 有「代际」，Boot 4 必须用 boot4 版

- **事实**：`mybatis-plus-spring-boot3-starter` 在 Boot 4 下**自动配置不加载**。
  用 `--debug` 看条件评估报告：

  ```
  MybatisPlusAutoConfiguration:
     - @ConditionalOnClass found required classes
       'org.apache.ibatis.session.SqlSessionFactory', 'org.mybatis.spring.SqlSessionFactoryBean'
  ```

  条件**没匹配** ⇒ 自动配置被跳过 ⇒ 没有 `SqlSessionFactory`。
  根因是 boot3 starter 传递的 **`mybatis-spring` 3.0.x** 与 Boot 4 不兼容
  （boot4 starter 传递的是 **`mybatis-spring` 4.0.0**）。

- **正解**：`mybatis-plus-spring-boot4-starter`（版本号不变，仍是 3.5.17）。

> **教训**：Boot 4 下凡是带 `spring-boot3-` 前缀的第三方适配包，**都要换成 boot4 版**。
> **「版本号对了、artifactId 错了」照样起不来。**

### 2.4 另一个 Boot 4 坑：类有多个构造器时 Spring 不再自动选

```text
Failed to instantiate [MvpAgentFactory]: No default constructor found
```

- **事实**：Spring 4.3+ 只有**恰好一个**构造器时才自动注入。
  给工厂加了「带 `OrderService`」的构造后，原来的四参构造还在 ⇒ 两个 ⇒ 启动失败。
- **正解**：在要用的那个构造器上标 `@Autowired`（**明确告诉 Spring「用这个」**）。

### 2.5 我的 Mapper 扫描写法

```java
@SpringBootApplication(scanBasePackages = "com.example.mvp")
@MapperScan("com.example.mvp.dao.mapper")
public class MvpApplication { }
```

> ⚠️ **漏了 `@MapperScan` 的症状**：应用能启动，但注入 Mapper 时报
> `No qualifying bean of type 'OrderMapper'`。
> MyBatis-Plus 的 Mapper 是**接口**，普通包扫描扫不到。

---

## 三、★ 「假数据 → 真表」的完整改造（这是从 demo 到系统的关键跨越）

### 3.1 改造前的假数据（必须删掉）

```java
// ★ 这段必须删 —— 它按【订单号末位】编状态
if (orderId.endsWith("1")) return "订单 " + orderId + " 当前状态：已发货，预计明天送达";
if (orderId.endsWith("2")) return "订单 " + orderId + " 当前状态：已退款…";
return "订单 " + orderId + " 当前状态：已付款，等待仓库发货";
```

改造前它还能接受（那本来就是 demo）；**接了真表之后再编就是数据造假**。

### 3.2 改造后的分层

```
controller/           HTTP 入口，只做参数校验与调用 service
service/OrderService  业务逻辑：查表 + 状态翻译
dao/mapper/OrderMapper  MyBatis-Plus BaseMapper
dao/entity/OrderPO    表 ↔ 字段映射
agent/tool/OrderTools  ★ 只做「把模型的话转成服务调用」
```

**关键纪律：业务规则不在工具里。**
工具是「给模型看的接口」，service 是「给代码看的接口」——
两者调用方不同、演进节奏不同，混在一起就会出现「改工具时顺手改了业务规则」。

### 3.3 三个必须处理的现实问题

| # | 问题 | 处理 |
|---|---|---|
| 1 | **没数据库时不能整个应用起不来** | 工厂用 `ObjectProvider<OrderService>`（**可选依赖**），拿不到就传 null 给工具 |
| 2 | **失败要带正确语义** | 订单不存在 = `ClientException`（4xx，用户的问题）；数据库没配好 = `ServiceException`（5xx，我们的问题）。**两者的监控含义完全不同** |
| 3 | **降级要有，但不能骗人** | 没数据源时工具返回「当前未接入订单数据源，无法查询真实状态」——**明确说查不到，比给一个假状态安全得多** |

### 3.4 ⚠️ 收货电话不能在工具里脱敏

工具返回里<b>不</b>加收货电话 —— 出站脱敏由 `RedactionMiddleware` 统一处理。
**在业务层自己脱敏会与中间件脱敏叠加，且审计留痕会记下未脱敏的原文**
（审计中间件在链上比脱敏更内：`order 150 > 125`，脱敏先改写、审计后记录）。

### 3.5 真机验证（真实模型 + 真实 MySQL）

```
=== 查已发货订单 SO202611250001（表里是 SHIPPED）===
您的订单 SO202611250001 已发货，商品为机械键盘（128.00 元），物流单号 SF1234567890，预计明天（12月9日）送达。

=== 查已退款订单 SO202611250004（表里是 REFUNDED）===
订单 SO202611250004 当前状态为**已退款**，退款金额将在 3 个工作日内原路返回。商品是 Type-C 数据线，金额 59.90 元。

=== 查不存在的订单 SO999999999999 ===
查询结果：系统提示该订单不存在，订单号 SO999999999999 无效。
```

> ⚠️ 注意第一条回复里出现了**商品、金额、物流单号** ——
> **这些字段假数据版本根本不可能有**（旧版只按末位返回一句状态）。
> **这就是「真的查了表」的证据**。
> 第三条更关键：**不存在的订单明确说「不存在」，没有编造**。

---

## 四、分层包结构（最终形态）

```
com.example.mvp/
├── common/          Result（统一响应体）· ErrorCode（分段错误码）
├── config/          ModelConfig · AgentProperties · MvpStateStoreConfig · WebMvcConfig
├── controller/      ChatController · ChatStreamController · AgentAssemblyController · SseFrame
├── exception/       AbstractException · ClientException · ServiceException · GlobalExceptionHandler
├── interceptor/     TraceInterceptor · RequestContextHolder
├── aspect/          OperationLogAspect
├── dao/
│   ├── entity/      OrderPO
│   └── mapper/      OrderMapper
├── service/         OrderService
├── agent/           ★ Agent 能力层：装配 / 治理 / 记忆 / 工具 / 出站
└── model/           SwappableModel（模型热替换）
```

### 4.1 异常类的归属规则

- **技术性异常**（参数非法、权限不足、资源不存在）→ `exception/` 包的基类体系；
- **业务异常**（订单已退款、超期）→ 放在**对应业务域**内，但**必须继承 `AbstractException`**
  ⇒ 全局处理器能统一捕获，业务域又保持自治。

### 4.2 拦截器 vs AOP 的分工（我实测后的判断）

| | 拦截器（HandlerInterceptor） | AOP（@Aspect） |
|---|---|---|
| 切什么 | **请求**维度 | **方法**维度 |
| 能拿到 | `HttpServletRequest`（读 header、设响应头） | 方法参数与返回值 |
| 本项目用它做 | **traceId 追踪**（读上游 traceId / 生成 / 写回响应头） | **Service 方法耗时**（超过 1s 打 warn） |

> ⚠️ **AOP 不切 Controller**：SSE 是异步推送的，
> 切 Controller 测出来的耗时里**包含整个响应生命周期**，那个数字没有意义。

### 4.3 全局异常处理的三条纪律

1. **对外只给 message，对内才给堆栈** —— 堆栈里有路径、类名、偶尔还有 SQL；
2. **兜底 handler 必须存在**（`@ExceptionHandler(Exception.class)`）——
   没有它，任何未处理的异常都会以 Spring 默认格式返回（带堆栈的裸 JSON，**前端拿不到错误码**）；
3. **HTTP 状态码与业务码分离** —— HTTP 用 200 + body.code 表达业务失败，
   只有「请求本身不合法」才用 4xx。**两套码混用是前端最常见的坑。**

> 💡 其中第 2 条里的 `HttpMessageNotReadableException` handler **救过一次命**：
> 「传中文一律 400」时，Spring 默认的 400 响应**不带任何业务错误码**，
> 前端只看到 `"Bad Request"` —— 排查时完全不知道是编码问题还是字段问题。

---

## 五、基础设施编排（参照苍穹外卖）

截图事实：`devops` 分组下 `sky-mysql`(mysql:8.0, 3306:3306) 与 `sky-redis`(redis:7-alpine, 6379:6379)。
本机 `E:\Program Files\java_web\cangqiong_complete\.devops\docker-compose.yml` 里是它们的完整定义，
本项目照搬其起法（`mvp-mysql` / `mvp-redis` / `mvp-net` / 独立命名卷 / 健康检查），
并做四处**有意的**改动：

| # | 改动 | 理由 |
|---|---|---|
| 1 | 容器名前缀 `sky-` → `mvp-` | 避免与本机其它容器冲突 |
| 2 | 密钥硬编码 → 环境变量 | 不落文件 |
| 3 | 建表脚本单文件 → `./mysql/init` 目录 | 可放多个脚本 |
| 4 | 去掉 `version: "3.8"` | Compose v2 已废弃该字段（实测告警 "the attribute `version` is obsolete"） |

**真机验证**（6 张表 + 演示数据 + 中文存取）：

```
Tables_in_customer_service
cs_audit_log  cs_knowledge  cs_message  cs_order  cs_refund  cs_session

order_no       status         amount  item_name
SO202611250001 SHIPPED       128.00  机械键盘
SO202611250002 PAID           89.50  无线鼠标
SO202611250003 COMPLETED     299.00  显示器支架
SO202611250004 REFUNDED       59.90  Type-C 数据线
SO202611250005 PENDING_PAYMENT 45.00 鼠标垫
```

> ⚠️ **字符集必须显式 utf8mb4** —— MySQL 默认的 latin1 会让中文知识库内容变乱码，
> 而这种 bug **只在真机读数据时才暴露**。

---

## 六、测试规模与纪律

| 阶段 | 后端 | 前端 |
|---|---|---|
| 站 6 完成时 | 84 | 24 |
| **站 7 改造后** | **85** | **24** |

**站 7 只多了 1 条后端用例**（85 - 84），因为：
- MVC 改造**没有新增业务逻辑**，主要是「换写法」；
- 框架的 5 个治理中间件**一行没改**（`MiddlewareBase` 是纯接口 + Reactor，与 Servlet 无关）；
- `OutboundFilter` 纯函数**一行没改**（两条出口共用）。

> ⚠️ **一条测试跟着业务改了**：站 7 把工具从假数据改成真表，
> 原先断言「工具返回值含『已发货』」的用例失效了。
> 我把它改成**断言机制而非文案**：
> 「输出含订单号」+「输出含『无法查询真实状态』」+「**输出不含任何具体状态**」。
> **断言文案会让「文案改动」伪装成「机制坏了」。**

**纪律不变**：
- 单测不联网、不烧 token（假模型 + 假 store）；
- 每加一条出口就要有针对它的治理断言；
- 真机验证走浏览器（站 6 的教训：按推理写的 UI 代码被实测推翻过）。

---

## 七、面试怎么讲这一站（可直接用）

**一句话版**：

> 我把这个 demo 从「一个 WebFlux 单模块」改造成了「一个 Spring MVC 分层工程」。
> **换栈最大的收获不是技术，是认知** ——
> 同一个错误（阻塞模型调用），在 WebFlux 下会**立刻炸**，
> 在 MVC 下**一声不吭地慢慢拖垮服务**。
> 「从会报错变成不会报错」不是问题消失了，是问题更难发现了。

**三个追问点**：

1. 「为什么不用 WebFlux？」
   → 「AgentScope 的 API 本身就是 Reactor 的（`call()` 返回 `Mono`），
   **换 MVC 并不能甩掉 Reactor**，只是把它从 Web 层挪到框架调用层。
   而 MVC 的拦截器、AOP、参数校验、异常处理是大家熟悉的那一套，协作成本低得多。」

2. 「Boot 4 上踩过什么坑？」
   → 「三个，**报错信息都指向错误的地方**：
   ① `spring-boot-starter-aop` 在 Boot 4 **不存在了**；
   ② JDBC 自动配置被拆到独立模块，少一个 starter 就报 `sqlSessionFactory` 缺失 ——
   **但报错在 Mapper 上，根因是 DataSource 压根没建**；
   ③ MyBatis-Plus 的 starter 有代际，Boot 4 必须用 `boot4` 版，
   用 `boot3` 版的话 `--debug` 会看到 `@ConditionalOnClass` **没匹配**、自动配置被跳过。」

3. 「怎么保证工具不编造数据？」
   → 「**三层**：
   ① 没数据源时工具返回『未接入订单数据源』的明确说明，**不编状态**；
   ② 订单不存在抛 `ClientException`（用户的问题），数据库不可用抛 `ServiceException`（我们的问题）——
   **两者的监控含义完全不同**；
   ③ 真机验证三条：已发货订单要答出**商品、金额、物流单号**（假数据版本根本给不出这些），
   不存在的订单要明确说**不存在**。」

---

## 八、这一站验证了 agent-mvp 的哪条核心纪律

> **「结论都是实测出来的。」**

这一站有**四次**「推理被实测推翻或修正」：

| # | 推理 | 实测 |
|---|---|---|
| 1 | 「换 MVC 后 `block()` 会炸」 | **不会炸**，会静默占住 Tomcat 线程 —— **问题变得更难发现，不是消失了** |
| 2 | 「中文 400 是 Jackson 版本问题」 | **不是**，是客户端没发 UTF-8（上一轮已结清） |
| 3 | 「窄屏会溢出」 | **不溢出**，`.brand` 的 `min-width:0` 让 flex 正确收缩 |
| 4 | 「业务规则写在工具里就行」 | **不行** —— 工具是给模型看的，service 是给代码看的，混在一起迟早出事 |

**每一次都是「写完立刻用浏览器/真机量一遍」发现的** ——
没有一次是靠代码评审或读文档发现的。
