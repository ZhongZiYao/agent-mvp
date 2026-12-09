# 站 30（计划）：RAG 写侧对齐 ragent —— 结构化 Block + 按类型分块

> 起因（用户）：「你这个按空行分段作为规则行明显不合理，也没有语义的划分不可能知道哪些是真正的规则。
> **按照 ragent 的来**计划完善我这个项目。」
>
> 站 28 当时明确"不搬"ragent 的分块器（理由写的是「电商规则库不需要 Code/Image 切块器，我们已有框架的 TextChunker」）。
> **这个判断对 .md/.txt 成立，对 PDF 不成立** —— ragent 敢"按 Block 类型切"，是因为它先把 PDF 还原成了 Markdown；
> 我们少了这一步，却沿用了同一套"按空行分段"的约定 ⇒ 站 29 实测：3 页 PDF 碎成 18 条"规则"，句子被拦腰截断。
>
> 本文档是**计划**，不是完成报告。每条都标了【读码】（读过 ragent 源码）/【实测】（本项目真机量过）。

---

## 0. 一句话结论

**要改的不是"切块大小"，是"切分的中间表示"**：
把「文档 → 纯文本 → 空行分段（叫它规则行）→ 再切一次」这套**两段式**，
换成 ragent 的「**文档 → 结构化 Block（标题/段落/列表/表格/图/代码）→ 按类型切 → 按标题分节打包 → 装配**」这套**一段式**。
**"规则"这个概念整个删掉** —— 知识库里存的是**块**，块的语义由文档结构决定，不由空行决定。

---

## 1. ragent 的写侧到底做了什么（读码 recap）

```
① 解析器注册表 ParserRegistry
   （MIME × 解析档位）→ 解析器；同一键被两个解析器认领 ⇒ 启动失败；
   查不到 ⇒ 抛错（不静默兜底）；启动自检：声明支持的扩展名必须被【精确】认领
   ├─ PDF / Word / PPT → MinerU（版面还原成 Markdown → commonmark AST → Block）
   ├─ Markdown / txt   → commonmark AST → Block
   ├─ Excel            → POI（保真档才走 MinerU）
   ├─ 图片             → ImageParser + VLM 图生文
   └─ text/* 长尾      → Tika（明确不碰 PDF/Word/PPT）

② 结构化 Block（7 种）
   HeadingBlock / ParagraphBlock / ListBlock / TableBlock / HtmlTableBlock / ImageBlock / CodeBlock
   每个 Block 带 Provenance（文件、sheet）

③ 分块 BlockAwareChunkerDispatcher
   注册表 key = Block 的【精确 Class】；找不到 chunker ⇒ 抛异常；
   标题块先过 HeadingHandler 更新【章节路径 outline】，正文块带着自己所属的章节路径往下走；
   切与不切的判据全类型统一：整块撑得住 toleranceChars 就不切，超了才按 maxChars 降级切，
   【切点一律落在结构边界】（表格行 / 列表项 / 句末）

④ 打包 ChunkPacker
   以「相邻两个标题之间」为一节；切口只落在节边界 ⇒ 【不做块级重叠】（节边界没有句子被切断）；
   minChars = maxChars/4 的碎块并回上一块（不单独占 topK 名额）；
   toleranceChars = maxChars × 3（为保完整性允许超目标）；
   大块会把紧邻的前导语捎进去（"检索入口与内容不能拆开"）

⑤ 装配 ChunkAssembler
   展示文本 content 原样落地；【章节上下文只补进向量文本 embedding_text】（按级判断正文没覆盖到的那几级标题）

⑥ 边界感知切分 TextSplitter
   切点回溯顺序：换行 → 中文句末（。！？）→ 英文句末（.!? 且后接空白）；
   normalize：修复被换行拆开的 URL + 合并中文词软换行（"商\n保通" → "商保通"）

⑦ 预算 ChunkBudget（用户唯一可配的自由度）
   maxChars（默认 1024，上限 8192）/ overlapChars（默认 maxChars/8）/ rowsPerChunk（默认 50）/ toleranceFactor（默认 3）；
   构造期做区间校验；【切法由文档结构唯一决定，用户只控体量与冗余度】
```

★ **ragent 里没有"规则行"这个概念**：关系表 `t_knowledge_chunk` 存的就是**块**
（`doc_id + chunk_index + content + embedding_text + content_hash + char_count`），
关键词路（ES BM25）查的也是这张表 ⇒ **"块表"在两个项目里是同一个角色**。

