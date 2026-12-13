# 站 35：写侧与消息队列的实测（上传 → MQ → 切块 → 向量 → 检索 → 删除）

> 站 34 补的是**读侧**（端到端答复口径）。本站补**写侧**：管理台上传一个文件，
> 看 RocketMQ 异步切块、向量入库、检索召回、删除清理这条链到底通不通。

---

## 一、先把「MinIO 里那 6 个对象」是谁留下的查清楚

| 事实 | 结论 |
|---|---|
| `cs_knowledge_document` | 0 行 |
| `cs_knowledge` / `cs_knowledge_vector` | 68 / 68（都是种子政策 kb-*，**一致**） |
| MinIO 桶 `mvp-knowledge` | **6 个对象**（Dec 9 的 PDF / docx / md / 3 个 upload-test.md） |

★ **那 6 个对象不是「删除文档」漏删的**（第五节实测：走 `delete()` 四样全清，**MinIO 对象也清掉了**）。
成因写在 `scripts/SeedCorpus.java` 的 `--purge-uploads` 分支里：

```java
// ★ 清测试污染：上传的文档块行 + 对应的文档行（MinIO 对象留着，不删用户文件）
```

★ **时间线对得上**（从评测留档里挖出来的）：

| 时点 | 语料行 | 政策 kb-* | 上传 doc-* | MinIO |
|---|---|---|---|---|
| Dec 9 23:18（armA） | 51 | 51 | **0** | **6 个对象**（Dec 9 06:10~13:03 传的） |
| Dec 10 15:13（armC-shipped） | 75 | 68 | 7 | 同上 |
| 今天 19:41（st33-run1） | 268 | 68 | **200** | 同上 |
| 现在（管理员在管理端移除后） | 68 | 68 | **0** | 6 个 |

⇒ Dec 9 早上传了 6 个文件 → 当天晚些跑了 `--purge-uploads`（**删 DB 行、留对象**）⇒ 从那以后对象就一直躺着。

★ **⇒ 真正的缺口是「无主对象」**：这 6 个对象**管理台里看不见**（文档行没了）
⇒ **没有任何界面能再清掉它们** ⇒ 对象存储只增不减。
（用户已定：**不加清理按钮**；补法是让失败可见 —— 见第六节。）

### ★ 撤回一个说错过的结论

本文初稿写过一个结论：「**孤儿块会被启动重建写进向量表、继续污染检索**」—— **撤回**。
那个场景需要「块行还在、文档行没了」，而**正常路径下两者总是同生共死**
（管理端删除一起删；`--purge-uploads` 也一起删）⇒ 今天 19:00 测到的那 200 块是
**有文档行的正常上传块**（所以才参与检索、才把 top1 顶掉 1~2 条），不是孤儿。

准确表述：「启动重建的 prune 只看**块表自己的 doc_id 集合**，不看文档表 ⇒
这是一处**理论上的不对称**，但**目前没有任何路径能造出这种状态，也没有观测到过**」
⇒ 属于「可以顺手加固的防御性改进」，**不是现存缺陷**。

---

## 二、MQ 的现状（实测）

| 项 | 数值 |
|---|---|
| topic | `mvp-knowledge-chunk`（4 队列） |
| 消费组 | `mvp-knowledge-chunker`（PUSH / CLUSTERING） |
| 历史投递 | 39 条（最后一条 2026-12-10 08:00 —— 那批都消费完了，**零积压**） |
| 重试 topic `%RETRY%mvp-knowledge-chunker` | 12 条历史失败消息，位点已追平 ⇒ **退避重试自愈生效** |
| 消费者容错 | 文档已删 ⇒ **安静跳过**（不刷 16 次退避重试的噪声）；失败⇒抛出⇒RocketMQ 重试，`last_error` 同步落库 |

### ★ 关键配置事实：**「MQ 在跑」需要显式开**

