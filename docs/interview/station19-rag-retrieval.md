# 站 19：RAG 知识检索（向量召回）

> 任务：把站 14 的「政策关键词直查」升级成**向量召回**——
> `cs_knowledge_vector` 这张表从站 10 建好起一直**零代码**，而简历技能栏已经写了「RAG 检索」。
>
> 本站的路线：**不迁 ragent，走 AgentScope 2.0.5 框架原生 RAG**；
> embedding 用**本地 Ollama bge-m3**（零额度、可离线、模型早已在本机）。

---

## 0. 三条结论（先看这个）

1. **框架把向量库、嵌入模型、知识库抽象、切块器全给了**（`agentscope-extensions-rag-simple`）：
   本站只写了**装配、入库、工具契约、检索增强**四件事 —— 没有一行向量库代码。
2. **框架的 `PgVectorStore` 与本站的向量表「差两列」** ⇒ 必须先做迁移对齐，
   不然错误会等到「第一次入库」才炸（表已存在时框架的 `CREATE TABLE IF NOT EXISTS` 不会改结构）。
3. **绝对相似度阈值在同域小语料上不够用**：【实测】跨政策的相似度基线就有 0.67，
   绝对阈值分不开「答案」与「主题相邻」——**分得开的是差值**。
   ⇒ 加了一道**相对阈值**，真机上工具从「3 条带 2 条噪声」变成「1 条正确的」。

---

## 1. 路线决策：框架原生，而不是迁移 ragent

### 1.1 两条路的成本对比

| | 迁移 ragent | ★ 框架原生（本站选的） |
|---|---|---|
| 要写的类 | 5~6 个（契约 / embedding 客户端 / PgVectorStoreService / PgVectorRetrieverService / 工具） | 4 个（配置 / 入库服务 / 召回实现 / 工具改造） |
| 向量库代码 | **自己写**（ragent 的 `PgVectorStoreService` ~120 行 + 召回服务） | **框架给**（`PgVectorStore`：HNSW + 距离排序 + upsert） |
| embedding | ragent 用百炼 `text-embedding-v4`（OpenAI 格式） | 框架给 `OllamaTextEmbedding` / `OpenAITextEmbedding` / `DashScopeTextEmbedding` 三种实现 |
| 切块 | ragent 的 `BlockAwareChunkerDispatcher`（结构感知派发） | 框架给 `TextChunker`（CHARACTER / PARAGRAPH / TOKEN / SEMANTIC） |
| 知识库抽象 | ragent 自己那套 | 框架给 `Knowledge`（2 个方法）+ `SimpleKnowledge` + `GenericRAGHook`（GENERIC）+ `KnowledgeRetrievalTools`（AGENTIC） |

### 1.2 为什么最终选框架原生

**【实测，javap】** `agentscope-extensions-rag-simple` 2.0.5 里已有：

```
embedding/EmbeddingModel                 embed(ContentBlock)→Mono<double[]> / getModelName / getDimensions
embedding/ollama/OllamaTextEmbedding     本地嵌入模型实现
rag/store/PgVectorStore                  pgvector 向量库（5 种向量库之一）
rag/store/InMemoryStore 等 5 种向量库
rag/knowledge/SimpleKnowledge            Knowledge 的默认实现（store + embedding 的组合）
rag/reader/TextChunker                   切块器（4 种切分策略）
```

**【读码，框架 core 2.0.5】** 检索的两个入口也都在：

```
rag/KnowledgeRetrievalTools             AGENTIC：模型自己调检索工具
rag/GenericRAGHook                      GENERIC：框架自动检索并注入
rag/RAGMode                             GENERIC / AGENTIC / NONE
```

⇒ **迁 ragent 要自己再写一遍向量库与切块器**，而框架这几件都是现成的。

**⚠️ 但本站没有用框架的两个检索入口**，而是**自己写了工具**（`search_policy`）：

