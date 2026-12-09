# 站 28：知识管理面（上传 → 解析 → 异步切块 → 索引）

> 任务（用户拍板）：**「整条链路我都想做的，参照 ragent」** + 四个决定：
> ① 文件存 **MinIO**（与客户项目同款）② 解析用 **Tika 全家桶**（28.5 MB，用户拍板全套）
> ③ 权限用 **加 role 列（USER/ADMIN）+ 迁移 + 鉴权** ④ 切块 **异步（引 MQ + 消费者，ragent 的做法）**。
>
> 上一站的问题：「这里的 RAG 入口是怎么样的？如何上传文件进行后续的 RAG 流程以及落库和后续的 RAG 工具的使用？」
> —— 本站把这条路径整条做出来（并回答「上传接口放哪、要不要新模块、RAG 是不是做成工具」）。

---

## 0. 三条结论（先看这个）

1. **整条链在真机上跑通了**（不是「设计上能跑」）：
   上传一份**语料里没有的** Markdown ⇒ 异步切块 ⇒ 抽出 **2 条规则**落进 `cs_knowledge`
   ⇒ **2 个分块**进向量表 ⇒ **聊天工具命中它并带出来源**（`upload-test.md`）
   ⇒ 删除后两张表都回到 51 条（不留残骸）。
2. **写侧必须限管理员，读侧照旧全开** —— 模型在对话里能改知识库 = 提示注入的放大器
   （一条恶意消息就能改掉售后政策，而模型会把改后的政策当真话说出去）。
3. **★ 真机抓到三个真问题**（全是「设计时看不出来、跑起来才炸」的那种）：
   ① Tika 给 `.md` 的 MIME 是 **`text/x-web-markdown`**（不是 `text/markdown`）
   ⇒ 第一版白名单直接把它拒了；
   ② `CREATE TABLE IF NOT EXISTS` 对**已存在的表是空操作** ⇒ 迁移里的列名补丁根本没执行
   ⇒ 补了 `DO $$ ... $$` 幂等块（顺带把 `scripts/ApplySql.java` 改成能保护 `$$` 块）；
   ③ **DAO 层的用户范围过滤会给新表自动补 `user_id` 列** ⇒ 上传直接报错
   ⇒ 知识库是全局的，得进白名单。

---

## 1. 与 ragent 的对照：搬了什么、**没搬**什么

| ragent（读码） | 本站 | 说明 |
|---|---|---|
| `POST /knowledge-base/{kb}/docs/upload`（multipart） | `POST /api/knowledge/documents` | 同形状，同「两阶段」 |
| `POST /knowledge-base/docs/{id}/chunk`（第二阶段） | 消费者 `KnowledgeChunkConsumer` + `reindex?mode=sync` | 异步为主，同步兜底 |
| `GET .../chunk-logs`（进度） | `GET /api/knowledge/documents/{id}`（status + last_error） | 形状简化 |
| `GET .../preview` / `/file` | `GET .../preview` | 原文预览 |
| 文档表（fileUrl/mimeType/size/status/chunkCount/createdBy） | `cs_knowledge_document` | 同字段 |
| MinIO 存原文件 | MinIO（`minio://bucket/key` 抽象） | 同款 |
| Tika 3.2.3 解析 | Tika 3.2.3（`tika-core` + `parsers-standard-package`） | 同版本 |
| RocketMQ 5.2.0 + 事务消息 | RocketMQ 5.2.0（namesrv + broker） | 同栈 |
| `parserRegistry.canParse(mime)` 前置拦截 | `DocumentParser#canParse` | **同一条纪律**（见 §5） |
| 8 个按块类型派发的切块器 | **不搬**：我们已有框架的 `TextChunker(PARAGRAPH)` | 电商规则库不需要 Code/Image 切块器 |
| LightRAG 图谱链路 / 调度 / 前端 React 管理台 | **不搬** | 与本项目目标无关 |
| 知识管理面住在 `rag` 模块里（**没有独立 admin 应用**） | 住在 agent-mvp 里（**同样没有独立 admin 应用**） | ★ 这就是「上传接口放哪」的答案 |

