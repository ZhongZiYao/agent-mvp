# 站 30：RAG 写侧对齐 ragent（结构化 Block + 按类型切块 + MinerU 版面解析）

> 起因（用户原话，两句）：
> ① 「你这个按空行分段**作为规则行明显不合理**，也没有语义的划分不可能知道哪些是真正的规则。」
> ② 「**按照 ragent 的来**计划完善我这个项目。」＋「PDF 接 MinerU，照 ragent 原样」。
>
> 站 28 当时明确"不搬"ragent 的分块器（理由写的是「电商规则库不需要 Code/Image 切块器，我们已有框架的 TextChunker」）。
> **这个判断对 .md/.txt 成立，对 PDF 不成立** —— ragent 敢"按 Block 类型切"，是因为它先把 PDF 用 MinerU 还原成了 Markdown；
> 我们少了这一步，却沿用了同一套"按空行分段"的约定 ⇒ 站 29 实测：3 页 PDF 碎成 18 条"规则"，句子被拦腰截断。

---

## 0. 结论

1. **「规则」这个概念整个删掉**。知识表里存的是**块**，块的语义由**文档结构**决定（标题/段落/列表/表格/图/代码），不由空行决定。
2. **写入链路从两段式变成一段式**：站 28/29 是「纯文本 → 空行分段（叫规则行）→ 每条规则再切一刀」；
   站 30 是「**结构化 Block → 按类型切 → 按标题分节打包 → 装配**」⇒ **同一份内容不再被切两次**。
3. **PDF 走 MinerU**（用户拍板，照 ragent 原样）：没配 API Key 时 **PDF 上传直接失败并给出明确提示**，**不会退回 Tika**
   —— 退回 Tika 正是被否定的做法（会把 PDF 按视觉行碎成一片）。
4. 真机实测：`.md` 上传 ⇒ 1 个块、章节路径正确、向量行带 outline；
   `.pdf` 上传 ⇒ 明确报「MinerU 未配置 API Key，请设置环境变量 MVP_MINERU_API_KEY」。

---

## 1. ragent 的做法（读码，本站的参照）

```
① 解析器注册表 ParserRegistry
   （MIME × 解析档位）→ 解析器；同一键被两个解析器认领 ⇒ 启动失败；
   查不到 ⇒ 抛错（不静默兜底）；启动自检：声明支持的扩展名必须被【精确】认领
   ├─ PDF / Word / PPT → MinerU（版面还原成 Markdown → commonmark AST → Block）
   ├─ Markdown / txt   → commonmark AST → Block
   ├─ Excel            → POI（保真档才走 MinerU）
   ├─ 图片             → ImageParser + VLM 图生文
   └─ text/* 长尾      → Tika（明确不碰 PDF/Word/PPT）

② 结构化 Block（7 种）：Heading / Paragraph / List / Table / HtmlTable / Image / Code
   每个 Block 带 Provenance（文件、sheet）

③ 分块 BlockAwareChunkerDispatcher
   注册表 key = Block 的【精确 Class】；找不到 chunker ⇒ 抛异常；
   标题块先过 HeadingHandler 更新【章节路径 outline】，正文块带着自己所属的章节路径往下走；
   切与不切的判据全类型统一：整块撑得住 toleranceChars 就不切，超了才按 maxChars 降级切，
   【切点一律落在结构边界】（表格行 / 列表项 / 句末）

④ 打包 ChunkPacker：以「相邻两个标题之间」为一节；切口只落在节边界 ⇒ 不做块级重叠；
   minChars = maxChars/4 的碎块并回上一块；toleranceChars = maxChars × 3；
   大块会把紧邻的前导语捎进去

⑤ 装配 ChunkAssembler：展示文本 content 原样落地；【章节上下文只补进向量文本 embedding_text】

⑥ 边界感知切分 TextSplitter：切点回溯 换行 → 中文句末 → 英文句末；
   normalize：修复被换行拆开的 URL + 合并中文词软换行（"商\n保通" → "商保通"）

⑦ 预算 ChunkBudget（用户唯一可配的自由度）：
   maxChars(1024) / overlapChars(maxChars÷8) / rowsPerChunk(50) / toleranceFactor(3)
```