---

## 2. 我们现在错在哪（实测 + 读码对照）

| 维度 | ragent | agent-mvp（站 28/29） | 后果 |
|---|---|---|---|
| **中间表示** | 7 种结构化 Block | 纯文本 → 约定式"规则行" | ★ 没有结构 ⇒ 切块只能按字符下标 |
| **切分层数** | **一段式**（结构 → 块） | **两段式**（空行分段 → 再切） | 同一份文档被切两次，两次都可能切错 |
| **"规则"的判定** | 不判定，靠文档结构 | 空行 / Markdown 标题 | ★ **空行不是语义边界**（你的原话） |
| **PDF 解析** | MinerU 版面还原 → Markdown | Tika 抽纯文本 | ★ **实测：3 页 PDF → 18 条碎片，句子被截断** |
| **切点** | 结构边界（行/表格行/列表项/句末） | 框架 `TextChunker(PARAGRAPH)` 纯按下标 | 300 字符一刀 ⇒ 切在句子中间 |
| **上下文** | 章节路径进向量文本 | payload 只有 title/category/source | 碎块检索没有上下文 |
| **打包** | 按标题分节 + minChars 兜底 | 每个规则独立成块 | 碎块占满 topK |
| **块大小** | 1024 字符、不做块级重叠 | 300 字符 + 50 重叠 | 块偏碎、重叠偏多 |
| **治理** | 注册冲突启动失败 / 找不到 chunker 抛错 / 扩展名自检 | 白名单 + canParse 前置拒 | 我们弱一档（方向对） |
| **检索侧** | 多通道（向量/关键词/图/网）+ RRF + 精排 + 证据闸门 | 站 22~27 已做（向量 + 关键词 + RRF + LLM 精排 + 证据闸门） | ✅ **已对齐，本轮不动** |

---

## 3. 改造清单（文件级）

### 3.1 新增包 `com.example.mvp.knowledge.block`

| 文件 | 对应 ragent | 说明 |
|---|---|---|
| `Block.java` | `core/parser/model/Block` | 抽象基类：类型 + Provenance |
| `HeadingBlock` / `ParagraphBlock` / `ListBlock` / `TableBlock` / `HtmlTableBlock` / `ImageBlock` / `CodeBlock` | 同名 | 七种结构 |
| `Provenance.java` | 同名 | 来源（文件名、sheet） |
| `BlockType.java` | （ragent 靠 Class 区分） | 便于日志与自检 |

### 3.2 新增包 `com.example.mvp.knowledge.parser`（改造成 ragent 的形状）

| 文件 | 对应 ragent | 说明 |
|---|---|---|
| `StructuredDocumentParser.java`（端口） | `core/parser/DocumentParser` | `parseStructured(bytes, mime, options) → ParsedDocument(blocks)` |
| `ParsedDocument.java` | 同名 | blocks + metadata（parser、mimeType、block 数） |
| `registry/ParserRegistry.java` | 同名 | (MIME×档位) → 解析器；冲突启动失败；查不到抛错；**扩展名自检** |
| `registry/ParseProfile.java` | 同名 | FAST / FIDELITY 两档 |
| `MarkdownDocumentParser.java` | 同名 | commonmark AST → Block（Heading/Paragraph/List/Table/Code/Image/HtmlTable） |
| `TikaTextDocumentParser.java` | `TikaDocumentParser` | 只认领 `text/*` 长尾（**明确不碰 PDF**） |
| `pdf/PdfLayoutDocumentParser.java` | `MinerUDocumentParser` 的位置 | **本地 PDF 版面解析**（见 §5 的选型说明） |
| `TextCleanupUtil.java` | 同名 | 去 BOM / 行尾空白 / 压空行 |

### 3.3 新增包 `com.example.mvp.knowledge.chunk`