★ **「要不要另起一个后台管理系统」的答案：不另起。**
理由有三条，每条都能落到具体成本：
1. **ragent 自己也没另起**（它的知识管理面就在 `rag` 模块里，Spring 应用 + PG 一套）⇒
   照搬它的形状就是「同一个应用里加一个管理面」；
2. **同库 ⇒ 没有跨库事务**：写侧（`cs_knowledge`）与读侧（向量表）在同一个 PG 里，
   上传后的「写规则 + 建索引」是同库操作；另起一个 admin 应用（像 customer_work 的
   `customer-admin-server`）就要处理「admin 库 → customer 库」的跨库双写
   （站 12 专门为此做过设计）；
3. **agent-mvp 本来就没有 admin 体系**（没有角色、没有管理端）⇒ 为一个上传接口
   引入「admin 应用 + admin 前端 + 跨库」是本末倒置。

---

## 2. 链路的形状（两阶段）

```
【上传：同步、快】
  POST /api/knowledge/documents  (multipart, 仅 ADMIN)
    ├─ ① 校验（大小 ≤ 10 MB）
    ├─ ② MIME 识别（Tika detect：内容 + 文件名）→ canParse？★ 不支持就【在存文件之前】拒
    ├─ ③ 存对象存储（MinIO，minio://bucket/key）
    ├─ ④ 文档行落库（status=PENDING）
    └─ ⑤ 投递切块任务（RocketMQ）★ 投递失败 ⇒ 当场同步做（不留 PENDING 死等）
        └─ 立刻返回 PENDING

【切块：异步、慢】
  KnowledgeChunkConsumer 消费 docId
    ├─ 取文件（MinIO）→ 解析（Tika → 纯文本）
    ├─ 抽规则行（Markdown 按标题 / 纯文本按空行）→ 写 cs_knowledge（先删旧规则再写，同事务）
    ├─ 增量索引：切块 → 嵌入（bge-m3）→ upsert 向量表 → 只删本文档的旧分块
    └─ 更新文档行：READY + ruleCount + chunkCount（失败 ⇒ FAILED + last_error）
```

★ **为什么规则行要落进 `cs_knowledge`（而不是只进向量表）**：
关键词路读的就是 `cs_knowledge` ⇒ 文档不落成规则行，就**只有向量路能查到它**
（检索能力少一半），而且答复里也说不出「依据《XX.md》」。

---

## 3. 权限：role 列 + `@RequireAdmin`

- `cs_user.role`（`USER` / `ADMIN`，默认 `USER`）——**提权就是一条 SQL**：
  ```sql
  UPDATE cs_user SET role = 'ADMIN' WHERE username = '你的账号';
  ```
  ★ 刻意**不做**「第一个注册的用户自动是管理员」——那种便利在生产里就是
  「谁先注册谁管整个知识库」；
- 角色**每次请求都从库里读**（不是从 JWT 读）⇒ 提权/降权**立即生效**，不用等令牌过期；
- 写侧 `@RequireAdmin` ⇒ **403**；读侧（`search_policy`）对所有登录用户开放；
- ★ **模型在对话里没有任何写知识库的工具**（写侧只有管理 API）——
  「模型能改知识库」这条路从设计上就不存在。

---

## 4~7. 四个可插拔的实现（端口 + 各自一个实现）

| 端口 | 实现 | 职责 | 关键纪律 |
|---|---|---|---|
| `FileStorage` | `MinioFileStorage` | 存 / 取 / 删原始文件 | URL 抽象（`minio://bucket/key`）⇒ 换存储不改调用方 |
| `DocumentParser` | `TikaDocumentParser` | 多格式 → 纯文本 | **白名单**（`canParse`）——不支持的类型在存文件之前就拒 |
| `RuleExtractor` | 静态方法 | 文档 → 规则行 | Markdown 按标题切 / 纯文本按空行切；`category:` 行覆盖分类且不进正文 |
| `KnowledgeIngestService#ingestDoc` | 复用框架的 `TextChunker` + `PgVectorStore` | 增量建索引 | **只碰这个文档**（`pruneDoc`），不动别的文档的索引 |

**增量索引的幂等**：`ingestDoc` 先 upsert 再 `pruneDoc(docId, written)`
—— 只删「本文档下、本次没写到的 id」⇒ 文档改短了，旧的 `-r3/-r4` 会被清掉。