★ **ragent 里没有"规则行"这个概念**：关系表 `t_knowledge_chunk` 存的就是**块**，
关键词路（ES BM25）查的也是这张表 ⇒ **"块表"在两个项目里是同一个角色**。

---

## 2. 改了什么（文件级）

### 2.1 新增

| 包 | 文件 | 对应 ragent |
|---|---|---|
| `knowledge/block` | `Block` / `BlockType` / `Provenance` / `HeadingBlock` / `ParagraphBlock` / `ListBlock` / `TableBlock` / `HtmlTableBlock` / `ImageBlock` / `CodeBlock` | `core/parser/model/*` |
| `knowledge/parser` | `StructuredDocumentParser`（端口）/ `ParsedDocument` / `MimeDetector` / `TikaMimeDetector` / `MarkdownDocumentParser` / `TikaTextDocumentParser` / `TextCleanupUtil` | `core/parser/*` |
| `knowledge/parser/mineru` | `MinerUProperties` / `MinerUClient` / `MinerUStatus` / `MinerUTaskState` / `BatchSubmitRequest` / `BatchUploadTicket` / `MinerUPollingExecutor` / `MinerUResultUnpacker` / `MinerUDocumentParser` | `core/parser/mineru/*` |
| `knowledge/parser/registry` | `ParserRegistry` / `ParseProfile` | `core/parser/registry/*` |
| `knowledge/chunk/model` | `ChunkMetadata` / `ChunkDraft` / `Chunk` / `ChunkAssembler`（+ `ChunkBudget`） | `core/chunk/model/*` |
| `knowledge/chunk/text` | `TextSplitter` | `core/chunk/text/*` |
| `knowledge/chunk/blockaware` | `BlockChunker` / `ChunkContext` / `HeadingHandler` / `BlockAwareChunkerDispatcher` / `HeadingChunker` / `ParagraphChunker` / `ListChunker` / `TableChunker` / `HtmlTableChunker` / `ImageChunker` / `CodeChunker` / `ChunkPacker` | `core/chunk/blockaware/*` |
| `knowledge/chunk` | `ChunkingService` / `ChunkerProperties` / `ChunkingConfig` | `core/chunk/*` |
| 迁移 | `postgres/migrations/V7__knowledge_chunk_model.sql` | 对应 `t_knowledge_chunk` 的列 |

### 2.2 删除

| 文件 | 为什么删 |
|---|---|
| `knowledge/extract/RuleExtractor.java` | ★「按空行分段当规则」的根源 —— 用户明确否定 |
| `knowledge/service/KnowledgeRuleWriter.java` | 规则行写入（换成 `KnowledgeChunkWriter`） |
| `knowledge/parser/DocumentParser.java` / `TikaDocumentParser.java` | 站 28 的「Tika 抽纯文本」实现；探测 MIME 拆成 `MimeDetector`，解析改走注册表 |
| `knowledge/parser/TikaDocumentParserTest.java` / `extract/RuleExtractorTest.java` | 随实现一起删 |

### 2.3 改造

| 文件 | 改什么 |
|---|---|
| `dao/entity/KnowledgePO.java` | 加 `chunkIndex` / `embeddingText` / `outlinePath` / `contentHash` |
| `dao/entity/KnowledgeDocumentDO.java` | `ruleCount` → `blockCount` |
| `knowledge/config/KnowledgeConfig.java` | 注册 3 个解析器 + `ParserRegistry` + `MimeDetector`；显式 `@EnableConfigurationProperties(MinerUProperties.class)` |
| `knowledge/chunk/ChunkingConfig.java`（新） | 注册 7 个 chunker + 调度器 + `ChunkingService`（**不带 `@Component`**，避免扫描 + 显式注册两份） |
| `knowledge/service/KnowledgeIndexService.java` | 解析 → Block → 切块 → 写块行 + 增量索引 |
| `knowledge/service/KnowledgeChunkWriter.java`（新） | 块行的替换写入（独立 Bean ⇒ `@Transactional` 代理才生效） |
| `service/rag/KnowledgeIngestService.java` | ★ 不再切块：一个块 = 一条向量行（向量文本用 `embedding_text`） |
| `knowledge/service/KnowledgeAdminService.java` / `KnowledgeAdminController.java` / `KnowledgeDocumentVO.java` | `rules` → `chunks`；`ruleCount` → `blockCount`；端点 `/rules` → `/chunks` |
| `config/RagProperties.java` | 不动（检索侧配置）；切块预算独立成 `ChunkerProperties`（`mvp.rag.chunk.*`） |
| `mvp-admin/*` | 「规则数」→「块数」；详情抽屉显示**章节路径**；类型 `KnowledgeRule` → `KnowledgeChunk` |
| `pom.xml` | + `commonmark:0.22.0` + `commonmark-ext-gfm-tables:0.22.0`（**与 ragent 同版本**） |
| `scripts/ApplySql.java` | ★ 先剥注释再切 `$$` 块（见 §5 坑 1） |

