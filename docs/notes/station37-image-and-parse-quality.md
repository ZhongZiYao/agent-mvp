# 站 37：补上【图片】缺口 + 公式 / 表格的解析质量实测

> 站 36 修好了 PDF 解析（档位），但顺带发现一个能力缺口：
> **自建 MinerU 服务本来就支持图片**（`/v1/models`：「PDF/image quality is selected per request via tier」），
> 而**我们的解析器只认领了 pdf / doc / ppt** ⇒ 上传图片会被
> 「暂不支持的文件类型：image/png」直接拒掉 ⇒ **能力在服务侧有、管线里没接**。
> 本站把这个缺口补上，并实测了**公式与表格的解析质量**。

---

## 一、图片缺口：怎么补的

### ① 两个 MinerU 解析器认领图片 MIME

`MinerUDocumentParser`（SaaS 版）与 `MinerUTasksDocumentParser`（自建版）各自的
`LAYOUT_MIME_TYPES` 加上：

```
image/png  image/jpeg  image/gif  image/webp  image/bmp  image/tiff
```

★ 为什么**两处都要改**：这两套实现认领**同一批 MIME**，而同一时刻只能启用其中一套
（自建 or SaaS）⇒ 只改一个 ⇒ 换部署方式时图片又不行了。

### ② `ParserRegistry.SUPPORTED_EXTENSIONS` 加图片扩展名

```
png  jpg  jpeg  gif  webp  bmp  tif  tiff
```

★ 这个集合不只是「声明」——**启动自检会拿它逐个探测**：
「这些扩展名探测出来的 MIME，必须被某个解析器**精确认领**」⇒ 少认一个 ⇒ **应用起不来**。

### ③ 补扩展名推导（`extFromMime`）

★ 为什么需要：上传给 MinerU 的文件名**必须带扩展名**（MinerU 靠它识别格式），
而没有原始文件名时要从 MIME 反推 ⇒ 图片也要能推出 `.png / .jpg / …`（推不出来只能给 `.bin`）。

### ④ 上传被拒时的提示文案

原来写死了「支持 txt / md / csv / html / pdf / doc / docx / ppt / pptx」⇒ 补上图片，
并写明「pdf / doc / docx / ppt / pptx **与图片**走 MinerU 版面解析」。

### ⑤ 单测

`ParserRegistryTest` 新增 **站 37-01**：六个图片 MIME 都要
① `canParse` 为真 ② **必须由 MinerU 认领**（不是 Tika 文本路）③ 启动自检不抛。

★ 顺带验证了「认领缺失 ⇒ 明确报错」这条纪律：改完代码**没重启实例**时，
上传 PNG 得到的是
`未找到 MIME [image/png] 在档位 [fast] 下对应的解析器` ⇒ **不是静默失败**，很好。

---

## 二、公式 / 表格 / 图片的解析质量（实测）

素材（`scripts/verify_parse_quality.py` 现造，真实走管理端上传链路）：
① 带文字的 PNG（matplotlib 画）② 含真表格 + 真公式的 PDF（reportlab 表格 + matplotlib mathtext 公式图）
③ Markdown（3 表 + 3 公式 + 3 代码块）④ HTML（表格）

### 结果

| 素材 | 结果 | 质量观察 |
|---|---|---|
| **PNG（带文字）** | READY，6.5s | ★ **OCR 完全准确**：「Refund arrives within 3 business days.」＋「Shipping fee compensation cap is 8.8 yuan.」—— 连 8.8 这个数字都对 |
| **PDF（表格+公式）** | READY，6.1s | ★ **表格完整保留**（表头＋分隔行＋所有数据行，仍是 markdown 表格）；★ **公式没被识别** ⇒ 变成图片引用 `images/page_0_image_*.jpg` ⇒ **公式内容进不了向量** |
| **Markdown（表+公式+代码）** | READY，1.3s，**3 块** | ★ **按 `#` 标题分节**（三节各一块），**表格与公式各自完整留在本节里，没有被切碎** ✔；公式 LaTeX 源码保留 ✔（markdown 源本来就有）；代码块正文保留、**丢了语言标记** |
| **HTML（表格）** | READY，1.2s | ⚠️ **HTML 表格降级成 Tab 分隔纯文本**（`Channel<TAB>Days<TAB>Cap`）⇒ **结构没了，单元格内容还在**（走 Tika 文本路，不经 MinerU） |

★ **两个能力分层要看清**：
- **解析层**（MinerU）：PDF/图片 → 结构化 Markdown（表格保结构、公式→图片）
- **切块层**（BlockAwareChunker + Table/HtmlTable/Code/ImageChunker）：Markdown → 按结构切块

