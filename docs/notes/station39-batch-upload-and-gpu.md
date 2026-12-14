# 站 39：批量上传状态不刷新（真因 + 修法）+ MinerU 并发/档位/GPU 的实测与撤回

> 站 39 处理三件事：
> ① **用户报的 bug**：批量上传后「数据库 READY、界面还显示待处理，手动刷新才变」；
> ② **性能**：把 MinerU 从 `max_concurrent_jobs=1` 提并发、换 standard 档、上 GPU；
> ③ **GPU 可行性**：查清 MinerU 4.x 在本机到底能不能把解析跑在 GPU 上。
>
> 结论先给：
> - **bug 的真因不是「SSE 丢了帧」，而是【两个应用实例共用同一个 MQ 消费组】**——
>   消息被谁抢到就在谁那边解析，状态事件（进程内总线）只发给处理它的那台 ⇒ 另一台界面永远停在旧值。
> - **GPU 在本机跑不起来（对主链路）**：MinerU 4.x 的 VLM 没有 CUDA 构建、通用 ONNX 在 Linux 固定 CPU、
>   连表格模型都被一句 `device = "cpu"` 改回去、容器里没有 Vulkan ICD ⇒
>   「standard 档 + GPU 更快更优」在当前环境**不成立**。
> - ★ **决定（已执行）**：GPU 与 standard 这条线**整条撤回**（镜像、compose 服务、模型文件全删，
>   省 9.67GB + 1.2GB）；**并发回到 MinerU 默认 1**；**档位默认 basic**。
>   唯一保留的是 **bug 修复**（SSE 三层加固 + 解析中断不判死）。

### ★ 本轮实测数字汇总（全部可复现）

| 项 | 对照 | 实测 |
|---|---|---|
| 批量 20 份 PDF（MinerU 并发 1 → 4） | 端到端 | **138.2s → 113.3s**（1.22×） |
| MinerU 服务端 8 份（并发 1 → 4） | 只压服务端 | **59.3s → 37.7s**（1.57×） |
| MinerU 服务端 8 份（并发 4 → 8） | 只压服务端 | 37.7s → 36.9s（**收益 < 3% ⇒ 甜点是 4**） |
| 档位 basic → standard（单份，热态） | CPU 上 | **4.7s → 13.1s**（**慢 2.8 倍**） |
| SSE 事件完整度（隔离消费组后） | 20 份 | **40 条事件（PENDING 20 + READY 20）一条不丢** |
| 隔离前（两实例共用消费组） | 20 份 | 只收到 9~11 个 READY ⇒ **界面卡在「待处理」** |
| 解析轮询被中断 | 20 份 | 3 份被判 FAILED（后被 MQ 重试救回）⇒ **已改成中断不判死** |
| GPU 镜像 | providers | `['TensorrtExecutionProvider','CUDAExecutionProvider','CPUExecutionProvider']`（**有 CUDA，但选型用不上**） |

★ **由此做出的决定（已执行）**：
GPU 镜像（9.67GB）+ compose 的 gpu 服务 + standard 模型（1.2GB）+ 并发改造 **全部撤回**；
默认档位回到 **basic**、并发回到 MinerU 默认 **1**；
**只保留 bug 修复**（SSE 三层加固 + 解析中断不判死）与回归脚本 `verify_batch_upload_stream.py`。

---

## 一、★ bug 真因：不是「SSE 丢帧」，是【消息被另一个实例消费了】

### 1.1 现象与第一反应

用户实测：**20 多份大批量**上传时，管理台状态卡在「待处理」，数据库里其实已经 READY；
**小批量没问题**，必须手动刷新页面。

第一反应是「SSE 被并发写打断」——`SseEmitter` 确实非线程安全，
批量上传时多个 MQ 消费线程同时 `send` 会抛 `IllegalStateException`，
原实现直接 `emitter.complete()` 把连接结束掉 ⇒ 后续事件全丢 ⇒ 界面停在旧值。
这条**是真的**（已修），但它**不是本轮实测到的主因**。

### 1.2 实测过程（`scripts/verify_batch_upload_stream.py`）

新写的端到端脚本：连上 SSE → 批量上传 N 份 → 数收到的 `document` 事件 → 查库里的真实状态。

