# 站 9 —— 会话存储 / 鉴权 / 并发 / 记忆 / 上下文：调研与规划

> 采集日期：2026-12-08
> **本文档的事实分两类，标注清楚来源**：
> - **【实测】** javap 反编译 / 浏览器 / 真机跑过
> - **【读码】** 读 customer_work 源码得出的结论（未跑过）
>
> 目的：在动手前把「customer_work 怎么做的」「框架给了什么」「我们要写什么」三件事分清。

---

## 〇、一句话结论

> **customer_work 的做法是「框架给能力、starter 做装配、app 做编排」三层分离，
> 每个能力都有 `memory` / `jdbc` 双实现，按配置切换。
> 我们照这个形状做，但只做本项目真正需要的那几件。**

---

## 一、customer_work 是怎么做的（【读码】）

### 1.1 会话消息落库：`chatlog` 域

```
data/chatlog/
├── ChatMessage            领域对象
├── ChatMessageStore       ★ 存储 SPI（接口）
├── InMemoryChatMessageStore   默认实现（进程内）
├── MybatisChatMessageStore    生产实现（MyBatis-Plus）
├── ChatLogService         业务服务
├── ChatLogConfig          ★ 按 store-mode 选实现
├── entity/ChatMessageDO   表映射
└── mapper/ChatMessageMapper
```

**`ChatMessageStore` 接口（4 个方法）**：

```java
ChatMessage append(ChatMessage message);                       // 追加，返回回填主键的副本
Optional<ChatMessage> findByMessageId(String messageId);      // 按业务消息号精确查
List<ChatMessage> findBySession(String sessionId, Long beforeId, int limit);  // 游标翻页
List<ChatMessage> findByTicket(String ticketId, Long beforeId, int limit);
```

**`ChatMessageDO` 字段**（表 `cw_chat_message`）：

| 字段 | 作用 |
|---|---|
| `id` | 自增主键 —— **同时是游标**（`beforeId` 取更早的） |
| `messageId` | 业务消息号（幂等/归属校验用） |
| `sessionId` / `ticketId` | 归属 |
| `senderType` / `senderId` | 谁发的（USER / ASSISTANT / AGENT） |
| `content` | 正文 |
| `createdAtMs` | 时间戳 |
| `answerEvidence` | **随正文同次保存的答复信息**（结束原因、引用来源、任务计划、检索来源） |

> ★ **`answerEvidence` 这个设计值得学**：它把「答复正文」与「答复的证据」**同次保存**，
> 而不是分散在几张表里。
> 我们的 `cs_message` 已有 `finish_reason` / token 列，但**没有引用来源** ——
> 等 RAG 落地时要补（`cs_knowledge` 的检索命中应当随消息一起存）。

**选实现的方式（`ChatLogConfig`）**：

```java
@Bean
@ConditionalOnMissingBean(ChatMessageStore.class)
public ChatMessageStore chatMessageStore(properties, ObjectProvider<ChatMessageMapper> mapperProvider) {
    if (StoreModes.isJdbc(mode)) return new MybatisChatMessageStore(mapperProvider.getObject());
    return new InMemoryChatMessageStore();   // 默认：进程内，重启不保留
}
```

> **与我们 `MvpStateStoreConfig` 是同一个形状** —— 站 5 已经这么做了，这里沿用。

### 1.2 会话串行锁：`infra/lock`

**`InMemorySessionLock`**（进程内，按会话串行）：

```java
public Releasable acquire(String sessionId) {
    Entry entry = locks.compute(sessionId, (k, existing) -> {
        Entry e = existing == null ? new Entry() : existing;
        e.users++;                       // ★ 等待者计数
        return e;
    });
    try {
        if (!entry.semaphore.tryAcquire(waitSeconds, TimeUnit.SECONDS)) {
            releaseEntry(sessionId);
            throw new SessionLockTimeoutException(sessionId);
        }
    } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        releaseEntry(sessionId);
        throw new SessionLockTimeoutException(sessionId);
    }
    return () -> { entry.semaphore.release(); releaseEntry(sessionId); };
}

/** 使用者计数减一，归零即摘除条目。 */
private void releaseEntry(String sessionId) {
    locks.compute(sessionId, (k, existing) -> {
        if (existing == null) return null;
        existing.users--;
        return existing.users <= 0 ? null : existing;   // ★ 归零即移除
    });
}
```

> ★★ **这段代码解决了一个真实的内存泄漏**（注释里写明了）：
> 「原来每见一个新 sessionId 就往 Map 里放一个 Semaphore 且永不移除，
> 长期运行会把会话数累积成内存泄漏」。
> **「按等待者计数 + 归零即摘除」是会话锁的正确写法** —— 我们实现并发上限时必须照做，
> 否则「每个用户最多 5 个会话」这个 Map 会随用户数无限增长。