| 文件 | 对应 ragent | 说明 |
|---|---|---|
| `ChunkingService.java` | 同名 | 整文档单块 / 按类型分发，两个分支 |
| `blockaware/BlockAwareChunkerDispatcher.java` | 同名 | 精确 Class 查表；找不到 ⇒ 抛异常 |
| `blockaware/BlockChunker.java` | 同名 | 接口：`blockType()` + `chunk(block, ctx)` |
| `blockaware/HeadingChunker.java` | 同名 | 标题块：只更新路径 + 落草稿 |
| `blockaware/ParagraphChunker.java` | 同名 | 段落块：撑得住就不切 |
| `blockaware/ListChunker.java` | 同名 | 列表块：按项数切 |
| `blockaware/TableChunker.java` | 同名 | 表格块：按行数切（rowsPerChunk） |
| `blockaware/HtmlTableChunker.java` | 同名 | HTML 表格：按 `<tr>` 切 |
| `blockaware/ImageChunker.java` | 同名 | 图片块（P5 再做） |
| `blockaware/CodeChunker.java` | 同名 | 代码块（P6 可选，本项目用不到） |
| `blockaware/HeadingHandler.java` | 同名 | 章节路径（按 heading 级别弹栈） |
| `blockaware/ChunkPacker.java` | 同名 | 按标题分节 + minChars 兜底 + tolerance + 前导语捎带 |
| `blockaware/ChunkContext.java` | 同名 | outlinePath + budget |
| `text/TextSplitter.java` | 同名 | 边界回溯 + URL 修复 + CJK 软换行合并 |
| `model/ChunkDraft.java` / `Chunk.java` / `ChunkMetadata.java` / `ChunkBudget.java` / `ChunkAssembler.java` | 同名 | 草稿 / 成品 / 元数据 / 预算 / 装配 |

### 3.4 改造既有文件

| 文件 | 改什么 |
|---|---|
| `knowledge/extract/RuleExtractor.java` | ★ **删除**（"空行分段当规则"的根源） |
| `knowledge/service/KnowledgeRuleWriter.java` | ★ **删除**（规则行写入） |
| `knowledge/parser/DocumentParser.java`（旧，流式 + MIME） | 改名/并入 `StructuredDocumentParser`；`canParse` 白名单升级为注册表 |
| `knowledge/parser/TikaDocumentParser.java` | 改造：只认领 `text/*`，产出 `ParagraphBlock` |
| `knowledge/service/KnowledgeIndexService.java` | 改为「解析 → Block → 切块 → 写块表 + 向量表」 |
| `service/rag/KnowledgeIngestService.java` | 两处入口（`ingest` 全量 / `ingestDoc` 增量）都改成吃 `List<Chunk>` 而不是"规则行 + 再切" |
| `config/RagProperties.java` | `chunk-size/chunk-overlap` → 对齐 `ChunkBudget`（maxChars/overlapChars/rowsPerChunk/toleranceFactor） |
| `service/rag/KeywordChannel.java` / `BigramKeywordChannel.java` | 查的表从"规则行"变成"块行"（同一张表，语义变了） |
| `service/rag/HybridPolicySearch.java` / `PolicyTools` | 检索结果带 `outline_path` ⇒ 答复里的来源话术升级 |
| `postgres/migrations/V7__knowledge_chunk_model.sql` | 新迁移（见 §4） |
| `mvp-admin/src/views/knowledge/KnowledgeView.vue` | 「规则（3 条）」视图改成「块（N 块）」+ 章节路径 + 切块参数 |

### 3.5 新增依赖（实测：只有一个，且本地已有）

- `org.commonmark:commonmark:0.22.0`（Markdown → AST）+ `commonmark-ext-gfm-tables`
  —— **与 ragent 同版本**（ragent 的 `commonmark.version` = 0.22.0），
  【实测】本地 `~/.m2/repository/org/commonmark/` **已有**（commonmark / commonmark-ext-gfm-tables / commonmark-parent）⇒ **离线可取，不用联网**。
- **PDF 版面解析不新增依赖**：【实测】运行时 classpath 里**已经有 PDFBox 3.0.7**
  （`pdfbox` / `pdfbox-io` / `fontbox`，是 `tika-parsers-standard-package:3.2.3` 带进来的）
  ⇒ B1 方案可以直接用 `PDFTextStripper` 的**按坐标取词**模式拿版式信息，不用碰 MinerU。

---

## 4. 数据模型改造（V7 迁移）

### 4.1 `cs_knowledge` 从「规则行」变成「块行」

```sql
-- 加列
ALTER TABLE cs_knowledge ADD COLUMN IF NOT EXISTS chunk_index   INT  NOT NULL DEFAULT 0;
ALTER TABLE cs_knowledge ADD COLUMN IF NOT EXISTS embedding_text TEXT;          -- 向量文本（章节路径 + 正文）
ALTER TABLE cs_knowledge ADD COLUMN IF NOT EXISTS outline_path  TEXT[];         -- 章节路径
ALTER TABLE cs_knowledge ADD COLUMN IF NOT EXISTS content_hash   VARCHAR(64);   -- 幂等/去重
-- 唯一约束：doc_id → (doc_id, chunk_index)
ALTER TABLE cs_knowledge DROP CONSTRAINT IF EXISTS uk_doc_id;
CREATE UNIQUE INDEX IF NOT EXISTS uk_doc_chunk ON cs_knowledge(doc_id, chunk_index);
-- 种子行回填（人工写的完整规则天然就是 chunk_index=0 的块）
UPDATE cs_knowledge SET embedding_text = content WHERE embedding_text IS NULL;
```