第一轮（20 份 PDF，MinerU 并发 1）：

```
④ 全部解析完成：127.1s        状态分布：READY=20
⑤ SSE 事件：document 37 条 {'PENDING': 20, 'READY': 10}   ⇒ 丢了 10 份的 READY
```

**库里 20 份全 READY，前端只收到 10 个 READY 事件。**

### 1.3 ★ 逐份对账，找到「事件去哪了」

把脚本收到的每条事件与日志里的每条解析记录对起来：

| 文档 | 库里状态 | 8096 实例日志里有解析记录吗 | READY 事件到了吗 |
|---|---|---|---|
| batch-6 / 9 / 10 | READY | **没有**（连「收到切块任务」都没有） | ❌ |
| batch-17 / 18 / 19 | READY（先 FAILED 后重试救回） | 有 | ❌ |

⇒ **这 3 份根本不是这个实例解析的** ⇒ 消息被**别的进程**消费了。

查进程（本机）：

```
PID=102044 | ...idea_rt.jar... com.example.mvp.MvpApplication     ← ★ IDEA 起的 8088 实例
PID=97000  | --server.port=8096                                    ← 我的临时实例
```

★ **两个应用实例在跑，共用同一个 MQ 消费组**（`mvp-knowledge-chunker`）
⇒ RocketMQ 把 20 条消息**分给两个实例**
⇒ 谁消费谁解析、谁发状态事件
⇒ **另一边的 SSE 永远收不到那个状态变化**（事件总线是**进程内**的 `KnowledgeDocumentEventBus`）。

### 1.4 ★ 决定性对照：把消费组隔开，事件一条不丢

给临时实例换成独立 topic + 独立消费组（`ROCKETMQ_TOPIC_KNOWLEDGE_CHUNK` / `ROCKETMQ_CONSUMER_GROUP_KNOWLEDGE`），
同样的 20 份再跑一次：

```
④ 全部解析完成：138.2s        状态分布：READY=20
⑤ SSE 事件：document 40 条 {'PENDING': 20, 'READY': 20}
   帧统计：{'document': 40, 'snapshot': 21, 'other': 1, 'bad_json': 0, 'no_data': 0}
   ⇒ ★ 没丢帧：每份文档的 READY 都推送到了
```

⇒ **隔离消费组后：40 条事件（20 PENDING + 20 READY）一条不落。**
⇒ 丢事件的根因**确定**：多实例 + 同消费组 + 进程内事件总线。

### 1.5 修法：三层，从「不丢」到「自愈」

| 层 | 做法 | 解决什么 |
|---|---|---|
| ① 连接层 | 每条连接一把 `ReentrantLock`，`send` 串行化 | 并发写不再把连接掐断（`SseEmitter` 非线程安全） |
| ② 补偿层 | 连接建立即推一帧**全量快照**（`event: snapshot`） | 断线窗口内的变化立刻补回 |
| ③ 兜底层 | **每 5 秒比一次「状态指纹」，变了就再推一帧快照** | 不再依赖「一帧不落」：事件被别的实例消费、被中断、连接刚断 ⇒ **最迟 5 秒自愈** |

③ 是关键：状态是**多实例共享的数据库**里的事实 ⇒ 兜底通道必须**以数据库为准**，而不是以事件为准。

前端对应改动（`mvp-admin`）：

- `types/api.ts`：新增 `{ type: 'snapshot'; documents: KnowledgeDocumentVO[] }`；
- `api/sse.ts`：`toKnowledgeEvent` 解析 snapshot 帧（非法数据返回 `null`，缺 `docId` 的项过滤掉）；
- `store/knowledge.ts`：`replaceDocuments`（整表替换）+ `syncDocuments`（流刚连上时静默对账）。

### 1.6 顺带修掉的第二个坑：解析轮询被中断 ⇒ 文档被判 FAILED

第一轮实测里有 3 份报 `MinerU 自建解析轮询被中断` ⇒ 文档被标 FAILED ⇒
界面先闪一下「失败」，还白白触发一次 MQ 重投（同一份文件再解析一遍）。
（后来被 RocketMQ 重试救回 READY，所以最终状态是对的，但过程是脏的。）

