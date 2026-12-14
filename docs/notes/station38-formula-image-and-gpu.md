# 站 38：公式识别（推翻站 37 的结论）+ 前端开放图片 + 默认走自建 + GPU 方案（备而不用）

> 站 37 断言「PDF 里的公式没被识别（变成图片引用）」。
> 本站用 **2×2 对照实验**把它**推翻**：那是**素材缺陷**，不是能力缺失。
> 顺带把「图片上传」「默认走 SaaS」「要不要上 GPU」三件事一并处理。

---

## 一、★ 站 37 的「公式没识别」结论**作废** —— 是我的素材缺陷

站 37 的公式是用 matplotlib 渲染成 **PNG 再嵌进 PDF** ⇒
在 PDF 里它就是**一张位图** ⇒ 版面分析把它判成 `image`（**完全正确的行为**）。

⇒ 测的其实不是「公式识别能力」，而是「图片识别能力」。

★ **重做素材**（`scripts/make_vector_pdf_assets.py`）：改用 matplotlib 的 `PdfPages` ⇒
- 公式 = **mathtext 矢量**（真文字 + 路径，不是位图）
- 表格 = matplotlib 原生 `ax.table`（真带框线）

---

## 二、2×2 对照实验：**公式识别不需要 vlm、不需要 GPU**

| | 位图公式（站 37 素材） | 矢量公式（站 38 素材） |
|---|---|---|
| **basic**（ONNX 小模型：ocr_det/ocr_rec/layout） | `type: image` ✘ | **LaTeX ✔** |
| **standard**（+VLM `MinerU2.5-Pro-2605-1.2B-GGUF`） | `type: image` ✘ | **LaTeX ✔**（更规整） |

basic 档的输出（矢量素材）：
```
Energy relation: $E = m c ^ { 2 }$
Gradient: $\begin{array} { r } { \frac { \partial \mathcal { L } } { \partial w _ { i } } = \displaystyle { \sum _ { j } } \delta _ { i j }   r _ { j } , } \end{array}$
Delay: $\Delta t = \operatorname* { m a x } ( 0 , \mathrm { d a y s } - \mathrm { b a s e } )$
$$
\int_{0}^{\infty} e^{-x^2}   dx = \frac{\sqrt{\pi}}{2}
$$
```

⇒ **结论一**：公式识别**是版面分析的能力**（basic 档就够），**不是 vlm 的能力**。
⇒ **结论二**：standard/vlm 的价值是**公式更规整**（少了 `\begin{array}` 包裹与多余逗号），不是「能不能识别」。
⇒ **结论三**：**GPU + vlm 这一整套改造（VLM 模型 ~1GB 下载、CUDA 镜像重建、compose GPU 服务）本轮【不必要】**
（GPU 部署文件已备好，见第六节 —— 要吞吐时再用）。

★ 顺带把站 36 的档位策略**修正为质量优先**（basic → flash）：
自建服务给的 flash 是 "Fast local **text extraction**"（只抽文本）、basic 是 "**Basic parsing**"
⇒ 降级时应优先 basic。

---

## 三、★ 公式**进了向量**（含一次假阴性纠正）

矢量公式 PDF 走完整上传链路后（`cs_knowledge` / `cs_knowledge_vector`）：

| 位置 | 含 LaTeX |
|---|---|
| 块表 `content`（展示文本） | ✔ |
| 块表 `embedding_text`（向量文本） | ✔ |
| 向量表 `content`（= 向量文本 JSON） | ✔ |

★ **我第一次判「向量里没有 LaTeX」是【检查函数错了】**：
拿字面 `\frac` 去搜 **JSON 转义后**的 `\\frac` ⇒ 假阴性。
（连着第三次栽在「检查手段骗人」上，见第八节。）

**门禁**：`FormulaAndTableVectorTextTest` 站 38-01 —— 公式必须**同时**出现在展示文本与向量文本里
（否则就是「模型看到了、但检索不到」）。

---

## 四、★ 新发现的质量风险：**MinerU 的 OCR 把 "-" 认成 "1"**

真实 MinerU 输出的 markdown（矢量素材）：
```
| Channel | Days | Cap |
| Alipay | 3 | 1 |      ← 原表是 "-"
| Bank card | 5 | 1 |    ← 原表是 "-"
| Wallet | 1 | 1000 |
```