| | 框架的 `KnowledgeRetrievalTools` | 本站自己写工具 |
|---|---|---|
| 工具描述 | 框架给的（英文） | 中文、带「什么时候该调」的说明 |
| 返回 | 框架的格式 | 带**来源文件 + 分类 + 相似度** |
| 没命中 | 由框架的阈值决定 | 明说「未检索到，请不要凭印象回答规则」 |
| 降级 | 无 | 向量服务不可用 ⇒ 退回关键词直查（并标注降级） |

⇒ **框架给了能力，本站给了「客服场景的检索契约」**。

---

## 2. embedding 源：为什么是本地 bge-m3（不是 MiniMax）

### 2.1 D0 探针（实测）

```
POST https://api.minimaxi.com/v1/embeddings
{"model":"embo-01","texts":["退款审核通过后，款项将在 3 个工作日内原路返回至原支付账户。"],"type":"db"}

→ HTTP 200
  {"vectors": null, "base_resp": {"status_code": 1008, "status_msg": "insufficient balance"}}
```

**【实测】两条结论**：

1. **协议确认**：MiniMax 的 embedding **不是 OpenAI 格式** —— 请求体是 `texts` + `type`
   （入库用 `db`、检索用 `query`），响应是 `vectors` 而不是 `data[].embedding`。
   ⇒ 框架自带的 `OpenAITextEmbedding` **调不了它**，要用就得自己实现 `EmbeddingModel`。
2. **但当前调不通**：账号 **余额不足**（1008）——
   注意这与聊天模型的 **429「Token Plan 用量上限」**是两码事（两个额度池）。

### 2.2 三个候选与取舍

| 候选 | 维度 | 能否真机跑 | 结论 |
|---|---|---|---|
| MiniMax `embo-01` | 1536（站 12 实测） | ❌ 余额不足 | 协议确认了，但今天跑不了 |
| 百炼 `text-embedding-v4` | 1536 | ❌ 本机无 Key（`.env` 里只有 MiniMax） | ragent 同款，但要多一个 Key |
| ★ **本地 Ollama `bge-m3:latest`** | **1024（本站实测）** | ✅ **模型 2 个月前就拉好了** | **零额度、离线、今天就能真机验收** |

**【实测】bge-m3 的区分度**（本机 `api/embed`）：

```
bge-m3 向量维度 = 1024
同义句余弦相似度 = 0.7952 ／ 无关句余弦相似度 = 0.4690
```

**⚠️ 为什么没有重下模型**：用户此前明确叫停过外部大流量下载（见记忆里的纪律）；
`bge-m3:latest` **本机已存在**（`ollama list` 可见，1.2 GB，2 个月前拉过）⇒ 零下载。

**⚠️ 代价**：维度 1024 ≠ 站 10 建表时的 1536 ⇒ 向量表要改维度（§3）。

---

## 3. 向量表：必须先对齐框架的结构

### 3.1 【实测，javap】框架的 store 写哪几列

```sql
-- 框架的建表语句（CREATE TABLE IF NOT EXISTS）
CREATE TABLE IF NOT EXISTS %s (
  %s VARCHAR(64) PRIMARY KEY,   -- id
  %s vector(%d),                -- embedding
  %s VARCHAR(256),              -- doc_id
  %s VARCHAR(256),              -- chunk_id
  %s TEXT,                      -- content
  %s JSONB)                     -- payload
```

**⚠️ 而站 10 建的本项目表是** `id / doc_id / collection_name / content / metadata / embedding / create_time`
⇒ **列名对不上**（`collection_name` ↔ `chunk_id`、`metadata` ↔ `payload`）。

**⚠️ 而框架的建表语句是 `CREATE TABLE IF NOT EXISTS` —— 表已存在时它【不会】改结构**
⇒ 不迁移的话，第一次入库就会报 `column chunk_id does not exist`，
而且是「上层都写完了才炸」。