根因：`MinerUTasksDocumentParser#awaitCompletion` 在 `Thread.sleep` 轮询时，
**消费线程被中断**（RocketMQ 的 rebalance / 消费者重启会取消消费线程）⇒ 抛 `InterruptedException` ⇒ 旧代码直接判死。

★ **中断只影响本线程的等待，与远端那个 MinerU 任务无关**——远端还在跑、还在出结果。

修法（`MinerUTasksDocumentParser`）：中断后**记一笔、继续轮询**，
只有**连续两次中断（间隔 < 10 秒）**才认定「线程真被取消了」⇒ 放弃。
⇒ 单次偶发中断不再让文档失败，也不再多一次重投。

---

## 二、性能：并发、轮询间隔、档位、GPU 的实测数字

### 2.1 服务端吞吐（一次性测量脚本，量完随并发改造一起删除；数字留档）

方法：绕开应用层，直接打 MinerU 的 `/v1/tasks`（一次提交 8 份、轮询到全完成、看各份完成时刻），
**同一容器跑两遍取第二遍**（第一遍含 ~25~30s 的模型冷启动，不算数）。

| `--concurrency` | 8 份总耗时（热态） | 单份 | 各份完成时刻 | 并行是真的吗 |
|---|---|---|---|---|
| 1 | **59.3s** | 7.4s | 24.0 → 58.8s（每 5s 一档） | —（串行） |
| 4 | **37.7s** | 4.7s | 7.2 / 19.5 / 21.1 / 29.2 / 32.8 / 37.2 | ✅ **1.57×** |
| 8 | **36.9s** | 4.6s | 25.7 → 36.4s | ✅ 几乎不再涨（CPU 已经打满） |

★ **并发 4 ⇒ 服务端 1.57×**；**并发 8 基本没有额外收益**（37.7 → 36.9）⇒
**这台机器的甜点是 4**（每份解析本身是多线程 ONNX 推理，再往上只会互相抢核：
本机 32 vCPU，但 Docker Desktop 内存上限只有 15.27 GiB）。

★ **决定：保持 MinerU 默认并发 1。**
理由：端到端 20 份批量只快 1.22×（138.2s → 113.3s，约省 25 秒），
而单份上传**完全没有差别**（demo 的常态是零散传几份）；
代价是并发 4 时 MinerU 常驻内存与 CPU 占用翻几倍。
⇒ **不值得** ⇒ compose 里已去掉 `--concurrency`，回到 MinerU 默认 1。
（真要大批量提速时，把 `--concurrency 4` 加回去即可，上面这行数字就是依据。）

### 2.2 端到端（应用侧，20 份 PDF，新代码、消费组隔离、只有这一个变量变化）

| MinerU `--concurrency` | 20 份总耗时 | 单份 | SSE 事件 |
|---|---|---|---|
| 1 | **138.2s** | 6.8s | 40 条（PENDING 20 + READY 20）✅ |
| 4 | **113.3s** | 5.6s | 40 条（PENDING 20 + READY 20）✅ |

⇒ **端到端 1.22×**（服务端 1.48×，差值被应用侧开销吃掉：MQ 往返 + 切块 + 嵌入 + 入库）。

### 2.3 ★ 时间线拆解：端到端 113s 花在哪了

按日志逐份算「收到任务 → 变 READY」的时刻（并发 4 那轮）：

```
20 份同时开始（MQ 消费线程 20 个，一次全拉走）
完成时刻（秒，相对开始）：208.3×3 → 223.4×4 → 243.7×4 → 253.8×2 → 269.1×4 → 279.2×2 → 284.2×1
```

⇒ **3~4 份一组同时完成** ⇒ 与服务端 `--concurrency 4` 完全吻合 ⇒ 端到端**已经贴着服务端吞吐跑**。
⇒ 结论：**应用侧不是瓶颈，瓶颈在 MinerU 的解析吞吐**。

★ 顺带看出**轮询间隔的量化效应**：并发 1 时每份**恰好隔 5s** 完成一次
（`MVP_MINERU_POLL_INTERVAL_SECONDS` 默认 5s）⇒ 单份延迟被 5 秒量化。
⇒ 想让界面「状态更新更跟手」，**调小轮询间隔**比换档位更有效。

### 2.4 ★★ GPU：本机**跑不起来**（三条硬约束，全部实测）⇒ **整条线已撤回**