⇒ **一个原表里不存在的数字 "1" 被写进了向量文本**（`Cap: 1`）
⇒ 检索会匹配到**假事实**（"这个渠道的上限是 1"）。

★ **排查结论**：**不是 `TableChunker` 的渲染 bug** —— 它的两个渲染
（`renderMarkdownTable` 与 `renderKeyValueRows`）用的是**同一批 rows**，
逐值比对完全一致 ⇒ 是 **MinerU 侧的 OCR 误识别**（破折号与数字 1 在 OCR 里极易混）。

⇒ **使用建议**：表格里表示「无 / 不适用」**别用 `-`**，用 `N/A` / `无` / `—`。

★ **门禁**（把「渲染层不许改数据」钉死）：
- 站 38-02：同一列的每个值在「展示表」与「列名: 值」两份文本里必须**逐个一致**
- 站 38-03：表格**整体成块**（不被逐行切碎）

---

## 五、前端开放支持的格式（**图片传不上去的真因**）

管理台有**两道门**都拦图片：
1. `<el-upload accept>` ⇒ 文件选择器**直接过滤掉** `.jpg/.png` ⇒ **选都选不中**
2. `handleChange` 的客户端校验（`ACCEPTED_EXT` 不含图片）⇒ 选到了也会被踢掉并报错

⇒ 两处都改，且清单与后端 `ParserRegistry.SUPPORTED_EXTENSIONS` **逐项一致**
（不一致就会出现「界面说支持、后端拒收」或反过来）。

> ★ 顺带修正：清单原来还漏了 `markdown / text / htm / json / xml`
> （后端一直认领，界面却拦）⇒ 现在两边完全对齐。

★ tip 文案同步更新（图片 OCR、表格结构化、公式现状、Excel 不支持）。

**实测**：图片（PNG）上传 → READY 6.5s，**OCR 文字完全准确**（连「8.8 yuan」这个数字都对）。

---

## 六、默认走自建 MinerU（文件不出本机）

```yaml
# ★ 站 37：默认走【本机自建 MinerU】⇒ 文件不出本机
#   （原来默认 SaaS，等于默认把文件内容发到公网 —— 管理台文案里其实一直在提醒这件事）
self-hosted: ${MVP_MINERU_SELF_HOSTED:true}
```

★ SaaS 那套代码**保留**（`mvp.mineru.self-hosted=false` 时启用），只是不再是默认。

---

## 七、GPU 方案：**备而不用**（文件已备好）

| 事实 | 实测 |
|---|---|
| 本机 GPU | **RTX 5070 / 8 GB 显存**（已用 1.7 GB） |
| Docker 直通 | ✅ `docker run --gpus all` 跑通 nvidia-smi（Runtimes 含 nvidia） |
| Docker 卷空间 | 1007 G 卷 / **912 G 可用**（不在 C: 那个 95% 的盘上） |
| ONNX 现在跑在哪 | **CPU**（`ONNX device selection failed; using CPU: Vulkan create instance failed (-9)`） |
| VLM 引擎 | llama-cpp（**基础包自带** ⇒ 不必装 torch/vllm，省掉 8~15 GB） |

⇒ 已备好（**但本轮不建**，因为公式识别不需要它）：
- `deploy/mineru/Dockerfile.gpu` —— CUDA 12.8 + cuDNN 9 + `onnxruntime-gpu` + `llama-cpp-python[cu128]`
- `docker-compose.yml` 的 `mineru-gpu` 服务（`profiles: ["gpu"]`，端口 8001，与 CPU 版并存、共用模型卷）
- `scripts/make_vector_pdf_assets.py` / `scripts/probe_mineru_formula.py`（直连服务测公式，可对比档位）

★ **什么时候才值得建**：批量上传、CPU 解析成为瓶颈（实测 CPU 上 ~2.3 s/页，
且服务 `max_concurrent_jobs=1` ⇒ 批量上传会长时间停在 PENDING）。