⇒ **先迁移再搭层**（这是站 19 的第一个决定，也是最省事的一个决定）。

### 3.2 V3 迁移做了什么

`postgres/migrations/V3__rag_vector_store.sql`（已 apply）：

```sql
-- ① 列名对齐框架
ALTER TABLE cs_knowledge_vector RENAME COLUMN collection_name TO chunk_id;
ALTER TABLE cs_knowledge_vector RENAME COLUMN metadata TO payload;
-- ② 维度跟随实际使用的 embedding 模型（本地 bge-m3 = 1024，实测）
ALTER TABLE cs_knowledge_vector ALTER COLUMN embedding TYPE vector(1024);
-- ③ 索引名对齐框架的推导规则（它自己会 CREATE INDEX IF NOT EXISTS idx_<表名>_doc_id / _vector）
DROP INDEX IF EXISTS idx_kv_collection_name;
DROP INDEX IF EXISTS idx_kv_embedding;
ALTER INDEX IF EXISTS idx_kv_metadata RENAME TO idx_cs_knowledge_vector_payload;
CREATE INDEX IF NOT EXISTS idx_cs_knowledge_vector_doc_id  ON cs_knowledge_vector (doc_id);
CREATE INDEX IF NOT EXISTS idx_cs_knowledge_vector_vector  ON cs_knowledge_vector USING hnsw (embedding vector_cosine_ops);
```

**⚠️「与 ragent 同构的 1536」这条注释作废了**：
1536 是 ragent 用百炼 `text-embedding-v4` 的选择，本站用本地 bge-m3 ⇒ **维度跟着自己的 embedding 走**
（站 10 的注释已同步改写，不留一句与事实不符的话）。

**⚠️ 索引名也要对齐**：框架会自己 `CREATE INDEX IF NOT EXISTS idx_cs_knowledge_vector_vector` ——
名字对不上就会**多建一个 HNSW 索引**（不是错，是浪费）。先建好同名索引，框架那步就是 no-op。

### 3.3 ⚠️ 依赖体积：排掉 Tika / POI

**【实测】** `agentscope-extensions-rag-simple` 的传递依赖带进来 **120 个 jar**，
其中 **59 个是 Tika / POI / batik 家族（28.5 MB）** —— 那是这个扩展件里
**文档解析器**（`TikaReader` / `WordReader` / `PDFReader` / `ImageReader`）的依赖。

本站的知识片段本来就在 `cs_knowledge` 里（自己入库、自己切块），**一个文档解析器都不用**
⇒ 在 `pom.xml` 里排掉：

```xml
<exclusions>
  <exclusion><groupId>org.apache.tika</groupId><artifactId>*</artifactId></exclusion>
  <exclusion><groupId>org.apache.poi</groupId><artifactId>*</artifactId></exclusion>
</exclusions>
```

**⚠️ 排除是有风险的**（真用到 Reader 会 `NoClassDefFoundError`）
⇒ 本站只涉及 `PgVectorStore` / `SimpleKnowledge` / `TextChunker`，
**站 19 的真机冒烟测（insert + retrieve）就是这条边界的证据**。

---

## 4. 入库：切块 → 嵌入 → upsert

### 4.1 数据流

```
cs_knowledge（业务真相：一条规则一行）
  └─ 切块（框架的 TextChunker，PARAGRAPH 策略）
      └─ 建 Document（doc_id / chunk_id / payload 带标题·分类·来源）
          └─ SimpleKnowledge.addDocuments
              ├─ 嵌入（框架的 OllamaTextEmbedding）
              └─ 写向量表（框架的 PgVectorStore，ON CONFLICT upsert）
```

**【实测，javap】** 两个框架细节：

1. **`SimpleKnowledge.addDocuments` 自己会嵌入**（内部调 `embeddingModel.embed`）
   ⇒ 本站**不要**自己先 `setEmbedding`（会白算一遍）。