用户诉求是「standard 档 + GPU ⇒ 更快更优」。逐条查证后，**主链路在 GPU 上跑不起来**：

**约束 ①：VLM（standard 档的核心）没有 CUDA 构建。**
MinerU 用的是 `mineru-llama-cpp` 包**自带的 `llama-server` 二进制**，包内只有
`libggml-vulkan.so`（40MB）与 `libggml-cpu.so`（1.3MB），**没有 CUDA 版**：

```
mineru_llama_cpp/bin/  →  libggml-vulkan.so  libggml-cpu.so  llama-server  libllama-server-impl.so
```

`MINERU_LLAMA_CPP_BACKEND` 的枚举也只有 `auto / cpu / vulkan / metal`——**没有 cuda**。
PyPI 上 `mineru-llama-cpp` 只有 0.2.3 一个版本，无 CUDA 变体。
⇒ **standard 档在本机只能 CPU 跑**（VLM 在 CPU 上逐页推理，比 basic 档慢一个量级）。

**约束 ②：通用 ONNX 小模型（layout / ocr_det / ocr_rec）在 Linux 固定 CPU。**
`mineru/model/runtime/onnx.py` 的 `ort_providers()` 注释原文：
「通用 ONNX 模型固定使用 CPU；表格工厂独立选择 CUDA provider」。
Linux 的 GPU 通道只有 WebGPU（需 Vulkan 设备）。

**约束 ③：连【表格模型】也上不去（4.4.0 与 4.4.6 都一样）。**
`table_ort_session()` 里有一句 `if onnx_backend: device = "cpu"` ——
小模型后端是 ONNX 时，`MINERU_TABLE_DEVICE=cuda` 会被这句改回 `cpu`。
⇒ 实测日志（GPU 镜像，4.4.0）：

```
Table ONNX ready: model=PP-LCNet_x1_0_table_cls.onnx, requested=cpu, providers=['CPUExecutionProvider']
Table ONNX ready: model=slanet-plus.onnx,                 requested=cpu, providers=['CPUExecutionProvider']
```

（这一条是**我自己判断错了一次**的：先读的是 4.4.6 的代码，以为 4.4.0 没有这句；
后来在 4.4.0 的容器里逐行看，才看到同一句在 248 行之前。⇒ 两个版本都不行。）

**约束 ④：Vulkan 设备在容器里不可达。**
`docker run --gpus all` 只挂 compute/utility 库：

```
/usr/share/vulkan/icd.d/  → 不存在
/dev/dri                  → 不存在
WSL 侧（docker-desktop / Ubuntu-22.04）→ 也没有 Vulkan loader 与 NVIDIA ICD
```

⇒ MinerU 自己的日志也是这么说的（GPU 镜像实测）：

```
ONNX device selection failed; using CPU: libvulkan.so.1: cannot open shared object file
ONNX device selected: OnnxSelection(device='cpu', adapter=None, reason='selection_failed', backend=None)
ONNX session ready: kind=ocr_det, providers=['CPUExecutionProvider']
ONNX session ready: kind=ocr_rec, providers=['CPUExecutionProvider']
ONNX session ready: kind=layout,  providers=['CPUExecutionProvider']
llama.cpp device policy: cpu (explicit_cpu)
```

★ **结论：MinerU 4.x 在 Linux 上【一件都上不了 GPU】**，
装 CUDA 运行时与 onnxruntime-gpu 也不会改变选型结果。

★ **决定：GPU 这条线整条撤回**（已执行）：
- 删 `deploy/mineru/Dockerfile.gpu`（GPU 镜像构建文件）；
- 删 `docker-compose.yml` 里的 `mineru-gpu` 服务（profile `gpu`，端口 8001）；
- 删镜像 `mvp-mineru:4-gpu`（**9.67GB**）与 `nvidia/cuda:12.4.0-base-ubuntu22.04`（348MB）；
- 删模型卷里的 standard 档 VLM（`MinerU2.5-Pro-2605-1.2B-GGUF`，**1.2GB**），
  只留 basic 档的 ONNX 模型（838MB）；
⇒ **合计腾出约 11.2GB**，仓库与部署面都回到「一个 CPU MinerU 服务」的干净状态。

