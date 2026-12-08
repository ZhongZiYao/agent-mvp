# 站 20：RAG 的生产级差距 —— ragent 那套 vs 业界共识 vs agent-mvp

> 起因：站 19 落地了「框架原生 RAG」之后，一个判断被提出来：
> **「ragent 那套（文档解析 → 分块处理器派发 → 向量化 → 召回 → 重排）是不是更成熟、更生产级？」**
>
> 本文是调研与对照：**【读码】**= 读 ragent 源码得到的事实；
> **【实测】**= 在 agent-mvp 上量出来的数字；**【调研】**= 外部资料（附出处）。

---

## 0. 结论先行

1. **是，ragent 那套明显更成熟**，而且成熟的不是「代码量」，是**分层**：解析有统一中间模型与启动期自检、
   切块按结构派发、召回多路 + RRF 融合 + 交叉编码器精排、证据有准入闸门、引用有内外锚点分离、配置有 fail-fast。
2. **但 agent-mvp 不该照搬整套** —— 该搬的是**检索侧的四层**（混合召回 + RRF、精排、证据闸门、上下文预算），
   而**解析与结构化切块那一层是 ragent 的语料形态决定的**：
   ragent 的语料是「上传的文档」，agent-mvp 的语料是「库里现成的结构化规则行」，
   照搬解析层会引入 MinerU/VLM/POI/Tika 四个外部依赖，换来的却是一个用不上的功能。
3. **对照 2026 的业界共识，ragent 覆盖了大部分，但有两个它也没有**：
   **评测集**（业界共识第 7 条：没有评测集就是在盲调）与**检索层的权限过滤**
   （它的 `metadataFilters` 是接口里声明了、PG 实现里没做的扩展位，GIN 索引建了却没查询在用）。
   ⇒ **ragent 也不是「抄完就生产级」**，它自己也有两个洞。
4. **本站的账要算清**：站 19 那版是**诚实的薄底座**（稠密检索 + 来源 + 相似度 + 两个阈值 + 降级 + 语料上量过的数字），
   缺的是**业界标准的两阶段检索**（召回 20~50 → 交叉编码器精排 → top 3~5）。

---

## 1. 【读码】ragent 的 RAG 链路逐层

### 1.1 解析层：统一中间模型 + 启动期自检

| 事实 | 证据 |
|---|---|
| 6 个解析器，统一接口 `DocumentParser#parseStructured` → `ParsedDocument(List<Block>, Map)` | `rag/.../core/parser/DocumentParser.java`、`core/parser/model/ParsedDocument.java` |
| **`Block` 是 `sealed interface`**（permits `Heading/Paragraph/Table/HtmlTable/Image/Code/List`）⇒ 块类型在编译期封闭 | `core/parser/model/Block.java` |
| 路由键 = **(MIME × ParseProfile)**，精确键优先于 `type/*` 通配 | `core/parser/registry/ParserRegistry.java` |
| **`#selfCheck()` 启动期用 Tika 探测全部 21 个声明扩展名，任一 MIME 无人认领即启动失败** | 同上 |
| PDF / Word / PPT 只有 **MinerU SaaS** 一条路（无本地兜底），并发用 Redisson 信号量限到 5 | `core/parser/mineru/MinerUDocumentParser.java` |
| Excel 走 POI + 合并单元格/多行表头归一化 + 超链接解析 | `core/parser/excel/*` |

> **判断**：解析层是 ragent 全项目设计最扎实的一段 ——
> 「新增格式漏接线」被做成了**启动失败**而不是运行期空结果。

### 1.2 切块层：按块类型派发 + 章节路径注入向量文本