```yaml
mvp:
  knowledge:
    enabled: ${MVP_KNOWLEDGE_ENABLED:false}      # ★ 写侧默认【关】
rocketmq:
  # ★ 故意不给 name-server 默认值 —— 给了它，没起 RocketMQ 就会把应用拖挂
  #   （违背「少一个外部依赖也能跑」）
```

⇒ 没配 `rocketmq.name-server` ⇒ `RocketMQTemplate` Bean 不存在 ⇒
`KnowledgeConfig#chunkTaskDispatcher` 退回**同步切块**（启动日志会打
「未配置 RocketMQ —— 切块改为【同步】执行」）。

### ★★ 一个真踩到的坑：`.env` 里的**键名必须是 Spring 属性名**

【实测，2026-12-13】第一次我把 `.env` 写成环境变量名：

```
ROCKETMQ_NAME_SERVER=127.0.0.1:9876     ← ❌ 无效
```

⇒ 用户重启后启动日志**仍然是**「未配置 RocketMQ —— 切块改为【同步】执行」，
消费组 `mvp-knowledge-chunker` 依旧 **OFFLINE**（#Count 0）⇒ **消费者压根没注册**。

★ **原因**：`.env` 是被 `spring.config.import: optional:file:.env[.properties]`
**当 properties 文件**读的 ⇒ 里面的**键名就是属性名**；
而「`ROCKETMQ_NAME_SERVER` → `rocketmq.name-server`」这种**宽松绑定只对环境变量和命令行参数生效**，
对 properties 文件里的键**不生效**。

★ 同文件里 `MINIMAX_API_KEY` 那几行为什么能用？
因为 **yml 里用 `${MINIMAX_API_KEY:}` 占位符引用它** ⇒ 占位符解析会去查名为
`MINIMAX_API_KEY` 的属性 ⇒ .env 里有这个键就能解析出来。**那是「yml 占位符」，不是宽松绑定。**

★ ⚠️ 也不能在 yml 里写 `name-server: ${ROCKETMQ_NAME_SERVER:}` ——
属性一旦**存在**（哪怕是空串），`@ConditionalOnProperty` 就成立
⇒ 没起 MQ 时反而把应用拖挂 ⇒ **必须让这个属性【不存在】**。

★ **正确的两种启用方式**：

| 方式 | 写法 | 生效机制 |
|---|---|---|
| (a) 真环境变量 | `ROCKETMQ_NAME_SERVER=127.0.0.1:9876`（IDEA 运行配置 / `export`） | Spring 宽松绑定 ✔ |
| (b) `.env` 文件 | `rocketmq.name-server=127.0.0.1:9876` | properties 文件直接就是属性名 ✔ |

【实测】用 (b) 启动（**不 export 任何 MQ 变量**）⇒ 日志打出
「[knowledge] RocketMQ 已接入 —— 切块走【异步】消息通道（topic=mvp-knowledge-chunk group=mvp-knowledge-chunker）」
且消费组 `#Count 1` 在线 ✔

★ **修法（不必改代码、不破坏「少一个依赖也能跑」）**：
应用自己 `spring.config.import: optional:file:.env[.properties]` ⇒
**在仓库根目录的 `.env` 里加一行就够**：

```
ROCKETMQ_NAME_SERVER=127.0.0.1:9876
```

⇒ IDEA 的运行实例**重启后**即生效（`.env` 不进仓库，是本机开发环境）。
【实测，2026-12-13】不带任何 MQ 环境变量启动 ⇒ 日志打出
「[knowledge] RocketMQ 已接入 —— 切块走【异步】消息通道（topic=… group=…）」，
消费组 `#Count 1` 在线 ⇒ **`.env` 这条路径确实生效**。

★ 同时补了**正向启动日志**（之前只有「没配」的那句有日志 ⇒ 配好了反而看不出异步是否生效）：
```
[knowledge] RocketMQ 已接入 —— 切块走【异步】消息通道（topic=mvp-knowledge-chunk group=mvp-knowledge-chunker）
```