> ★★ **站 39 的后续（已撤回）**：站 39 把上面那套 GPU 方案**真正建起来并实测了**，
> 结论是 **MinerU 4.x 在本机一件都上不了 GPU**（VLM 自带二进制只有 CPU/Vulkan 后端、
> 通用 ONNX 在 Linux 固定 CPU、连表格模型都被 `device="cpu"` 改回去、容器里没有 Vulkan ICD）；
> 且 standard 档在 CPU 上比 basic 慢 2.8 倍 ⇒
> **GPU 镜像、compose 的 gpu 服务、standard 模型（合计约 11.2GB）已全部删除**，
> 档位默认回到 **basic**、并发回到 MinerU 默认 **1**。
> 完整证据与撤回理由见 `station39-batch-upload-and-gpu.md`。

---

## 八、★ 三个「检查手段骗人」的坑（本站连栽三次）

| # | 坑 | 现象 | 真相 |
|---|---|---|---|
| 1 | **素材是位图公式** | 「公式没被识别」 | 测的是图片识别，不是公式识别 |
| 2 | **拿字面 `\frac` 搜 JSON 转义文本** | 「向量里没有 LaTeX」 | 假阴性：向量里**有** |
| 3 | **`contains("Cap: 1")` 撞上 `Cap: 1000`** | 「'-' 被渲染成 '1'」 | 假阳性：渲染**没**改数据，是 OCR 认错了 |

（加上站 36/37 的两个：psql 多行返回伪装成多块、psql 中文常量静默返回空。）

★ **教训**：**「实测结论」和「检查手段」要分开验** —— 结论写进文档前，
先用**另一种手段**复现一次（换素材 / 换查询方式 / 单测复现），否则很可能在报告一个不存在的问题。

---

## 九、结论清单

| # | 结论 | 状态 |
|---|---|---|
| 1 | 公式识别**不需要 vlm、不需要 GPU**（basic 档 + 矢量公式即可） | ✅ 实测 |
| 2 | 公式**能进向量**（展示文本 + 向量文本都有 LaTeX） | ✅ 实测 + 门禁 |
| 3 | 表格在 PDF / Markdown 路径**完整保留**、整体成块 | ✅ 实测 + 门禁 |
| 4 | MinerU 的 **OCR 会把 "-" 认成 "1"** ⇒ 事实污染进向量 | ⚠️ 新发现（部署侧） |
| 5 | 图片上传被**前端两道门**拦住 ⇒ 已开放，OCR 实测准确 | ✅ 已修 |
| 6 | 默认走**自建 MinerU**（文件不出本机），SaaS 代码保留 | ✅ 已改 |
| 7 | GPU + vlm **本轮不必要**（文件备好，要吞吐时再启用） | ✅ 决策 |

---

## 十、图片「解析不出文字」时怎么处理（实测三种）

| 素材 | 文档状态 | 块表 | 向量表 | 后果 |
|---|---|---|---|---|
| 图片**有文字**（"Refund arrives within 3 business days."） | READY | 1 行（OCR 文字） | **1 行**（同样的文字） | ✅ 正常可检索 |
| 图片**纯图形、无文字** | READY | 1 行（`images/page_0_chart_0.jpg`） | **0 行** | ⚠️ **进不了检索**，但状态显示 READY（**状态误导**） |
| 图片**只有 1 个字符** | **FAILED** | 0 | 0 | ✅ 明确报错：「文档里没解析出任何内容（空文件或格式不符）」 |

★ 结论：
1. **图片的可用性完全取决于 OCR 能不能抽出文字** —— 抽出来了就正常进向量；
2. 抽不出来时**行为不一致**：纯图形 = 「有块无向量、状态 READY」（能看见但搜不到），
   极少文字 = 「FAILED + 明确报错」。
   ⇒ **建议**：把「块里只有图片引用、没有可检索文本」这种文档标成**不可检索**
   （或干脆不切这种块），否则管理台显示「就绪」而用户搜不到，是**最难查的一类问题**。
3. ★ 框架内部的确切原因**还没定位**（框架用的是已弃用的 `DocumentMetadata` API，
   日志里既没有跳过告警也没有 SQL 记录）⇒ 记为**待定位**，不影响主链路。

---

## 十一、异步边界：MQ 到底让哪一段变异步

```
上传接口（HTTP）                      消费端（MQ）
─────────────────────────────        ─────────────────────────────
① 校验（类型/大小）                   ④ 读原文件（MinIO）
② MIME 探测                          ⑤ 版面解析 / 文本抽取（MinerU 或 Tika）
③ 存对象 + 文档行落库（PENDING）      ⑥ 结构化切块
④ 投递 MQ 消息  ────────────────►    ⑦ 逐块嵌入（bge-m3）
⑤ 【立刻返回】                        ⑧ 向量 upsert + prune
                                      ⑨ 文档行 → READY / FAILED
```