2. **框架的 `Document` 主键是「内容哈希」**：`generateDocumentId` 把
   `doc_id + chunk_id + content` 拼成 JSON 再哈希 ⇒ **内容一改，id 就变**，
   旧行**不会被 upsert 覆盖，而是留在表里变成孤儿**（召回时会被当成另一条政策）。

⇒ **向量表被当作「可重建的派生索引」**，但**不整表清空**，而是
**「先 upsert、再删旧分块」**：

| 方案 | 孤儿 | 空窗期 | 多实例 |
|---|---|---|---|
| ① 先清空整表再写 | 无 | ⚠️ **有**（那一瞬间召回为空 ⇒ 工具会说「未检索到」⇒ 把「索引正在重建」说成「没有这条政策」） | ⚠️ 每个实例启动都清表 ⇒ 互相清、最后清赢 |
| ★ ② 先 upsert 再删旧分块 | 无（删的就是没写的那几条） | **无**（索引全程可用） | ✅ 安全（写的是同一批 id） |

⇒ 本站选 ②。入库的顺序被用例钉住（`KnowledgeIngestServiceTest` 站19-08）。

**【实测】两个实例同时启动**（模拟多实例部署）：

```
两个实例的入库日志各一条：4 条政策 ⇒ 4 个分块
向量表： rows = 4 ｜ docs = 4      ← 不是 0（被互相清空了），也不是 8（写重了）
```

⇒ 「先写后删」在多实例下是安全的：**写的是同一批 id，删的只是「本次没写的那几条」**。

### 4.2 入库失败不许阻断启动

embedding 服务（本地 Ollama）挂了就降级成关键词直查（工具层处理），
**不能让整个应用起不来** —— 「少一个外部依赖也能跑」是本项目一贯的纪律。

**【实测】** 真机启动日志：

```
[rag] 嵌入模型就绪：model=bge-m3:latest dimensions=1024 baseUrl=http://127.0.0.1:11434
[rag] 向量库就绪：table=cs_knowledge_vector dimensions=1024 distanceType=COSINE
[rag] 向量索引已清空
[rag] 入库完成：4 条政策 ⇒ 4 个分块
```

### 4.3 ⚠️ 向量库建不起来也不许阻断启动

**【实测】** 框架的 `PgVectorStore#build()` 是**急连**的（建表、`CREATE EXTENSION vector`、建索引都在构造里做），
而且抛的是**受检异常** ⇒ 直接抛出去会让**整个应用启动失败**。
⇒ 建库失败时降级成 `UnavailableVectorStore`（写入空操作、**检索一律抛异常**）
⇒ 工具层据此判定「检索不可用」并降级，**而不是把故障说成「平台没这条政策」**。

---

## 5. 检索：两个阈值（实测数据）

### 5.1 【实测】本语料上的相似度分布

问句 → 各政策的余弦相似度（本地 bge-m3 直接实测）：

| 问句 | 首位 | 次位 | 末位 | 首位−次位 |
|---|---|---|---|---|
| 退款的钱多久能到账 | **0.820**（退款到账时间） | 0.670 | 0.618 | **0.151** |
| 运费险能退吗 | **0.737**（运费险规则） | 0.555 | 0.522 | 0.181 |
| 商品有问题想换一个 | **0.716**（换货条件） | 0.620 | 0.509 | 0.096 |
| 什么时候能退钱 | **0.755** | 0.682 | 0.601 | 0.072 |
| 到账（短词） | 0.673 | 0.547 | 0.532 | 0.126 |
| 退款（短词） | 0.691 | 0.671 | 0.574 | **0.021** |
| 今天天气怎么样 | 0.382 | 0.377 | 0.362 | 0.005 |

**三条结论**：

1. **绝对阈值能挡住「完全无关」**（0.382 ≪ 0.6）⇒ 框架的默认阈值 0.5 就是安全的，
   本站把它**显式提到配置里**（0.6），行为可控、可测。