**分布式版本**：`DistributedLockConfig`（Redis）。本项目首版用进程内即可
（单实例），但**接口要留出来**（`SessionLock` 接口 + 两个实现）。

### 1.3 鉴权：`safety/security`

**`UserJwtService`**（HS256 自签自验，无状态）：

```java
this.signingKey = Keys.hmacShaKeyFor(sha256(secret));   // ★ 对配置密钥做 SHA-256 派生
this.expireMs = hours * HOUR_MS;                        // 默认 168 小时 = 7 天
```

> ★ **为什么要 `sha256(secret)`**：注释写得很清楚 ——
> 「为避免过短密钥触发 jjwt 的 `WeakKeyException`，
> 统一把配置密钥做 SHA-256 摘要派生出 256bit 定长签名密钥
> （既满足 HS256 强度要求，又不对运维配置的密钥长度做硬约束）」。
> **这是「配置友好」与「算法强度」的折中**，我们照做。

**JWT claims**：`username` / `nickname` / `tenant` / **`userSessionEpoch`**

> ★★ **`userSessionEpoch` 是「踢人」的关键**：它让「当前用户已签发的所有 JWT 立即失效」成为可能
> （`revokeSessions(userId)`）。无状态 JWT 原本做不到「让某个用户的旧令牌失效」，
> 加一个 epoch 版本号比对即可。**我们做鉴权时应该带上这个能力**，
> 否则「退出登录」只能清客户端的 token，服务端无法强制失效。

**密码**：`BCryptPasswordEncoder`（Spring Security 的 `PasswordEncoder`）。

**端点划分**：
- `/api/customer/auth/**` —— 注册 / 登录（**公开**）
- `/api/customer/user/**` —— 需登录态（由 `UserAuthWebFilter` 校验）
- `/me` —— 在控制器内**手动验签**（因为它不在 `/user/**` 之下）

### 1.4 ⚠️ customer_work **没有**单用户会话数上限

全量搜索 `maxSession` / `MAX_SESSION` / `sessionLimit` / `maxConcurrent` / `concurrentSession`：**零命中**。

> **所以「一个用户最多并发 5 个会话」是本项目的新需求，不是照抄。**
> customer_work 只有「单会话串行锁」（同一会话的请求排队），
> **没有「单用户跨会话的并发上限」**。
> 这两件事是**不同的东西**：
> - **单会话串行**：同一个 sessionId 的并发请求排队（防止同一份对话状态被并发写坏）
> - **单用户并发上限**：一个 userId 最多 N 个会话同时在生成（控制模型调用额度）

---

## 二、框架（AgentScope 2.0.5）给了什么（【实测】javap）

### 2.1 短期记忆：`Memory` 接口（5 个方法）

```java
public interface io.agentscope.core.memory.Memory {
    void saveTo(AgentStateStore store, String userId, String sessionId);
    void loadFrom(AgentStateStore store, String userId, String sessionId);
    void addMessage(Msg msg);
    List<Msg> getMessages();
    void deleteMessage(int index);
    void clear();
}
```

`InMemoryMemory` 是框架给的实现。

> ★ **`saveTo` / `loadFrom` 把「记忆」与「状态存储」接在一起** ——
> 这意味着**记忆的持久化不需要我们自己做**，它跟着 `AgentStateStore` 走。
> 站 5 已经把 Redis 状态存储接上了 ⇒ **短期记忆已经能跨重启保留**（已真机验证多轮对话记忆）。

### 2.2 长期记忆：`Builder` 上的三个格子

```java
Builder.longTermMemory(LongTermMemory)          // ← 注意：LongTermMemory 本体标了 forRemoval
Builder.longTermMemoryMode(LongTermMemoryMode)  // AGENT_CONTROL / STATIC_CONTROL / BOTH
Builder.longTermMemoryAsyncRecord(boolean)
```

`LongTermMemoryMode` 三个值：

| 模式 | 含义 |
|---|---|
| `AGENT_CONTROL` | 模型自己调工具写/读长期记忆 |
| `STATIC_CONTROL` | 框架自动注入（只读），写入靠别处 |
| `BOTH` | 两者都开 |

> ⚠️ `memory.LongTermMemory` **在 2.0.5 仍标 `forRemoval`**（站 5 已实测确认）。
> **但 `Builder.longTermMemory(...)` 这个格子仍然接受它** ——
> 「实现一个被标废弃的接口」没有障碍（站 5 已结清这条）。
> 真正的绕开方式是走 `LongTermMemoryTools` + `StaticLongTermMemoryHook`。