★ **异步的只有「解析→切块→嵌入→入库」这一段**；上传接口本身无论同步异步都很快
（只有「存对象 + 落一行 + 发消息」）。

★ **没配 MQ 时会怎样**：`ChunkTaskDispatcher` 返回 false ⇒
`KnowledgeAdminService#upload` **当场同步切块**（`runIndex(docId, operator)`）⇒
**上传接口要等 MinerU 解析完**（CPU ~2.3 s/页 ⇒ 一份 10 页 PDF 要等 20+ 秒）。
⇒ **这才是「开了 MQ 上传快很多」的真正来源**：不是解析变快了，是**等待从接口挪到了后台**。

★ **reindex 接口**也支持 `mode=sync|async`（dev 与排障时用同步）。

---

## 十二、批量上传时到底卡在哪（别卡错对象）

| 环节 | 是不是瓶颈 | 实测 |
|---|---|---|
| 上传接口 | ❌ 不是 | 存对象 + 落行 + 发消息，< 1 s |
| **MinerU 解析** | ✅ **是** | CPU ~2.3 s/页，且服务 `max_concurrent_jobs=1`（单并发）⇒ 文档在队列里排 |
| 切块 | ❌ 不是 | 毫秒级 |
| 嵌入（bge-m3） | ❌ 不是（68 块 ~20 s，量小时无所谓） | 比解析快 |
| **检索（读侧）** | ❌ **不卡** | 检索查的是**已入库**的块/向量 ⇒ 新文档没切完只是「还召不到」，**已有内容的检索照常** |

⇒ 准确说法：**批量上传卡的是「新内容何时可被检索到」，不是「检索本身卡住」**。
⇒ ★ **站 39 的后续**：上 GPU 这条路**实测走不通**（MinerU 4.x 在本机选不到 GPU），
且并发 4 的收益只有端到端 1.22× ⇒ **GPU 镜像与 compose 的 gpu 服务已删**，
档位默认 basic、并发默认 1。详见 `station39-batch-upload-and-gpu.md`。

---

## 十三、各类格式在解析侧怎么走

| 格式 | MIME 探测 | 解析器 | 产物 | 走 MinerU？ |
|---|---|---|---|---|
| md / markdown | `text/x-web-markdown` 等 | `MarkdownDocumentParser` | commonmark AST → 结构化块（标题/段落/列表/表格/代码/图片） | ❌ |
| txt / text | `text/plain` | `MarkdownDocumentParser` | 同上（当 md 解析，至少能拿到结构） | ❌ |
| csv / html / htm / json / xml / rtf | `text/csv`、`text/html`、`application/json`、`application/xml`、`application/xhtml+xml`、`application/rtf` + `text/*` 通配兜底 | `TikaTextDocumentParser` | Tika 抽**纯文本** → 按空行分段 → 段落块 | ❌ |
| pdf / doc / docx / ppt / pptx | `application/pdf`、`application/x-pdf`、`application/msword`、`…wordprocessingml`、`…ms-powerpoint`、`…presentationml` | `MinerU`（自建 Tasks API / SaaS 二选一） | 版面解析 → **Markdown** → 结构化块 | ✅ |
| png / jpg / gif / webp / bmp / tiff | `image/*` | 同上 | 版面解析 → **OCR** 抽文字 → 块（图片本身保留成图片引用） | ✅ |
| xls / xlsx | — | **没有解析器** | **上传被明确拒** | ❌ |

★ 三个要点：
1. **最终产物都一样**：所有格式都变成「块」进 `cs_knowledge`，再进向量表 ⇒
   **检索侧完全不知道它原来是什么格式**。
2. **「转 md」只对 MinerU 那条路成立**：版面解析的产物就是 Markdown；
   md/txt 本身就是 md 源；html/csv/json/xml 走 Tika 抽的是**纯文本**（没有 Markdown 结构）。
3. **Excel 暂不支持**的原因：需要 POI 解析器（ragent 那边有 `ExcelDocumentParser`），我们没搬
   ⇒ 注册表不认领 ⇒ 上传被**明确拒**（而不是「存了文件、切不出块」那种更阴的失败）。