2. **绝对阈值分不开「答案」与「主题相邻」**：这 4 条政策同属售后域，
   问退款时退货/运费险也有 **0.67** —— 基线太高。
   ⇒ **分得开的是差值**（0.151）⇒ 加**相对阈值**（`score-margin`，默认 0.10）：
   **只保留与首名相差在 margin 以内的分块**。
3. **整句问法明显优于单个关键词**（差值 0.151 vs 0.021）
   ⇒ 工具参数描述直接写明「**query 填用户的原问题或完整短语**」。

**【真机复验】** 加了相对阈值之后：

```
加之前：检索到 3 条 —— 退款到账时间 0.82 ／ 退货时限 0.67 ／ 运费险规则 0.67
加之后：检索到 1 条 —— 退款到账时间 0.82
```

**⚠️ 这不是「把答案调出来」，是把「模型可能引用错的那两条」挡在工具输出之外**
（与站 18 的「模型抄错金额」同一类风险：多给两条，模型就可能引错那一条）。

**⚠️ 两个阈值都是【本语料】上的测量值，换语料要重新量** —— 它们不是普适常数。

---

## 6. 工具契约的变化

| | 站 14 | ★ 站 19 |
|---|---|---|
| 参数 | `keyword` / `category` / `topK` | `query`（**用户原问题或完整短语**）/ `category` / `topK` |
| 主路 | 关键词 LIKE 直查 | **向量召回**（带来源 + 相似度） |
| 辅路 | — | **关键词直查**（向量服务不可用时降级，**且降级要看得见**） |
| 没命中 | 「未检索到…不要凭印象」 | 同上（**两路都没命中**才这么说） |
| `category` 的作用 | 分类过滤 | **只作用于关键词直查那一路** —— 向量召回<b>不做分类过滤</b>（语义自己分主题；按 payload 过滤会踩 HNSW 的「召回悬崖」，要解得靠 `hnsw.iterative_scan=relaxed_order`）。没有 query 时，category 兼作向量检索的检索词 |
| 检索不可用 | — | 「向量检索暂时不可用…**已退回关键词直查**」 |

**⚠️ 三条语义边界**（都写进了工具注释与用例）：

1. **没命中就说没命中** —— 两路都没结果 ⇒ 明确说「未检索到」，让模型别凭印象答规则。
2. **检索不可用 ≠ 没有这条政策** —— 说「暂时查不了」，**不**说成「平台没这条规则」
   （把故障说成事实是最坏的一种错）。
3. **降级要看得见** —— 降级后拿到的政策会带一句「已退回关键词直查」，
   模型据此知道这条不是主路结果。

---

## 7. 真机证据

### 7.1 冒烟测（先做这一步，再往上搭层）

`verify/PgVectorStoreRealCheck`（main 程序，不是单测）：

```
store 就绪：table=cs_knowledge_vector dimensions=1024 distanceType=COSINE
embedding 就绪：model=bge-m3:latest dimensions=1024
写入完成：4 个分块
重复写入后表内行数 = 4                 ← 幂等（框架是 ON CONFLICT upsert）
「退款的钱多久能到账」召回结果：
  score=0.8202  POL-REFUND  退款审核通过后，款项将在 3 个工作日内原路返回至原支付…
  score=0.6697  POL-RETURN  商品签收后 7 天内且不影响二次销售，可申请无理由退货。…
  score=0.6692  POL-LOGISTICS  订单包含运费险时，退货运费由平台承担。…
框架默认相似度阈值 = 0.5
「今天天气怎么样」召回 0 条 —— 被相似度阈值挡住了 ✓
全部检查通过
```

**为什么先做它**：框架的 store 与本站的表「差两列」，不先冒烟测，
错误会等到「第一次入库」才炸，而那时上层已经写完了。

### 7.2 端到端（假模型驱动，真实召回）

