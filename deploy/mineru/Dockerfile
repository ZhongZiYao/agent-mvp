# ★ 站 30：自建 MinerU（API Server / Tasks API）的省资源镜像。
#
# 【为什么不直接用官方 compose】
# 官方 docker/compose.yaml 的 api 服务基于 vllm 镜像（8~15 GB，且要 NVIDIA GPU），
# 官方文档也明说「非 NVIDIA 设备的 Docker 部署待更新」。
# 而 4.x 的**基础包自带 ONNX 小模型运行时 + llama.cpp，CPU 就能跑**，
# 只有 NVIDIA 高吞吐服务才需要 mineru[full] / mineru[torch] 扩展
# ⇒ basic 档用不上 vllm ⇒ 这个 slim 镜像只要 1~2 GB。
#
# 【为什么 basic 档】
# 本机内存只有 15 GB（还要跑 app + PG + Redis + MinIO + RocketMQ + Ollama）、
# 显存 8 GB 已用 1.6 GB ⇒ standard/advanced（vlm）大概率 OOM。
# basic = ONNX 小模型（布局/OCR），纯 CPU 可跑，够验证「版面还原 → 结构化块」这条链路。
#
# 【构建与运行】（在仓库根执行）
#   docker build -t mvp-mineru:4 -f deploy/mineru/Dockerfile deploy/mineru
#   docker volume create mvp-mineru-home
#   # ① 先把 basic 档模型下好（ModelScope 走国内源更快；容器内默认目录 ~/.mineru）
#   docker run --rm -e MINERU_MODEL_SOURCE=modelscope \
#     -v mvp-mineru-home:/root/.mineru mvp-mineru:4 \
#     mineru-kit models download --tier basic
#   # ② 起 API Server（Tasks API：/v1/tasks、/v1/health、/v1/tiers、/docs）
#   docker run -d --name mvp-mineru -p 8000:8000 \
#     -e MINERU_MODEL_SOURCE=modelscope -e MINERU_TELEMETRY_DISABLED=1 \
#     -v mvp-mineru-home:/root/.mineru mvp-mineru:4 \
#     mineru-kit api-server --host 0.0.0.0 --port 8000 --tier basic
#   # ③ 应用侧切换（两条 MinerU 实现认领同一批 MIME ⇒ 只能启用一套）
#   MVP_MINERU_SELF_HOSTED=true MVP_MINERU_SELF_HOSTED_API_URL=http://127.0.0.1:8000 \
#   MVP_MINERU_TIER=basic java @target/java-args.txt com.example.mvp.MvpApplication
#
# 【内存】解析期间可以停掉 Ollama（本机 31 GB、WSL2 分了 15 GB 给 Docker）
# 【许可】MinerU 4.x 是 Apache-2.0 + 附加条款：对外提供在线服务须标明「使用了 MinerU」

FROM python:3.12-slim

# 中文字体（中文文档解析必需）+ libGL / glib（OpenCV 依赖）
RUN apt-get update && apt-get install -y --no-install-recommends \
      libgl1 libglib2.0-0 fonts-noto-cjk \
    && rm -rf /var/lib/apt/lists/*

# MinerU 4.x 基础包
# ★ 源选清华：实测（同一台机、同一份 wheel）清华 ~838 kB/s、阿里云 ~184 kB/s，快 4.5 倍。
# ★ 不用 --no-cache-dir，改挂 BuildKit 缓存卷：万一某层失败重跑，不必把 1~2 GB 依赖全量重下一遍
#   （第一次用阿里云源时踩过：它返回的 hf-xet 包哈希与索引不符 ⇒ 整层失败 ⇒ 全量重来）。
RUN --mount=type=cache,target=/root/.cache/pip \
    pip install -U "mineru>=4.0,<5" \
      -i https://pypi.tuna.tsinghua.edu.cn/simple \
      --retries 5 --timeout 60

# ★ 关掉 Doclib 的遥测（默认开启）—— 文档内容/文件名/路径不在采集范围，但我们不想有任何外发
ENV MINERU_TELEMETRY_DISABLED=1

EXPOSE 8000

# ★ Tasks API（/v1/tasks、/v1/health、/v1/tiers、/docs）
CMD ["mineru-kit", "api-server", "--host", "0.0.0.0", "--port", "8000", "--tier", "basic"]