★ 这次「试过再撤回」本身就是结论的一部分：
**GPU 不是配好 CUDA 就能用的**——选型在 MinerU 内部（VLM 的后端枚举 + ONNX 的 Linux 通道），
不在镜像层；不做这轮实测就会一直以为「差一个镜像」。

### 2.5 ★ GPU 镜像的构建坑（文件已删，坑留档 —— 万一将来要重做，别再踩一遍）

站 38 备了 `deploy/mineru/Dockerfile.gpu`，站 39 修好并**构建成功**过，随后按决定删掉。
过程中踩到的坑（**都跟 MinerU 能不能用上 GPU 无关**，纯粹是镜像层的事）：

1. **基础镜像必须是 bookworm**：`python:3.12-slim` 现在是 Debian **trixie(13)**，
   而 NVIDIA 官方 apt 源是 `repos/debian12` ⇒ keyring 装得上、源对不上 ⇒
   `The repository ... is not signed`（apt exit 100）。
   ⇒ 改成 `python:3.12-slim-bookworm`。
2. **`ENV LD_LIBRARY_PATH=/usr/local/cuda/lib64:${LD_LIBRARY_PATH}`** 报
   `UndefinedVar` 告警（变量此刻未定义）⇒ 改成不带变量展开的写法。
3. ★ **删掉 `pip install llama-cpp-python`**：mineru 根本不 import 它
   （VLM 走自带二进制），而 cu128 索引**没有 cp312 预编译轮子** ⇒ 会退化成源码编译 ⇒ 必挂。
4. `onnxruntime-gpu` 要 `--force-reinstall --no-deps`：它和 CPU 版装到**同一个** `onnxruntime/` 目录。

构建产物实测（说明**镜像层确实是通的**）：

```
providers: ['TensorrtExecutionProvider', 'CUDAExecutionProvider', 'CPUExecutionProvider']
```

⇒ CUDA EP 在镜像里是有的（RTX 5070 = Blackwell sm_120 ⇒ CUDA 12.8 运行时 + cuDNN 9），
**但选型层用不上**（约束 ①②③④）⇒ 这正是「镜像做对了也没用」的那一课。

### 2.6 ★ 档位取舍：本机默认 basic（已改默认值）

| | basic（ONNX 小模型） | standard（+VLM） |
|---|---|---|
| 公式识别（矢量素材） | LaTeX ✔ | LaTeX ✔（更规整，站 38 的 2×2 对照） |
| 设备 | CPU | **本机也只能 CPU**（约束 ①②③④） |
| **单份耗时（热态，并发 4）** | **4.7s**（8 份 / 37.7s） | **13.1s**（4 份 / 52.4s） |

⇒ **standard 在本机慢 2.8 倍，换来的只是「公式更规整」**（少 `\begin{array}` 包裹、多余逗号）。

★ 站 38 定的「质量优先降级」（basic → flash）继续有效：
自建服务的 `/v1/tiers` 只给 flash/basic 时，配置成 standard 会**自动降级**并继续工作；
启动成 `--tier standard` 后 `/v1/tiers` 才会出现 standard（实测：flash / basic / standard 三档都在）。

★ **决定：`application.yml` 的默认档位从 standard 改成 basic**
（`mvp.mineru.tier: ${MVP_MINERU_TIER:basic}`），compose 的 MinerU 服务也固定 `--tier basic`。
需要 standard 时仍可临时起（`mineru-kit models download --tier standard` + 启动参数改 `--tier standard`），
只是要接受 2.8 倍的耗时。

---

## 三、★ 这轮踩到的坑（都是「检查手段骗人」的老毛病）