| 事实 | 证据 |
|---|---|
| 分发器按 **`Class<? extends Block>` 精确查表**派发（不是策略枚举），同类型重复认领即启动失败 | `core/chunk/blockaware/BlockAwareChunkerDispatcher.java` |
| 7 个切块器：Heading / Paragraph / Table / HtmlTable / Code / List / Image，**各自按结构边界切**（表格按行、代码按行且单行不腰斩、列表按渲染体量） | `core/chunk/blockaware/*Chunker.java` |
| **块级刻意不做重叠**（切口只落在节边界上）；唯一的例外是整节超限时由 `TextSplitter` 做节内切分 | `core/chunk/blockaware/ChunkPacker.java`、`core/chunk/text/TextSplitter.java` |
| 预算用**字符数**不是 token（`maxChars=1024`、`rowsPerChunk=50`、`toleranceFactor=3`） | `core/chunk/model/ChunkBudget.java` |
| **★ 展示文本与向量文本分开**：`content`=文档原貌；`embeddingText`=**章节路径 + 正文**（构造期强制非空，「忘记注入章节上下文就构造不出对象」） | `core/chunk/model/Chunk.java`、`core/chunk/model/ChunkAssembler.java` |

> **判断**：`embeddingText` 这一项就是业界说的 **contextual chunking / contextual retrieval** ——
> 每个分块在 embedding 前先补上自己的章节路径。ragent 早就这么做了。

### 1.3 向量化层：路由 + 熔断降级（不是多候选打分）

- `RoutingEmbeddingService`：默认模型置顶，其余按 priority 排；失败换下一个候选，**同一模型不重试**（熔断/半开探测）。
- **逐条校验维度**（`rag.default.dimension=1536`），不一致即入库失败并提示「改用同维度模型或重建向量空间」。
- **串行分片、无并发、无缓存**（同文档重复入库会重复付费）。

### 1.4 存储层

```sql
-- resources/database/schema_pg.sql:622-638
CREATE TABLE t_knowledge_vector (
    id VARCHAR(20) PRIMARY KEY, collection_name VARCHAR(64) NOT NULL,
    content TEXT, metadata JSONB, embedding vector(1536));
CREATE INDEX idx_kv_collection_name ON t_knowledge_vector (collection_name);
CREATE INDEX idx_kv_metadata       ON t_knowledge_vector USING gin(metadata);
CREATE INDEX idx_kv_embedding      ON t_knowledge_vector USING hnsw (embedding vector_cosine_ops);
```

- **id = chunk_id**，`metadata->>'doc_id'` 关联文档；关系表 `t_knowledge_chunk` 里 `content`（展示）与 `embedding_text`（向量文本）**分列存** ⇒ 换嵌入模型可只重嵌入、不重解析。
- ⚠️ **批量写入是裸 INSERT，不是 upsert**（只有单块更新是 `ON CONFLICT DO UPDATE`）。

### 1.5 召回层：多通道 + RRF + 精排 + 证据闸门

**【读码】`PgVectorRetrieverService#queryByCollections`：**

```sql
SET hnsw.ef_search = 200;
SET hnsw.iterative_scan = relaxed_order;
SELECT id, content, collection_name, 1 - (embedding <=> ?::vector) AS score
FROM t_knowledge_vector WHERE collection_name IN (?, ?, ...)
ORDER BY embedding <=> ?::vector LIMIT ?
```

- `iterative_scan=relaxed_order` 的**代码注释给了原因**：「迭代扫描保证过滤后仍能填满 LIMIT，消除过滤向量检索的召回悬崖」。
- ⚠️ **metadata 过滤没有下推**：`RetrieveRequest.metadataFilters` 在 PG 实现里**完全未被读取**，GIN 索引目前**没有查询在用**。

**多通道编排**（`MultiChannelRetrievalEngine`）：向量 / 关键词（ES BM25，默认关）/ 图谱（LightRAG，默认关）/ 联网（You.com，默认关）
**并行执行 + 通道级超时 15s + 单通道失败降级为空结果 + 后置处理器链（去重 → RRF → 元数据富化 → 精排 → 证据闸门）**。

**RRF**（`FusionPostProcessor#fuseByRrf`）：`score = Σ_通道 权重/(k + rank + 1)`，
`rrfK=20`（**按候选池量级调**，注释说明 k=60 会把头尾拉平），通道权重 vector 1.0 / keyword 1.0 / graph 0.8 / web 0.5。

**作用域**（`RetrievalScopeResolver`）：按意图最高分（阈值 0.6）收窄到命中的知识库，否则退化为全库；未命中库留 25% 补充名额。

**预算漏斗**（`RetrievalBudget`）：**20（每通道扇出）→ 40（送精排的候选池）→ 10（进 LLM）**，
且**启动期校验漏斗单调**（`recallBudget ≥ contextTopK` 且 `candidateLimit ≥ contextTopK`，违反即启动失败）。