---

## 三、写侧完整链路

```
上传（同步、快）                       →  MinIO 存对象 + cs_knowledge_document 落库（PENDING）
   ↓ dispatch(docId, ASYNC)              →  RocketMQTemplate.syncSend(topic, docId)
   ↓ 投递失败不抛                        →  文档留 PENDING，管理台可「重新切块」重发
   ↓ MQ 未受理 / 没配 MQ                 →  当场【同步切块】兜底（功能不缺，只是慢）
消费（异步）  KnowledgeChunkConsumer     →  文档已不存在 ⇒ 安静跳过（不刷重试噪声）
   ↓ runIndex(docId, "mq")              →  解析（MinerU 自建 / Tika）→ 结构感知切块
   ↓ chunkWriter.replace()               →  删旧块 + 写新块（独立 Bean ⇒ @Transactional 真生效）
   ↓ ingestService.ingestDoc()           →  向量 upsert + pruneDoc（先写后删，索引全程可用）
   ↓ 更新文档行                          →  status=READY / FAILED + last_error
删除  adminService.delete(docId)         →  先删向量分块 + 块行 → 再删 MinIO 文件 → 最后删文档行
```

---

## 四、实测：上传 → MQ → 切块 → 向量 → 检索（全部通过）

上传一份带独特数字的探针政策（13 个自然日 / 8.8 元上限 / 换货 4 次）：

| 步骤 | 观测 | 时间 |
|---|---|---|
| 上传 | `doc-333d6b69b024` status=**PENDING** | 20:32:10.286 |
| 投递 | 日志「已投递切块任务：docId=… topic=mvp-knowledge-chunk」 | 同刻 |
| **消费** | 日志「收到切块任务」（消费者线程 `ledge-chunker_1`） | 20:32:10.293（**+7ms**） |
| 切块+入库 | 「索引完成：1 个块 / 1 条解析块」＋「增量入库 ⇒ 1 条向量行」 | 20:32:10.672 |
| **端到端** | **PENDING → READY，共 386 ms** | — |
| MQ 位点 | queue0 max offset 11 → **12**；消费位点同步追到 12 ⇒ **零积压** | — |
| 表 | `cs_knowledge` 68→**69**、`cs_knowledge_vector` 68→**69** | — |
| **读侧闭环** | 问「探针专线商品签收后几天内可以无理由退货」⇒ 答「**13 个自然日**」＋引用来源 `probe-mq-policy.md` | 15.6s |
| 读侧闭环② | 问「换货次数上限、退货运费谁出」⇒ 答「**4 次**、运费商家承担上限 **8.8 元**」 | 11.1s |

★ **模型还自己发现了一个时间矛盾**：「这条规则自 12-15 起生效，而今天是 12-13」
⇒ 说明它是在**读懂正文**，不是背答案（这类推理错误不进检索指标，是提示词/模型层面的事）。

---

## 五、实测：删除 → 四样全清（**MinIO 也清了**）

| 对象 | 删除前 | 删除后 |
|---|---|---|
| `cs_knowledge_document` | 1 | **0** |
| `cs_knowledge` | 69 | **68** |
| `cs_knowledge_vector` | 69 | **68** |
| **MinIO 桶对象** | 7 | **6**（探针对象没了） |

日志顺序正确：「已清理文档的向量分块」→「已清理文档的索引」→「已删除文档」，
**没有「对象存储删除失败」告警** ⇒ `MinioFileStorage#delete()` 正常工作。

⇒ **结论：写侧的删除路径是完整的（四样全清）；桶里剩下的 6 个是站 31 脚本有意留下的遗留。**

---

## 六、两处加固（站 35b）

### ① 原文件删除失败 ⇒ 【如实带回管理台】，不再只进日志

