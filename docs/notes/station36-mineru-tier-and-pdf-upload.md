# 站 36：PDF 解析失败的真因 —— 档位（tier）与「问服务它支持什么」

> 现象：管理端上传 **PDF 全部 FAILED**，而 **docx 全部 READY**。
> 报错：`MinerU Tasks createTask HTTP 异常 code=400 error=invalid_request msg=Tier 'standard' is not available`

---

## 一、真因：自建服务只给 **flash / basic**，配置里写的是 **standard**

★ **服务自己会告诉你它支持什么**（能力发现接口）：

```bash
curl -s http://127.0.0.1:8000/v1/tiers
{"object":"list","data":[
  {"id":"flash","description":"Fast local text extraction.","current_model":"mineru-4.4.0"},
  {"id":"basic","description":"Basic parsing with local lightweight models.","current_model":"mineru-4.4.0"}]}
```

⇒ 只有 **flash / basic** 两档，**没有 standard / advanced**；
而 yml 的默认是 `tier: ${MVP_MINERU_TIER:standard}` ⇒ 提交即 400。

★ 服务其他信息（`GET /v1/health`）：`version 4.4.0`、`runtime.device = cpu`（本地 CPU 推理）、
`output_formats = [default, docx, html, latex]`、`sources = [upload, url]`。

⇒ **为什么 docx 反而成功**：`/v1/models` 里写着「**native documents always use flash**」
⇒ docx 走原生格式路径、**不调 MinerU** ⇒ 压根不碰 tier；
**只有 PDF/图片走 MinerU** ⇒ 全部撞上 400。
⇒ 现象是「一半成功」，极易误判成「解析器坏了 / MinIO 挂了 / MinerU 没起来」。

★ **为什么不能把档位写死在配置里**：自建部署装了什么模型、开了哪几档，是**每个部署自己的事**
（本机是 CPU 推理的 4.4.0，只给 flash/basic）⇒ 配置里写死一个值，必然在别的部署上再踩一次。

---

## 二、两道防线

### ① 配置层（`.env`，立即可用）

```
MVP_MINERU_SELF_HOSTED=true
MVP_MINERU_TIER=flash
```

★ 这两个键名在 yml 里是**占位符**写法（`${MVP_MINERU_TIER:standard}`）⇒ **环境变量名有效** ✔
（⚠️ 与 `rocketmq.name-server` 那条不一样：那个必须是 Spring 属性名，因为它在 yml 里没有占位符）

### ② 代码层（自动降级，长期正确）

`MinerUTasksClient#effectiveTier()`：

```
提交前 ⇒ GET {self-hosted}/v1/tiers  （懒加载 + 缓存一次）
  · 配置档位在列表里        ⇒ 原样用
  · 不在列表里              ⇒ 降到 flash（最便宜最快的那档）+ 打 WARN
  · 查不到 / 解析失败      ⇒ 按配置的来（宁可让服务端报错，也不自作主张换档）
  · 官方 SaaS 模式          ⇒ 不查（那里是【账号权益】，不在这个接口里）
```

★ 为什么要有 ②：档位是**运行时才知道**的事实 ⇒ 正确用法就是「问服务它支持什么」
（服务端本来就提供了 `/v1/tiers` 这个能力发现接口）。

**单测**（`MinerUTasksTierFallbackTest`，4 条，本地假服务不联网）：
① 不支持的档位 ⇒ 降级成 flash 且解析成功；
② 支持的档位 ⇒ 原样使用；
③ 官方模式 ⇒ **不查** `/v1/tiers`；
④ 探测失败 ⇒ 按配置的来（并让服务端的报错如实冒出来）。

---

## 三、活体验证（真 PDF，走完整写侧链路）

`scripts/verify_mineru_pdf_upload.py`：造一份最小但合法的 PDF（pdftotext 能抽出文字）→ 管理端上传
→ 断言 READY 且块里有正文 → 删掉探针文档（顺带复验删除路径）→ 清探针账号。

```
③ 上传 PDF：doc-ad57d6355a47 status=PENDING
④ 结果：READY | 块1 | 向量1 | err=-（用时 6.2s）
   blocks=1 | content=Refund arrives within 3 business days. Probe document for MinerU
   embedding_text=Refund arrives within 3 business days. Probe document for MinerU
⑤ 删除：code=0 ｜ 文档行=0 块行=0
⑥ 探针账号已清理（剩余 0）
```

应用日志（同一轮）：

```
[knowledge] MinerU Tasks 创建任务成功 taskId=job_fd99f0672ff05077e6a88f91
[knowledge] MinerU Tasks 文件上传成功 size=652
[rag] 增量入库：docId=doc-ad57d6355a47 ⇒ 1 条向量行
[knowledge] 索引完成：docId=doc-ad57d6355a47 ⇒ 1 个块 / 1 条解析块
[knowledge] 原文件已清理：docId=doc-ad57d6355a47 url=minio://mvp-knowledge/...
```

⇒ **档位修复生效：PDF 从「一律 400 失败」变成「6.2 秒 READY，文字抽出来了」。**

---

## 四、两条排查经验

1. **「一半成功」是个信号**：同一批上传里 docx 成功、PDF 全失败 ⇒
   **先分清哪条路径不调 MinerU**（原生格式走 Tika/文本路径），
   而不是盯着「解析器没起来」。
2. **服务端有能力发现接口就该用它**：`/v1/tiers`、`/v1/models`、`/v1/health`
   都是给客户端看的真相 ⇒ 把配置当默认值、把服务当权威。

★ 顺带记一个**坑**：排查脚本里的 SQL **别写中文常量** ——
Windows 上 psql 客户端是 GBK，SQL 里的中文会把它噎掉（**静默返回空**，不报错），
本站在查「切出来的块」时就被它骗了一次，以为块内容是空的。
⇒ 脚本里的 SQL 一律用 ASCII，中文放到 Python 侧格式化。