> ★ **那 51 条种子语料怎么办**：它们是 **SQL INSERT 的行**（不是文件），每条都是一句完整规则
> ⇒ 天然就是"块"（`chunk_index=0`，`outline_path` 用 title 单级），**直接回填即可，不需要重新解析**。
> 但为了口径统一（语料与上传文档走同一条管线），**P3 会补 4 份真的源文件**
> （`after-sales-policy.md` / `promotion-policy.md` / `billing-policy.md` / `account-policy.md` ——
> 这四个名字现在只是 `source` 列里的字符串），让语料也走 Block 管线，评测口径才干净。

### 4.2 `cs_knowledge_vector`

- 已有 `payload jsonb` ⇒ 加 `outline_path` / `chunk_index` / `source` 即可（GIN 索引已在）。
- `embedding` 是 `vector(1024)` ⇒ **不能改维度**（换嵌入模型要重建全表，不在本轮范围）。

### 4.3 `cs_knowledge_document`

- 不动（还是"一个上传文件一行"）。但 `rule_count` / `chunk_count` 的语义会变：
  `rule_count` → `block_count`（改列名要动前端 + 迁移，注意 admin 侧没有这张表的读侧依赖）。

---

## 5. PDF 解析器：三条路（**这一条要你拍板**）

| 方案 | 做法 | 成本 | 效果 | 与 ragent 的关系 |
|---|---|---|---|---|
| **B1（推荐）** | **本地 PDFBox 版面解析**：PDFBox 直接抽每个文字块的坐标/字号 ⇒ 自己做版面启发式（按 y 聚行、按行距合并成段、按字号/加粗识别标题）⇒ 产出 Heading/Paragraph Block | 1~2 天 | 能把 PDF 恢复成"一段一规则"，句子完整 | **架构完全对齐**（同一个端口、同一个 Block 模型），只是"版面还原"这一步用自己写的启发式代替 MinerU |
| **B2** | 接 **MinerU**（ragent 原样）：本地 Docker 起 MinerU 服务，走"上传 → 轮询 → 拿 markdown" | 要额外部署一个服务（模型下载 + 内存/CPU 开销） | 版面还原质量最好，还能顺带拿表格与图生文 | ragent 原样 |
| **B3** | 白名单拿掉 `application/pdf`，只支持 md/txt/csv，UI 写明"PDF 请先转 Markdown" | 半小时 | 不产生碎行，但少一种格式 | 架构不变，能力砍一刀 |

★ 我的建议是 **B1**：把 PDF 解析做成**和 ragent 一样的端口**，本地实现先顶上，MinerU 作为同端口的另一个实现（配置切换）。
这样**架构按 ragent 来**，同时不把 demo 绑在一个外部服务上。B2 以后想加就是加一个实现类。

---

## 6. 分阶段实施（每阶段都有可验收的产出）

