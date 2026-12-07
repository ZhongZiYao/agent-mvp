# ── 构建阶段：编译 + 打包 ─────────────────────────────────────────
# 用 Maven 官方镜像跑完整构建。测试也在这一层跑 ——
# 因为本工程的测试【不联网、不烧 token】，放进镜像里跑最干净：
# 镜像构建成功 = 门禁通过，不需要 CI 再单独跑一遍。
FROM maven:3.9-eclipse-temurin-21 AS build

WORKDIR /build

# ⚠️ 先只拷 pom.xml，让依赖层能被 Docker 缓存 ——
#    改代码不会触发重新下载依赖。
COPY pom.xml .
RUN mvn -B dependency:go-offline

# 再拷源码与前端。
# ⚠️ mvp-web 的 node_modules 由 .dockerignore 挡掉（见下），
#    前端产物不进后端镜像 —— 后端只提供 API。
COPY src ./src
COPY scripts ./scripts

RUN mvn -B clean package -DskipTests=false -Djacoco.skip=true

# ── 运行阶段：只带 jar ───────────────────────────────────────────
FROM eclipse-temurin:21-jre-jammy AS runtime

# ⚠️ 用非 root 用户跑 —— 这是容器化的一条基本纪律，
#    也正好是 JD 里「安全」那一条能拿来讲的细节。
RUN groupadd --system mvp && useradd --system --gid mvp --home /app mvp

WORKDIR /app

# 只拷构建产物，不拷源码。
COPY --from=build /build/target/agent-mvp-*.jar app.jar

# ⚠️ 密钥【不】进镜像：只在这里声明环境变量名，
#    运行时由 compose / k8s 注入。镜像里没有 .env。
ENV JAVA_OPTS="-XX:MaxRAMPercentage=75"

USER mvp
EXPOSE 8088

# 用 actuator 风格的自检端点做健康检查。
# ⚠️ 本工程没有 actuator，所以退化成「TCP 端口可达」——
#    这比没有 healthcheck 好，因为 compose 依赖它决定何时启动依赖。
HEALTHCHECK --interval=15s --timeout=3s --start-period=40s --retries=3 \
    CMD bash -c 'exec 3<>/dev/tcp/127.0.0.1/8088 && echo ok' || exit 1

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