| 坑 | 现象 | 真因 | 教训 |
|---|---|---|---|
| 健康检查路径不对 | `curl /actuator/health` 返回 404 ⇒ 我判「8088 没跑」 | actuator 没暴露；**404 也说明进程活着** | 判「进程在不在」要看**端口监听 + 进程列表**，不要看某个业务路径的 HTTP 码 |
| 脚本静默吞帧 | 事件解析失败时 `except: pass` ⇒ 自己把帧丢了还怪后端 | 同上（老坑复发） | 解析失败要**计数 + 打样本**，不能静默丢 |
| compose 与 `docker run` 混用 | `docker compose up -d mineru` 报「容器名已被占用」 | 线上容器是 `docker run` 起的（无 compose 标签），卷名也不同（`mvp-mineru-home` vs `agent-mvp_mineru-home`） | 动线上容器前先 `docker inspect` 看它的**真实启动方式与卷名** |
| 应用实例抢同一个消费组 | 事件随机丢失 | 同消费组 + 多实例 ⇒ 消息分摊 | **测多实例行为必须先隔离消费组**；状态事件是进程内的 ⇒ 跨实例必须以 DB 为准 |
| 两个构造器 | Spring 启动报 `No default constructor found` | 新增了测试用构造器 | 多构造器时**必须显式 `@Autowired`** 标注生产用的那个 |
| `--preload-models true` | 4.4.6 直接起不来：`Got unexpected extra argument(s) (true)` | 它是**布尔开关**，不是取值参数 | Typer 的 bool 选项要么裸写、要么 `--flag=true` |

---

## 四、这轮的产出清单

**保留（bug 修复 + 有用的配置）**

- `KnowledgeStreamController`：连接级锁 + 连接即推快照 + **每 5 秒周期性快照（状态指纹比对）**；
- `MinerUTasksDocumentParser`：轮询被中断不再判死（连续两次才放弃）；
- `docker-compose.yml`：MinerU 服务固定 `--tier basic`，**并发回到默认 1**（去掉 `--concurrency`）；
- `application.yml`：`mvp.mineru.tier` 默认值 `standard` → **`basic`**；
- `mvp-admin`：`snapshot` 事件类型 + 解析 + 整表替换 + 连上后静默对账。

**删除（GPU / 并发这条无用线）**

- `deploy/mineru/Dockerfile.gpu`（GPU 镜像构建文件）；
- `docker-compose.yml` 里的 `mineru-gpu` 服务（profile `gpu`，端口 8001）；
- `scripts/probe_mineru_throughput.py`（一次性并发测量脚本；方法与数字留档在本文 2.1）；
- 本机资源：镜像 `mvp-mineru:4-gpu`（9.67GB）、`nvidia/cuda:12.4.0-base-ubuntu22.04`（348MB）、
  模型卷里的 standard 档 VLM（`MinerU2.5-Pro-2605-1.2B-GGUF`，1.2GB）⇒ **合计约 11.2GB**。

**脚本**

- `scripts/verify_batch_upload_stream.py`：批量上传的端到端验证（SSE 不丢帧 + 吞吐 + 状态分布）
  —— **保留**，它是这次 bug 的回归门禁。

**用例**（后端，+6；全量 **503 条 0 失败 0 错误**）

- `KnowledgeStreamControllerTest`：连上即有快照 / 并发发布不崩 / 一个订阅者坏不影响别人 /
  **状态变了补推一帧** / 没连接不查库 / 指纹只认影响界面的字段；
- `MinerUTasksDocumentParserTest`：**中断一次照样解析成功** / **连续两次中断才放弃**。

（前端：管理台 **32 条全绿**，`vue-tsc --noEmit` 通过。）

---

## 五、给用户的落地说明（IDEA 那份实例要做什么）

1. **Rebuild + 重启 8088**（新代码在 `main` 上）—— 旧代码没有锁、没有快照兜底。
2. **别同时跑两个实例连同一个库**（IDEA 的 8088 + 临时 8096 就会互相偷消息，
   这正是「库里 READY、界面待处理」的主因）。
   要并行测就给第二个实例换 `ROCKETMQ_TOPIC_KNOWLEDGE_CHUNK` / `ROCKETMQ_CONSUMER_GROUP_KNOWLEDGE`。
3. **环境已经是干净状态**：一个 CPU MinerU 服务（8000，basic 档，并发默认 1），
   GPU 镜像与 standard 模型都已删除（腾出约 11.2GB）。
4. 唯一还在的建议（不动也能用）：`MVP_MINERU_POLL_INTERVAL_SECONDS` 从 5 调到 1~2
   —— 现在每份的完成时刻被 5 秒量化，界面最多晚 5 秒才变。
5. 真要大批量提速时，把 compose 里 MinerU 的 `--concurrency` 加成 4
   （服务端 1.57×、端到端 1.22×，依据见本文 2.1/2.2）。