---

## 8. MQ 与降级：没有 RocketMQ 也能跑

- `rocketmq.name-server` **在 yml 里故意不给默认值** ——
  给了它，RocketMQ 的自动配置就会在启动时去连名字服务器；没起 RocketMQ 就把应用拖挂
  （违背本项目「少一个外部依赖也能跑」的一贯纪律）；
- 消费者按 `@ConditionalOnProperty("rocketmq.name-server")` 注册 ⇒ 没配就不存在；
- `ChunkTaskDispatcher` 用 `ObjectProvider<RocketMQTemplate>`：
  没有 MQ ⇒ 自动退回**同步切块**（功能不缺，只是上传慢一点）；
- ★ 真机实测：三个服务都起着时，走的是**异步**（上传立刻返回 PENDING，
  消费端几秒后把状态改成 READY）。

---

## 9. 真机实测（完整时间线）

| 步骤 | 结果 |
|---|---|
| `docker compose up -d minio rmqnamesrv rmqbroker` | minio healthy / rmqnamesrv healthy / rmqbroker up |
| 注册 + `UPDATE cs_user SET role='ADMIN'` + 登录 | ✓ |
| `POST /api/knowledge/documents`（upload-test.md，语料里没有的） | `{"status":"PENDING","ruleCount":0,"chunkCount":0}` —— **立刻返回** |
| 消费者接手（异步） | `{"status":"READY","ruleCount":2,"chunkCount":2}` |
| 问「定制家具延期发货最多能延多久」 | 「延期交付不超过 **30个自然日**……超过 30 天……**20%** 补偿优惠券（来源：**upload-test.md**，政策分类：物流）」 |
| 问「生鲜商品变质了怎么赔付」 | 「签收 6 小时内……全额退款……超过 6 小时但 24 小时内……50% 退款（来源：upload-test.md）」 |
| `DELETE /api/knowledge/documents/{id}` | ✓；`cs_knowledge` 与 `cs_knowledge_vector` **都回到 51 条** |
| **普通用户（USER）上传 ⇒ HTTP 403 + code 10005** | ★ 管理员门从「不该给的一侧」也验过 |
| **3 MB 文件上传 ⇒ HTTP 200**（multipart 上限对齐后） | 12 MB 文件 ⇒ 400 + 「文件超过上传上限」 |
| **`reindex?mode=sync`** ⇒ 当场返回 `READY / ruleCount / chunkCount` | 同步路径也验过（不只是异步） |

★ **两个问句都能答上来，而这两条规则原本不在种子语料里** ⇒
「上传 → 解析 → 落库 → 索引 → 工具 → 答复带来源」**整条链闭合了**。

---

## 10. 踩到的坑（都是真机抓的）

| # | 现象 | 根因 | 修法 |
|---|---|---|---|
| 1 | 上传 `.md` 被拒：「暂不支持的文件类型：text/x-web-markdown」 | Tika 给 Markdown 的 MIME 是 `text/x-web-markdown`，不在白名单 | 白名单 + `text/x-markdown` |
| 2 | 上传报 `column "created_time" ... does not exist` | `CREATE TABLE IF NOT EXISTS` 对已存在的表是**空操作** ⇒ 列名补丁没执行 | 迁移里加 `DO $$ ... $$` 幂等块；`scripts/ApplySql.java` 改成能保护 `$$` 块 |
| 3 | 上传报 `column "user_id" ... does not exist` | **DAO 层的用户范围过滤给新表自动补 `user_id`** | 知识库是全局的 ⇒ `cs_knowledge_document` 进白名单 |
| 4 | `nohup: failed to run command 'java': Argument list too long` | Tika 的 30 个 jar 把 classpath 撑到 46 KB，超过 Windows 命令行上限 | 改用 `@argfile`（★ argfile 里**反斜杠是转义符** ⇒ 路径必须换正斜杠） |
| 5 | `NoClassDefFoundError: RocketMQListener` | `target/cp-run.txt` 是加依赖**之前**生成的（stale） | 每次加依赖后重新生成 classpath |
| 6 | 3 MB 文件被 Tomcat 拒（`maximum permitted size of 1048576 bytes`） | **multipart 默认上限是 1 MB**，且它**先于**代码里的 10 MB 校验生效 | `spring.servlet.multipart.max-file-size`（★ 第一版我写成了 `server.servlet.multipart` ⇒ 无效） |
| 7 | 超限上传只回「系统繁忙」 | `MaxUploadSizeExceededException` 掉进了兜底 handler | 单独处理 ⇒ 400 + 「文件超过上传上限」 |
| 8 | 文档移除之后，MQ 里的旧任务还在重试 16 次 | 消费者没判断「文档是否还在」 | 消费者先 `exists()` ⇒ 不存在就安静跳过 |