### 2.3 上下文模型

`Builder` 上**没有** `maxContextTokens` / `compaction` 这类格子（实测 grep 零命中）。
上下文压缩在 **`agentscope-harness`** 的 `HarnessAgent` 里（站 5 已记录），
`ReActAgent` 本身不做压缩。

> **这是「上下文模型」这一轮要面对的事实**：
> - 用 `ReActAgent` ⇒ 上下文只靠 `maxIters` 与模型自身的窗口，**不会自动压缩**
> - 要压缩 ⇒ 换 `HarnessAgent`（带上下文压缩），或自己写裁剪中间件
>
> 记忆里的经验适用：**裁剪 vs 压缩的阈值、失败回退**，
> 但那是 ragent 项目的实现，本项目要重新决定。

---

## 三、本项目要写什么（与 customer_work 的差异）

| 能力 | customer_work | 本项目 | 差异 |
|---|---|---|---|
| 消息落库 | `cw_chat_message` + SPI 双实现 | `cs_message`（已有表）+ 同样双实现 | 表字段更少（无 ticket） |
| 会话锁 | 按会话串行 + 引用计数回收 | **同样** + **新增单用户并发上限** | ★ 上限是新需求 |
| 鉴权 | BCrypt + JWT + `userSessionEpoch` | **同样** | 不做多租户（`tenant` claim 砍掉） |
| 长期记忆 | 走框架 `LongTermMemory` | **先不做**（框架接口已废弃一半） | 见下方理由 |
| 上下文压缩 | `HarnessAgent` | **先不做**，记录为待办 | 需要先量出真实的上下文增长 |

### 3.1 为什么「长期记忆」这一轮先不做

三个理由：

1. **框架接口标了 `forRemoval`**，走它意味着「依赖一个明说要删的 API」；
2. **本项目的对话是单轮工具调用为主**（查订单），长期记忆（用户偏好、历史摘要）
   收益不明显 —— **先做能验证价值的东西**；
3. **短期记忆已经能跨重启保留**（站 5 实测过多轮记忆），这已经解决了「会话记忆」的核心诉求。

> 等 RAG 与会话落库完成后，如果确实需要「用户偏好跨会话记住」，
> 再用 `LongTermMemoryTools`（非废弃）那条路做。

### 3.2 「上下文模型」这一轮先不做的理由

**`ReActAgent` 不做上下文压缩**（实测：Builder 上无相关格子）。
要压缩只有两条路：换 `HarnessAgent`，或自己写裁剪中间件。

**但现在没有数据支撑该怎么做**：本项目的对话很短（查订单 1~2 轮工具调用），
**上下文根本没到需要压缩的程度**。
**先量出真实的上下文增长，再决定裁剪/压缩策略** —— 否则就是凭空加复杂度。

---

## 四、待你确认的三个决策

见问卷。**确认后按这个顺序落地**：

1. **鉴权**：注册/登录端点 + BCrypt + JWT（含 `userSessionEpoch` 踢人能力）+ 拦截器验签
2. **会话落库**：`ChatMessageStore` SPI + memory/jdbc 双实现 + 游标翻页
3. **并发上限**：单会话串行锁（照抄引用计数回收）+ 单用户并发上限（新增）
4. **前端**：登录页 + token 存取 + 401 处理 + 会话列表（有了落库才有列表）
5. **记忆/上下文**：记录为待办，等有数据再定

### 4.1 已知要处理的连带改动（【读码】+【实测】）

| # | 位置 | 现状 | 要改成 |
|---|---|---|---|
| 1 | `ChatController.DEMO_USER_ID` | 硬编码 `"demo"` | 从 JWT 取真实 userId |
| 2 | `ChatStreamController.DEMO_USER_ID` | 同上 | 同上 |
| 3 | `mvp-web/src/api/chatStream.ts` | 不带 `Authorization` | 加 header + 处理 401 |
| 4 | `OrderService` | `@ConditionalOnProperty(mvp.datasource.enabled)` | 新的 user/session bean **也要同样门控**，否则两种启动形态会不一致 |
| 5 | `cs_session` / `cs_message` 表 | 缺 owner / messageId / 游标索引 | 按 `ChatMessageDO` 的形状补列 |
| 6 | `GlobalExceptionHandler` | 已有兜底 | 补 401 分支（未登录/令牌过期要 401 而非 200+code） |

> ⚠️ **第 6 条要特别注意**：现有设计是「HTTP 200 + body.code 表达业务失败」，
> 但**未登录必须是 401** —— 前端要靠它触发跳登录页。
> 「两套码混用是前端最常见的坑」这条纪律在这里要反向应用：
> **业务失败用 200+code，鉴权失败用 401**。