### 1.6 精排层：交叉编码器 + 整批准入闸门

- `RerankPostProcessor`（order=10）→ `RerankService` → `BaiLianRerankClient`（**百炼 API**）/ `NoopRerankClient`（降级：只截断不打分）。
- **没出分的候选压到 score=0 沉底且不写 `rerankScore`** ⇒ 闸门能识别「没经过精排」。
- ⚠️ `maxRerankScore` 是**私有方法名**（取批内最高分），**不是配置项**；
  真正的配置是 **`rag.search.evidence.min-rerank-score`（默认 0.2）**，语义是**整批准入**：
  批内最高分低于它 ⇒ **整批丢弃**（判为库里没料），而不是逐条过滤。
- 闸门开启但精排关闭 ⇒ **启动失败**（闸门恒放行等于没设）。

### 1.7 注入层：内部锚点与模型可见编号分离

- 证据按 `docId` 分组 → 组内按 `chunkIndex` 还原原文顺序 → **内部 `data-ragent-doc-id` 锚点替换成模型可见的 `ref="N"`**（内部 docId 永不进模型文本）→ 行内引用 `[N](#cite-N)`。
- 来源列表 `SourcesAssembler`：按 docId 归并、保留最高分片段、摘录截到 **100 字符**、回表补 `sourceType/fileType/sourceLocation`。
- **行内引用在进下一轮历史前被剥离**（`CitationMarkup#strip`）—— 防止上轮编号污染本轮。
- 落库是 `t_message.sources` + `t_message.retrieved_chunks` 两列 JSONB（**全仓库无 `answer_evidence` 字段**）。

### 1.8 ragent 缺的两块（本次调研实测）

| 缺口 | 证据 | 影响 |
|---|---|---|
| **没有评测集 / 评测框架** | 全仓库无 `eval`/`benchmark`/`golden` 相关模块 | 业界共识第 7 条：没有评测集 ⇒ 改阈值、换模型都在盲调 |
| **检索层没有权限过滤** | `metadataFilters` 接口里有、PG 实现里没读；GIN 索引无查询使用 | 权限过滤只在应用层做 ⇒ **数据泄漏路径**（OWASP 明确点名的经典坑） |

> **判断**：ragent 是**工程形态成熟**（分层、降级、fail-fast、可观测都做齐了），
> 但**度量缺失** —— 这恰恰是「生产级」的最后一块砖。

---

## 2. 【调研】2026 的成熟 RAG 栈与逐项对照

| # | 业界共识（2026） | 出处 | ragent | agent-mvp（站 19） |
|---|---|---|---|---|
| 1 | **两阶段**：召回 20~50 → 交叉编码器精排 → top 3~5 | 多来源一致；2026 benchmark：精排 top20 带来 **Recall@5 +12.1、MRR@3 +17.2** | ✅ 20→40→10 漏斗 | ❌ 只有单阶段 |
| 2 | **混合检索 + RRF**（稠密 + BM25），k=60 通用值 | MRR ~66% vs 仅向量 ~57%；recall 65~78% → ~91% | ✅ ES BM25 + RRF(k=20, 带通道权重) | ❌ 只有向量一路（关键词只是降级兜底） |
| 3 | **结构/语义感知切块**：256~800 token、10~20% 重叠；**表格要单独处理**；**parent-child**；**contextual chunk** | 多来源；表格被拍平成文本是「静默召回失败」的头号来源 | ✅ 7 个按类型派发的切块器 + 章节路径注入 | ⚠️ 只有框架的 PARAGRAPH 切块 |
| 4 | **查询改写/分解**（query rewriting / decomposition / HyDE） | Data-Gate《Building Production RAG Pipelines: Lessons from 2026》 | ✅ `rag.query-rewrite.enabled=true` | ❌ |
| 5 | **上下文装配要控预算**（≤2.5k token 实用上限 / ≤窗口 80%；最重要的放首尾，避开「lost in the middle」） | Chroma《Context Rot》、NoLiMa、nexuri | ✅ 预算漏斗 + 启动期单调校验 | ❌ 没有预算概念 |
| 6 | **权限过滤必须在检索层**（按用户过滤索引；应用层过滤是数据泄漏路径） | OWASP LLM Top 10、Arpanet | ❌ metadata 过滤未下推 | ✅ 政策是全局的（对所有用户一致）⇒ 本场景不适用 |
| 7 | **评测**：RAGAS/TruLens + 50~100 条黄金集；检索与生成分开评（context recall / faithfulness） | 多来源 | ❌ | ❌ |
| 8 | **新鲜度 / 增量入库**；embedding 漂移监控（周跟踪 top-1 相似度） | nexuri《RAG pipeline development》 | ✅ `t_knowledge_document_schedule` + 租约锁 + `content_hash` | ⚠️ 每次启动全量重建（先写后删） |
| 9 | **检索内容当不可信输入**（防提示注入） | OWASP、QuantLab | ⚠️ 有内容过滤但未见专门防护 | ❌ **没有**（站 12 列为 A2 未做） |
| 10 | **自我批判阶段**（LLM 检查自己的答复） | Data-Gate 2026 架构图 | ❌ | ❌ |
| — | **agentic chunking**（LLM 决定切点）、**late chunking**、**ColBERT 晚交互**、**GraphRAG** | Data-Gate / rajatgautam | ❌ | ❌（且多数场景不需要） |