---

## 3. 关键设计决定（含与 ragent 的差异）

| # | 决定 | 理由 |
|---|---|---|
| 1 | **删掉"规则"概念**，`cs_knowledge` 从「规则行」变「块行」 | 用户：「没有语义的划分不可能知道哪些是真正的规则」；块表是 ragent 的同构做法 |
| 2 | **PDF 走 MinerU，不退回 Tika** | 用户拍板照 ragent 原样；退回 Tika = 碎行 = 被否定的做法 |
| 3 | MinerU 客户端用 **JDK 21 `HttpClient`**（ragent 用 okhttp） | 本站纪律是「不引新依赖」；四个接口的报文/鉴权照搬 |
| 4 | MinerU 的图片**不重写 URL、不做图生文** | 本站没有资产桶改写与 VLM；图片块 url = zip 内路径，description 恒空 |
| 5 | 配置前缀 `mvp.mineru`（ragent 是 `mineru.*`），Key 环境变量 `MVP_MINERU_API_KEY` | 本项目配置前缀约定是 `mvp.*` |
| 6 | 解析器/chunker **不带 `@Component`**，在 `*Config` 里显式注册 | 组件扫描 + 显式注册两份 ⇒ 注入歧义 |
| 7 | ★ **偏离 ragent 一处**：打包器遇到「含被切开的一片」的节，走节内切分而不是整节合并 | 否则表格按行、超长段落的切分会被打包器**并回去**（等于白切）。实测：表格 5 行 / 每块 2 行 ⇒ 3 块（ragent 原样会并回 1 块） |
| 8 | ★ **偏离 ragent 一处**：`ChunkDraft.pieces()` 只在**真被切成多片**时标记 | ragent 无条件标记 ⇒ 没被切开的段落也被标成"一片" ⇒ 碎块再也并不回上一块（实测会多出一个 1 字的碎块） |
| 9 | **种子语料保持 51 条手工政策 = 51 个单块文档**，只回填不重新解析 | 评测集按 `doc_id` 断言（`expected: ["kb-refund-arrival"]`）；把 4 个源 .md 合成一个文档会把 doc_id 变成文件级 ⇒ 评测口径变了。切块效果改用**上传链路**单独验收 |
| 10 | 分类改为**文档级**（上传时填），不再从正文里逐条猜 `分类:` 行 | 「逐条猜分类」也是那套约定式规则行的一部分 |

---

## 4. 真机实测

### 4.1 构建与测试

| 项 | 结果 |
|---|---|
| 后端全量 `mvn -o test` | ✅ **363 tests / 0 failures / 0 errors**（站 29 是 323；+40 = 解析层 32 + 分块内核 8，另减去已删用例） |
| 前端 `npm run test` | ✅ 22 tests / 3 files |
| 前端 `npm run build` | ✅ |

### 4.2 上传链路（真机，8093 + PG + MinIO + RocketMQ）