聊天模型当前是 **429 Token Plan 上限** ⇒ 用站 18 的假模型服务驱动同一条链：
模型调 `search_policy` → **真实向量召回**（本地 bge-m3 + 本地 PG）→
工具结果带来源与相似度 ⇒ **假模型把工具结果原样回显** ⇒ 证明「召回到的政策块真的进了模型上下文」。

```
答复 = "检索到 1 条平台政策：
- 【退款到账时间】退款审核通过后，款项将在 3 个工作日内原路返回至原支付账户。银行卡到账时间可能再延迟 1-2 个工作日。
  （来源：after-sales-policy.md，分类：退款，相似度 0.82）"
```

向量表内容（实测）：

```
id                                  | doc_id               | chunk_id | content（框架序列化的 ContentBlock） | payload（标题/来源/分类）
08d8e437-… | kb-shipping-insurance | c0 | {"type":"text","text":"订单包含运费险时…"} | {"title":"运费险规则","source":"after-sales-policy.md","category":"物流"}
214a70e0-… | kb-refund-arrival      | c0 | {"type":"text","text":"退款审核通过后…"}   | {"title":"退款到账时间",…}
56d628f6-… | kb-return-window       | c0 | …                                       | …
b9fc3508-… | kb-exchange            | c0 | …                                       | …
```

**⚠️ 一处要知道**：`content` 列里存的是**框架序列化后的 ContentBlock JSON**
（`{"type":"text","text":…}`），不是纯文本 —— 往返是好的（召回能还原），
但直接用 SQL 查这一列看不到人话。

### 7.3 降级路与「无库启动」两条边界（实测）

**① embedding 服务挂掉 ⇒ 降级到关键词直查，且降级可见**（把 `mvp.rag.base-url` 指到死端口）：

```
[rag] 向量索引构建失败，检索将降级为关键词直查：Retries exhausted: 2/2   ← 应用照常启动

答复 = "（向量检索暂时不可用：Retries exhausted: 2/2，已退回关键词直查）
        检索到 1 条平台政策：
        - 【退款到账时间】退款审核通过后，款项将在 3 个工作日内原路返回至原支付账户。…
          （来源：after-sales-policy.md，分类：退款）"
```

**⚠️ 这里修掉了一个真缺陷**：站 19 把工具参数改成了「用户的原问题或完整短语」，
而关键词路原本是 `LIKE '%关键词%'` ⇒ **中文整句永远匹配不上**
（政策正文里不会出现「退款的钱多久能到账」这一整句）
⇒ 向量服务不可用时降级过去，就会「政策明明在，却说未检索到」。

⇒ 降级路改成**在语料侧打分**：把问句切成 2-gram，看每条政策命中几个，取命中最多的
（并列都保留，分类过滤仍然生效；毫无关系时返回空，不硬凑）。
单测 `KnowledgeServiceBigramTest` 4 条 + 真机上面这段。

**② 没有数据库时应用照常起来，RAG 层正确地不装**：

```
Started MvpApplication in 6.826 seconds
[rag] 行数 = 0                                        ← RAG 层没装
[audit] 落库未启用（datasource.enabled=false, mapper=true）—— 审计改为写日志
```

⇒ RAG 层按 **`mvp.rag.enabled` + `mvp.datasource.enabled` 双条件**门控，
且**刻意不用 `matchIfMissing=true`**：那会让「属性缺失」被当成「开关打开」，
而入库 Runner 依赖的 `KnowledgeService`（另一个门控，默认不匹配）不存在 ⇒ 应用启动失败。

---

## 8. 框架给了什么 / 我们写了什么（边界清单）