> ⚠️ 引用说明：上面第 1/2/3/5/7 条的数字来自**二手工程博客的引述**（多数转述自 Cohere / Ragas / Anthropic 等一手材料），
> 面试时应当表述为「社区实测/行业经验值」而不是「标准规定」。

---

## 3. 差距表：agent-mvp 逐项该怎么补

| 环节 | 现状 | 该补什么 | 成本 | 收益 |
|---|---|---|---|---|
| **评测集**（前提） | ❌ | 30~50 条「问句 → 应命中的 doc_id」黄金集 + 一个离线评测脚本，输出 Recall@1/@3 与「命中的政策是否正确」 | 低（半天） | ★★★★★ **没有它，下面每一项都在盲调**（ragent 自己也没有） |
| **语料规模** | 4 条 | 扩到 20~30 条真实售后规则（多分类、含相互冲突的规则） | 低（写内容） | ★★★★★ 没有「多条里找对那一条」，RAG 就是个摆设 |
| **混合检索 + RRF** | 只有向量一路 | 关键词路升级为 **PG 原生全文检索**（`tsvector` + GIN + `to_tsquery`）+ RRF 融合 | 中（不需要 ES ⇒ 零新依赖） | ★★★★ 精确名词（单号、政策名）与语义各取所长 |
| **重排（交叉编码器）** | ❌ | 本机 `bge-m3` **不能重排** ⇒ 要么拉 `bge-reranker`（~1.2GB，**下载前必须先问**），要么用百炼 rerank API（要 Key） | 中（+ 外部依赖） | ★★★★★ 实测增益 Recall@5 +12 / MRR@3 +17 |
| **证据闸门** | 只有相似度阈值 | 照搬 ragent 的语义：**整批准入**（批内最高分低于阈值 ⇒ 整批丢弃）+ 闸门与精排开关的**启动期一致性校验** | 低 | ★★★★ 「库里没料」要能被识别，而不是硬凑一条 |
| **上下文预算漏斗** | 无 | 召回预算 → 候选池 → 进上下文条数，三段单调 + 启动期校验（ragent 的 20→40→10） | 低 | ★★★ 防「上下文越塞越多、越塞越差」 |
| **增量入库** | 每次启动全量重建 | 按 `content_hash` 判变 + 定时刷新 + 租约锁（ragent 的 `t_knowledge_document_schedule`） | 中 | ★★★ 大语料下启动不能全量重建 |
| **间接提示注入防护** | ❌ | 检索内容进上下文前按不可信输入处理（站 12 的 A2） | 中 | ★★★★ 检索内容是外部来的，不是系统自己的 |
| **文档解析 + 结构化切块** | 不需要 | ⛔ **现在不搬**：语料是库里现成的规则行，没有「上传文档」这个动作 ⇒ 搬进来 = 引入 MinerU/VLM/POI/Tika 四个外部依赖，换来一个用不上的功能 | — | — |
| **意图树 / 多知识库 / 图谱通道** | 没有这些表 | ⛔ 现在不搬（依赖 `t_intent_node` / `t_knowledge_base` / Neo4j 一整套） | — | — |
| **多 provider 模型路由** | 单一 embedding 源 | ⛔ 现在不搬（demo 阶段一个源就够；ragent 那套是为多云部署做的） | — | — |