| 阶段 | 内容 | 验收标准（实测口径） |
|---|---|---|
| **P0 地基** | Block 模型 + Provenance + ChunkMetadata + ChunkBudget + **TextSplitter** | 单测全绿：切点必落句末（中文/英文）、CJK 软换行合并、URL 断行修复、overlap 夹取、预算构造期校验 |
| **P1 解析层** | ParserRegistry + Markdown 解析器 + Tika 文本解析器（产 ParagraphBlock）+ 扩展名自检 | 启动自检能拦住"声明支持但没人认领"的扩展名；`.md` 能解析出 Heading/Paragraph/Table/Code 块 |
| **P2 分块层** | Dispatcher + Heading/Paragraph/List/Table chunker + HeadingHandler + ChunkPacker + ChunkAssembler | 同一份 .md：块数可预期、**句子不被截断**、章节路径正确、碎块被并回上一块 |
| **P3 写侧接线** | V7 迁移 + `cs_knowledge` 改块语义 + 补 4 份源 .md + 种子语料重灌 + **删掉 RuleExtractor/RuleWriter** | 上传 .md ⇒ 块表里是块（不是规则行）；向量表 chunk 数 == 块数；旧 `<docId>-rN` 行清零 |
| **P4 读侧适配** | 检索返回块（带 outline_path/source/chunk_index）⇒ 工具答复带章节路径；关键词路查块表 | 同一问句的答复里能说出"来源文件 + 章节路径"；关键词路命中的是块文本 |
| **P5 PDF 解析器** | 按 §5 选型实现（推荐 B1） | ★ **同一份 3 页政策 PDF：块数从 18 降到个位数，且每块是完整句子/段落**（对比站 29 实测的 18 条碎片） |
| **P6 重测** | 黄金集 108 条全量重测 + 误召回检查 | ★ 站 27 的 **96/98（98%）是现基线** —— 换切法后必须重测，**基线变了要如实写进文档**（涨了也要写涨了，不能只报好数字） |
| **P7 管理面** | mvp-admin 的文档详情改成"块（N 块）"+ 章节路径 + 切块参数（ragent 的 ChunkerSettings 是用户可配的） | 页面上能看见章节路径；改参数能重切并看到块数变化 |
| **P8 文档** | `docs/interview/station30-rag-block-alignment.md` + 更新站 19/22/27 的基线引用 | 每条结论标【实测】/【读码】 |

### 明确不做（划线，防止范围膨胀）

- ❌ 不引 Elasticsearch（关键词路继续用 PG trigram/bigram —— 站 22 已实测中文短问句上 ES 级全文更差）
- ❌ 不做图检索 / LightRAG / Web 搜索通道
- ❌ 不做 VLM 图生文（图片块先只留 alt 文本与链接）
- ❌ 不换嵌入模型（`vector(1024)` 不动）
- ❌ 不重做检索侧（站 22~27 的混合检索 + RRF + 精排 + 证据闸门已经对齐 ragent）

---

## 7. 风险清单（提前说清楚）

| # | 风险 | 缓解 |
|---|---|---|
| R1 | 换切法 ⇒ 站 27 的 96/98（98%）可能掉（300 字符 → 1024 字符是大改） | P6 必须重测；**基线同步更新**，涨了跌了都写进文档；保留旧切法代码一个版本便于对比 |
| R2 | 种子语料是 SQL 行不是文件，"重新解析"无从谈起 | P3 补 4 份真 .md 源文件，让语料与上传文档同源同管线 |
| R3 | commonmark 是新依赖 | 【实测】本地 m2 已有 **0.22.0**（与 ragent 同版本）⇒ 离线可取；PDFBox 也已在 classpath ⇒ 实际只新增 commonmark 三个 artifact |
| R4 | PDF 版面启发式是"启发式"，不同排版效果不同 | 本项目只有 1~2 份 PDF 样本 ⇒ **样本不足的结论必须标注**；P5 的验收用同一份 PDF 做前后对比，不外推 |
| R5 | 工作量：P0~P7 约 8~10 个工作单元 | 每个阶段独立可提交、可回滚；每阶段结束跑全量单测 |
| R6 | 块变长（1024）⇒ 答复里引用一整块可能太长 | 答复话术要能从块里摘出最相关的句子（检索侧已有精排，重点是"引用粒度"而不是"块粒度"） |
| R7 | `vector(1024)` 是硬约束 | 嵌入模型不动 ⇒ 换切法不影响维度；但如果以后要换模型 ⇒ 全表重建，是独立一轮工作 |

---

## 8. 与"两段式"相比，这次改造到底改了什么（一句话版）

> **改之前**：文档 → 纯文本 → **凭空行猜"哪句是规则"** → 每条规则再切一刀 → 两套 id、两套文本、切点不可控。
> **改之后**：文档 → **结构化 Block（标题/段落/列表/表格…）** → 按类型切（切点落在结构边界）→ 按标题分节打包（不做块级重叠）→ 装配（章节路径进向量文本）→ **块表 + 向量表**。
> **知识库里的最小单位不再是"规则"，而是"块"；块的意义由文档结构给，不由空行给。**

---

## 9. 复现与验收入口（改完后）

```bash
cd agent-mvp
export JAVA_HOME="/d/Program Files/JAVA/jdk-21"
mvn -B -o clean test -Djacoco.skip=true              # 全量单测（含新增的切块单测）
python scripts/ApplySql.java postgres/migrations/V7__knowledge_chunk_model.sql
# 重新灌语料 + 重测
java -cp "target/classes;$(cat target/cp-run.txt)" com.example.mvp.verify.RagEvalRealCheck
```