⇒ **HTML 的表格降级发生在解析层**（Tika 出的是纯文本，压根没有表格结构可保）；
**PDF 的公式变图片也发生在解析层**（MinerU 这套部署没做公式识别）。

---

## 三、★ 关键定位：**公式变图片是「部署侧没装公式模型」**

容器日志里加载的 ONNX 引擎**只有三种**：

```
ONNX session ready: kind=ocr_det    ← 文字检测
ONNX session ready: kind=ocr_rec    ← 文字识别
ONNX session ready: kind=layout     ← 版面分析
```

⇒ **没有 `kind=formula`**（也没有专门的表格结构引擎）
⇒ **这套自建部署根本没有公式识别模型** ⇒ 版面分析把公式区域判成「图片」⇒ 输出图片引用。

⇒ 结论：**这不是我们代码的锅**。
- 我们的代码侧已经做的是「把公式原样交给 MinerU、结果照收」—— 没丢内容（图片引用还在）；
- 要让公式变成 LaTeX，得在 **MinerU 侧装公式模型**（或改用官方 SaaS，那边公式/表格是全的）。

★ 顺带两条部署事实（都实测到）：

| 事实 | 出处 | 影响 |
|---|---|---|
| **ONNX 跑在 CPU** | `ONNX device selection failed; using CPU: Vulkan create instance failed (-9)` | 解析慢（~2.3s/页） |
| **`max_concurrent_jobs: 1`** | `GET /v1/usage` | ⇒ **写侧吞吐瓶颈在 MinerU 服务（单并发），不在 MQ** ⇒ 批量上传时文档会长时间停在 PENDING |

---

## 四、★ 档位不是「快慢」，是「做不做版面/公式分析」

服务对两档的描述：
- `flash` = "Fast local **text extraction**"（只抽文本）
- `basic` = "**Basic parsing** with local lightweight models"（完整解析）

⇒ 对着实测看：**flash 与 basic 在表格上没差别**（表格本来就是文本），
**公式都是图片**（因为压根没有公式模型）⇒ 在这套部署上，**flash 与 basic 的质量差异很小**。

⇒ 但**降级策略仍应质量优先**（basic → flash）：换到装全模型的部署上，basic 才是对的。
⇒ 已改 `MinerUTasksClient#effectiveTier()`：降级时**优先 basic**，flash 只兜底；
`.env` 也从 flash 切到 **basic**。

★ 另注：自建服务对**原生格式（docx/pptx/xlsx）永远走 flash**（`/v1/models`：
native documents always use flash）⇒ 原生格式不需要版面分析，档位对它无意义。

---

## 五、★ 踩到的两个坑（都记下来）

1. **dump 方式骗人**：第一轮我用 `select content ...` 直接按行切 ⇒
   **psql 把「一个含换行的块」按行返回** ⇒ 我一度以为「表格被拆成一行一块、切块器坏了」
   ⇒ 实际是**一个块**。修正：dump 带块标记（`select '@@B'||chunk_index||'@@'||content ...`）。
   ★ **查「切块结果」必须带标记**，否则 psql 的多行返回会伪装成多块。
2. **脚本里的 SQL 别写中文常量**（站 36 已记）：Windows 上 psql 客户端是 GBK，
   会把 SQL 噎掉并**静默返回空**。

---

## 六、结论与待办

**已补**：图片上传（认领 + 扩展名 + 推导 + 文案 + 单测），**实测 OCR 准确**。

**已定位的三个质量问题**（**都在解析层，不是切块层**）：

| # | 问题 | 归因 | 怎么解 |
|---|---|---|---|
| 1 | PDF 里的**公式 → 图片引用** | **部署侧没装公式模型**（容器只有 ocr_det/ocr_rec/layout） | MinerU 侧装公式模型，或换官方 SaaS；我们代码不用改 |
| 2 | **HTML 表格 → Tab 纯文本** | HTML 走 Tika 文本路，**不经过 MinerU** | 要保结构 ⇒ 让 HTML 也走结构化解析器（当前 Tika 出纯文本） |
| 3 | 代码块**丢语言标记** | 切块器只保留代码正文 | 小事；要保标记要改 `CodeChunker` |

★ **好消息**：**表格（PDF 与 Markdown 路径）与章节切块质量都是好的** ——
Markdown 长文档（max-chars 调到 256）按三个 `#` 标题切成三块，
每块的表格与公式都完整，**没有出现「表格被切碎」**。

★ **另有一条运营事实**：MinerU 服务 `max_concurrent_jobs=1` ⇒
批量上传时文档会停在 PENDING 排队 ⇒ **写侧吞吐的瓶颈在解析服务，不在 MQ**。