| 操作 | 观察到的结果 |
|---|---|
| 上传 `upload-demo-policy.md`（1072 字节，`.md`） | `PENDING` → `READY`，**blockCount=1 / chunkCount=1** |
| 该块的章节路径 | `定制家具配送与安装政策（站点 29 浏览器验收用样例）`（= 文档 H1；子节合并进同一块 ⇒ 公共前缀） |
| 向量表 | `doc_id=doc-xxx, chunk_id=c0`，payload 里带 `outline_path` |
| 上传 `demo-policy.pdf`（109 KB） | **`FAILED`，lastError = 「MinerU 未配置 API Key，请设置环境变量 MVP_MINERU_API_KEY」**；块数 0、向量行 0 ⇒ **没有退回 Tika** |
| 迁移后语料 | `cs_knowledge` 51 条 / `cs_knowledge_vector` 51 条（站 29 遗留的两份简历 PDF 的 **87 条碎片规则**已清掉） |

### 4.3 黄金集重测（P6，与站 27 基线对比）

【实测，108 条黄金集（98 条有答案 + 10 条无答案）】

| 路 | 站 27 基线 | 站 30 重测 | 不该召回误召 |
|---|---|---|---|
| 向量路（裁剪后） | 92/98 | **92/98** | 0/10 |
| 关键词路（IDF 2-gram） | 65/98 | **65/98** | 0/10 |
| 混合路（RRF 融合） | 91/98 | **91/98** | 0/10 |
| 池路（只放大候选池） | 91/98 | **91/98** | 0/10 |
| ★ 精排路（+LLM 精排） | 96/98 | **96/98** | 0/10 |
| 拆分（调过集 55 / holdout 43） | 55/55 ・ 41/43 | **55/55 ・ 41/43** | —— |

★ **数字与站 27 基线逐条一致**，这是预期内的：
种子语料是「51 条手工政策 = 51 个单块」，块化前后每条仍是一个向量行（51 ⇒ 51）
⇒ **检索侧完全没被这次切块改造影响**。
（★ 反过来说：**这组数字验的是检索侧，不是新的切块侧**；新切块的效果看 §4.2。）

### 4.4 管理台（浏览器实测，1440×900）

| 操作 | 观察到的结果 |
|---|---|
| 管理员登录 | 顶栏「状态推送：已连接」+「管理员」标签；侧边「知识库」 |
| 统计条 | **文档数 / 块数 / 分块数 / 待处理 / 失败**（不再是「规则数」） |
| 上传 `upload-demo-policy.md` | 列表出现新行：`text/x-web-markdown / 1.0 KB / 就绪 / **块数 1** / 分块数 1` |
| 点「详情」 | 抽屉显示字段 + **「块（1 块）」**，块标题 = 章节路径「定制家具配送与安装政策（站点 29 浏览器验收用样例）」+ 异步/同步 + 重新切块 + 移除 |
| 上传区提示 | 已与注册表口径一致（**去掉了 xls / xlsx**，并写明 pdf/doc/ppt 走 MinerU） |

### 4.5 与站 29 的对比（同一份 PDF，同样的 Tika 解析）

| | 站 29（空行分段） | 站 30（结构化 Block） |
|---|---|---|
| 3 页政策 PDF | **18 条"规则"，每条 19~28 字，句子被拦腰截断** | 走 MinerU（未配 Key ⇒ 明确失败）；配了 Key 才有块 |
| 一句话 | "…最多可延后 20" 与 "个自然日，客户…" 成了两条规则 | 句子完整（切点落在句末 / 段末） |

---

## 5. 踩到的坑（都是真机抓的）

| # | 现象 | 根因 | 修法 |
|---|---|---|---|
| 1 | 迁移执行到 `DO $$ … $$` 块时报 `Expected terminating $$` | `scripts/ApplySql.java` 是**先切分再剥注释** ⇒ 注释里出现的 `$$`（我写的「列改名走 DO $$ 判定」）被当成块的开头，把后面的语句截断 | ★ **改成先剥注释再切块**（通用修复，不只是这一个迁移） |
| 2 | ★ 「3 行小表格」被切回 1 块 | 打包器把"被切开的一片"又并回整节 ⇒ 表格按行的切分白做了 | 打包器遇到含 piece 的节走节内切分（偏离 ragent，见 §3-7） |
| 3 | ★ 文档尾部多出一个 1 字的碎块 | `ChunkDraft.pieces()` 把**没被切开**的段落也标成 piece ⇒ 碎块不再并回上一块 | 只在真切成多片时标记（偏离 ragent，见 §3-8） |
| 4 | 表格的向量文本读起来是"项目: 项目1; 说明: 说明1" | ragent 的 KV 渲染就是 `列名: 值` 用 `; ` 连接 | 改测试期望（不是实现问题） |
| 5 | 并行 worker 抢同一个 `target/` | 两个 worker 同时跑 `mvn` 会互相覆盖编译产物 | 隔离编译：`target/jc.sh` / `target/jt.sh`（javac 到各自目录 + 极简 JUnit 运行器） |