★ **原问题**：`MinioFileStorage#delete()` 把异常 catch 掉只打一行 WARN ⇒
MinIO 抽风时 **DB 照样删成功、管理台照样显示「已移除」**，而对象还在桶里
⇒ 管理员既看不见、也清不掉（管理台只列 DB 里的文档）⇒ 对象存储只增不减。

★ **改法**：
- `FileStorage#delete` 的契约改为「**失败必须抛出**」（不存在仍算幂等，S3 语义不变）；
- 新增 `KnowledgeDeleteOutcome`（`docId` + `objectCleaned` + `warning`），
  删除接口返回它，前端据此给**告警**而不是「已移除」；
- 管理台侧把判定抽成**纯函数** `describeDeleteOutcome()`（`mvp-admin/src/views/knowledge/deleteOutcome.ts`）
  ⇒ 不引 @vue/test-utils 也能把两个分支都单测钉住。

★ **实测**（`scripts/verify_delete_with_minio_down.py`：上传 → 停掉 MinIO → 删除）：

```
⑤ 删除结果：objectCleaned=False
   warning=文档已删除，但原文件清理失败（对象存储不可用）：对象存储删除失败：Failed to connect to /127.0.0.1:9000；
           需运维手工清理对象：minio://mvp-knowledge/doc-3ecf480ad832/c809aadd-del-probe.md
   DB：cs_knowledge_document=0 cs_knowledge=68 cs_knowledge_vector=68   ← DB 侧照常清干净
⑥ 恢复 MinIO ⇒ 那个对象确实还在（泄漏被复现）→ 手工清理后桶归零
```

### ② 原文件删除挪到【事务提交之后】

★ **原问题**：文件删除是**不可回滚的副作用**，却写在 `@Transactional` 方法里
⇒ 文件删了但事务回滚 ⇒ 文档行还在、原文件没了 ⇒ 之后「重新切块」必然失败（读不到源文件）⇒ **死文档**。

★ **改法**：
- 事务内**只删 DB**（块行 + 向量分块 + 文档行）；
- 文件删除注册成 `TransactionSynchronization#afterCommit` 回调
  ⇒ 事务回滚时**根本不会去删文件**（这才是关键：回滚 ≠ 删文件）；
- 没有事务环境时（单测直调）直接删，不炸。

★ **为什么不用 `TransactionSynchronization` 就直接放在方法末尾？**
因为 `@Transactional` 的提交发生在**代理层**、方法体返回之后 ⇒ 方法体里拿不到「提交成功了吗」。
用 `afterCommit` 回调既能保证「提交后才删」，又能把失败写进**同一个返回值对象**
（回调在代理提交时执行，控制器拿到的是补写后的状态）。

★ **单测**（`KnowledgeDeleteOutcomeTest`，3 条）：
① 提交前**不删**文件（`verify(storage, never()).delete(...)`）；
② 删除失败 ⇒ `objectCleaned=false` + warning 带原因，且 DB 侧照常删；
③ 无事务环境 ⇒ 直接删。

---

## 七、结论与待办

**已验证可用**：上传 → MQ 异步 → 切块 → 向量 → 检索召回 → 删除清理，**端到端 386ms**；
删除路径**四样全清**；MinIO 不可用时**失败如实可见**。

**仍然存在的缺口**（按性价比排序）：

| # | 缺口 | 影响 | 状态 |
|---|---|---|---|
| 1 | **无主对象只增不减**：文档行没了的对象管理台看不见 ⇒ 永远清不掉 | 存储成本 + 隐私 | ★ 本次已把「删除失败」变得可见（管理员知道要去清哪个对象）；**彻底解决仍需一个对账入口**（用户已定：不加按钮） |
| 2 | **孤儿块会进索引** | 人工删文档行 ⇒ 块行还在 ⇒ 重建把它写进向量表 ⇒ 继续参与检索 | **撤回**（没有路径能造出这种状态，也没观测到过）；可作为防御性加固顺带做 |
| 3 | 三方一致性没有对账点 | 异常只能靠人工发现 | 待定 |