| 能力 | 框架给的 | 本站写的 |
|---|---|---|
| 向量库 | `PgVectorStore`（HNSW + 距离排序 + upsert） | 只写「用哪张表、什么维度」的配置 |
| 嵌入模型 | `OllamaTextEmbedding`（另有两个厂商实现） | 只写「用哪个模型、什么维度」的配置 |
| 知识库抽象 | `Knowledge` + `SimpleKnowledge` | `PgVectorPolicySearch`（把框架的 Document 翻成本站的 RagChunk） |
| 切块 | `TextChunker`（4 种策略） | 只写「用哪种策略、块多大」的配置 |
| 入库 | `SimpleKnowledge.addDocuments` | `KnowledgeIngestService`（切块 + 来源标注 + 先清后建） |
| 检索入口 | `GenericRAGHook`（GENERIC）/ `KnowledgeRetrievalTools`（AGENTIC） | **不用**（改自建工具：要中文描述、要带来源、要能降级） |
| 检索质量 | 距离排序 | **两个阈值**（绝对 + 相对）—— 这是我们加的一层 |
| 降级 | — | `UnavailableVectorStore` + 工具层的「故障 ≠ 没有这条政策」 |

---

## 9. 测试

| 项 | 数 |
|---|---|
| 后端测试 | **252 条全绿**（站 18 是 233 ⇒ 本站 +19） |
| 新增用例 | 工具三条路径 7 条 + 入库三条路径 4 条 + 相对阈值 4 条 + 降级路近似匹配 4 条 |
| 工具面开销 | 5 个工具 / schema 2182 字符 / ≈1455 token / 占 max-token(8000) **18%** |
| 真机 | 冒烟测全绿 + 端到端召回 1 条（0.82） |
| 旧用例 | **一处没改**（站 14/17 的 233 条全绿）—— 工具保留了单参构造（=「没装向量检索」的形态） |

**离线纪律**：新增用例全部用假检索 / 假知识库 ⇒ 不连库、不联网、不依赖本地 embedding 服务。

---

## 10. 局限与后续（下一站清单）

| 局限 | 说明 | 该怎么补 |
|---|---|---|
| **语料只有 4 条** | RAG 的价值在「多文档里找对的那一条」；4 条同域政策，分不开主题相邻 | 扩到 20~30 条（多分类、含相互冲突的规则）—— 那才是真 RAG 的考场 |
| **两个阈值是本语料上量的** | 0.6 / 0.10 换语料要重量 | 阈值随语料走，并写一条「换语料要重量」的用例 |
| **没有 metadata 过滤** | 框架的 `SearchDocumentDto` 没有过滤条件 ⇒ 分类过滤只能后置 | 要「先按分类过滤再排序」就得自己写 store（ragent 那条路）—— 注意 HNSW + 过滤的「召回悬崖」，要用 `iterative_scan=relaxed_order` |
| **没有重排序（rerank）** | 召回是单阶段的 | 接一个 rerank 模型（bge-reranker）做二阶段 |
| **没有 query 改写** | 用户问「能退钱吗」与知识库的「退款」表述不同，靠 embedding 硬扛 | 加一层改写（同义词/缩写） |
| **入库是启动时全量重建** | 语料大时启动会慢 | 增量入库（按 doc_id 变更）+ 定时重建 |
| **embedding 只有本地一个来源** | MiniMax 那条路协议已确认但余额不足 | 余额恢复后加一条 MiniMax 适配器（`EmbeddingModel` 三个方法）—— ⚠️ **注意维度要一起改**：适配器是 1536 维，而本站向量表列是 `vector(1024)` ⇒ **换嵌入模型必须同时改列维度**（pgvector 会直接拒写不同维度的向量），不能只加适配器 |
| **关键词降级路是近似匹配** | 中文整句问法在 `LIKE` 下必然匹配不上 ⇒ 降级路改用 2-gram 重合度近似打分（实测能找到正确那条，但它是近似不是语义） | 想更准就上 BM25 / 关键词+向量混合检索 |
| **聊天模型 429** | 端到端是假模型驱动 | 额度恢复后补跑「真实模型引用知识库原文」的验收 |