---

## 6. 局限（诚实写在前面）

1. **PDF 路径没有真机验证过**：MinerU 是 SaaS（`mineru.net/api/v4`），本机没有 API Key ⇒
   只能验到「没配 Key 时明确失败且不退回 Tika」；**版面还原的真实效果未实测**。
   需要配 `MVP_MINERU_API_KEY`（或自建 MinerU 后改 `mvp.mineru.api-url`）才能补上。
2. **表结构还原没做**：Tika 只抽纯文本这条路已经不用了，但 MinerU 的表格是 HTML ⇒
   `HtmlTableChunker` 按 `<tr>` 切并渲染成 KV；**没验过真实 MinerU 表格的形态**。
3. **不做图生文**：图片块的向量文本回落成图注/链接（划线了，不在范围）。
4. ★ **Excel（xls / xlsx）现在会被拒** —— 这是**相对站 28 的能力回退**，必须说清楚：
   站 28 是「Tika 抽纯文本」，什么类型都能抽一点（Excel 抽出来是乱码般的文本）；
   站 30 照 ragent 改成「每个格式有专属解析器」，Excel 需要 POI 解析器（ragent 有
   {@code ExcelDocumentParser}，本站**还没搬**）⇒ 注册表不认领它 ⇒ 上传被明确拒。
   ⇒ 前端的「支持类型」清单与提示文案已同步改成注册表口径（**不再出现"界面说支持、后端拒收"**）；
   要补 Excel 就是再搬一个 POI 解析器（表 → {@code TableBlock}）。
5. **评测集的召回基线没有因为切块改造而变**：种子语料是手工政策（每个一个块），
   ⇒ 黄金集验的仍是**检索侧**，不是新的切块侧；新切块的效果靠 §4.2 的上传链路验收。
6. **多标签/标签页**（站 29 的遗留局限）依旧。
7. **前端没有 e2e**：浏览器流程仍是人工验收。
8. **块 id 由文件名派生**（`ChunkAssembler#chunkId`）⇒ 同名文档理论上会撞；
   ★ 但**它不参与持久化**（向量行的 id 由框架按 `doc_id + chunk_id + 内容哈希` 生成）⇒ 实际无碰撞风险。

---

## 7. 复现步骤

```bash
cd agent-mvp
export JAVA_HOME="/d/Program Files/JAVA/jdk-21"
mvn -B -o clean test -Djacoco.skip=true                       # 363 条全绿
python scripts/make-java-args.py

# 迁移 V7（cs_knowledge 改块语义）
java @target/java-args.txt scripts/ApplySql.java postgres/migrations/V7__knowledge_chunk_model.sql

# 起应用（知识面 + 本地模型）
MVP_KNOWLEDGE_ENABLED=true ROCKETMQ_NAME_SERVER=127.0.0.1:9876 \
  MVP_MODEL_BASE_URL=http://127.0.0.1:11434/v1 MVP_MODEL_MODEL=qwen3:8b \
  MVP_DATASOURCE_ENABLED=true MVP_CHAT_LOG_STORE=jdbc MVP_STATE_STORE=redis \
  REDIS_PASSWORD=123456 MVP_JWT_SECRET=test-secret-for-local \
  java @target/java-args.txt com.example.mvp.MvpApplication --server.port=8093

# PDF 走 MinerU（要自己有 Key）
MVP_MINERU_API_KEY=<你的 key> ...
```