★ **第 6 条是「文档写了什么就以为是什么」的典型**：代码里明明有 10 MB 的校验，
但 Spring 的默认上限是 1 MB 且**先执行** ⇒ 文档里写的上限是假的。
**凡是有两层限制的地方，两层都得对齐，且要实测。**

---

## 11. 局限（诚实写在前面）

1. **Tika 只抽纯文本**，不做版面还原（表格/图片的单元格顺序会丢）
   —— 本站的知识是「一条规则一行」的文本形态，不需要；
2. **规则抽取是「约定式」**（Markdown 按标题 / 纯文本按空行），
   不是「语义抽取」—— 一份格式很乱的文档可能抽出奇怪的规则 ⇒ 管理面能预览与人工核对；
3. **异步切块失败了只留 `last_error`**（没有重试次数的历史、没有死信队列的可视化）——
   RocketMQ 自身的重试与死信有，但本站没做查询界面；
4. **没有前端管理页**（管理 API 有了，H5 里没做「知识库」页）；
5. **上传的文件只在 MinIO 里**，本地没做落盘兜底（MinIO 挂了 ⇒ 上传功能不可用，报错明确）；
6. **Tika 让镜像大了 28.5 MB**（站 19 省下来的那笔，现在按用户拍板花回去）；
   解析器的残余风险是 **Tika 自身的 CVE** —— 已做的是：版本锁定（3.2.3）+ 文件大小上限 +
   解析超时（30 s）+ zip 炸弹压缩比上限（100）+ 嵌套深度上限（10）+ 抽取文本长度上限（20 万字）；
   **真正的修法是跟着 Tika 升版本**；
7. **语料/评测集没动**（这一站是「新增一条入口」，不是改检索质量）⇒ 站 27 的 **96/98** 仍是当前成绩。

---

## 12. 下一站（待拍板）

| 候选 | 说明 | 代价 |
|---|---|---|
| ① **H5 加「知识库」管理页** | 上传 / 列表 / 状态 / 预览 | 零下载（前端工作量） |
| ② **语料扩到 50 条 + 重扫** | 站 27 的 holdout 只有 43 条，样本仍偏小 | 零下载 |
| ③ **跨编码器对照**（`bge-reranker`） | 与本地 LLM 精排比精度与延迟 | 需下载约 1.2 GB |
| ④ **MiniMax 额度恢复后补云端真机回归** | 站 0~17 的云端结论还没在最新代码上逐条重验 | 需要额度（已有） |

---

## 13. 复现步骤

```bash
cd agent-mvp
export JAVA_HOME=/d/Program\\ Files/JAVA/jdk-21
mvn -B -o clean test -Djacoco.skip=true                    # 315 条全绿
mvn -B -o dependency:build-classpath -Dmdep.outputFile=target/cp-run.txt -Dmdep.includeScope=runtime

# ⚠️ classpath 很长（Tika 30 个 jar）⇒ 用 @argfile（脚本已处理正斜杠那个坑）
python scripts/make-java-args.py

docker compose up -d minio rmqnamesrv rmqbroker
MVP_KNOWLEDGE_ENABLED=true ROCKETMQ_NAME_SERVER=127.0.0.1:9876 \
  java @target/java-args.txt com.example.mvp.MvpApplication --server.port=8093
```

【实测】当前状态（2026-12-09）：`BUILD SUCCESS，315 tests / 0 failures / 0 errors`；
真机端到端：上传 → 异步切块（2 规则 / 2 分块）→ 工具命中并带来源 → 删除后两张表归位。