---

## 4. 落地顺序建议

```
第 0 步（前置）：评测集 + 语料扩到 20~30 条
        ↓  没有它，后面每一步都量不出「有没有变好」
第 1 步：混合检索 + RRF（PG 原生全文，零新依赖）  ← 性价比最高
第 2 步：证据闸门（整批准入 + 启动期一致性校验）   ← 极低成本
第 3 步：上下文预算漏斗（20→40→10 三段单调）        ← 极低成本
第 4 步：重排（需要你拍板：拉本地 rerank 模型 还是 用百炼 API）
第 5 步：增量入库 + 定时刷新
第 6 步：间接提示注入防护
```

**每一步的判据**（照本站一贯做法「不许含糊」）：
① 评测集上的 Recall@1/@3 提升；② 命中的政策**是不是那一条**（人工抽检）；
③ 新用例全绿；④ 真机端到端的答复里引用的是正确政策。

---

## 5. 给面试讲这一段的话术（可口播版）

> **一句话版**：
> 「RAG 我做了两版。第一版走框架原生（向量库、嵌入、切块都是框架给的，我只写装配和入库），
> 后来把另一个成熟项目的 RAG 链路**逐层读了一遍**，做了对照：
> 它比我多的是**解析层的结构化切块**和**检索侧的多路召回 + RRF + 交叉编码器精排 + 证据闸门**。
> 我没有照搬整套，因为**我的语料形态不同**（它是上传文档，我是库里现成的规则行），
> 搬解析层会引入四个外部依赖换一个用不上的功能。
> 但**检索侧那四层我认**，而且我做了一个它也没做的事：**先建评测集再调阈值** ——
> 社区共识是没有评测集就是在盲调，我不能只凭感觉说『我的 RAG 更好』。」

**追问点**：
1. 「为什么不搬它的切块器？」→ 「**语料形态不同**。它要解决的是『PDF/表格怎么切』，
   我的语料已经是切好的规则行；照搬会引入 MinerU/VLM/POI/Tika，换来一个用不上的功能。」
2. 「那检索侧你怎么补？」→ 「混合召回（向量 + PG 原生全文）→ RRF 融合 → 交叉编码器精排 → 证据闸门，
   加一段上下文预算漏斗。**每一步都拿评测集的数字说话**。」
3. 「重排模型哪来的？」→ 「本机的 bge-m3 不能重排，要么拉一个 reranker（**下载前先问**），
   要么用百炼的 rerank API（要 Key）。这是**唯一需要外部资源的一步**。」
4. 「你怎么知道更好？」→ 「**评测集**：30~50 条问句 + 应命中的政策，先测基线，
   每加一层就重跑一次。ragent 那套成熟度更高，但它**也没有评测集** ——
   工程形态和度量是两件事，这正是我补的那一块。」

---

## 6. 边界与风险

| 边界 | 说明 |
|---|---|
| 本文对 ragent 的结论**全是静态读码** | 子任务未跑 ragent 的构建与测试；ragent 仓库里确有 `PgVectorRetrieverServiceTest` / `MultiChannelRetrievalEngineTest` / `RerankPostProcessorTest` / `EvidenceGatePostProcessorTest` / `ChunkingFixtureTest` 等用例，但**本次未执行** |
| 业界数字多为**二手引述** | 面试时表述为「社区实测 / 行业经验值」，别说成「标准规定」 |
| 阈值是**本语料**上量的 | 站 19 的 0.6 / 0.10 是 4 条政策上的测量值；语料一换就要重量（这也是评测集必须先做的原因） |
| 重排模型**下载需授权** | 本机 Ollama 只有 `qwen3:8b` 与 `bge-m3:latest`；拉 `bge-reranker` 属于消耗用户流量/磁盘的动作，**动手前先问** |
