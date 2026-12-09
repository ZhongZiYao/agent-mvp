# 站 10：MySQL → PostgreSQL（含 pgvector 地基）

> **本文档的每条结论都是实测**（真机 SQL / EXPLAIN / hex 字节比对 / 真机 API 调用），
> 读码得出的地方标【读码】。复核方式写在每条结论后面。

## 一、命题

站 9 收尾时用户提了三件事，本文档回答其中两件：

1. **「发现有些乱码」** —— `cs_knowledge` / `cs_order` / `cs_refund` 里的中文全是乱码。
2. **「PG 和 MySQL 的区别，用哪个好」** —— 后续要做 RAG 与向量存储召回。

站 10 的结论：**只用一个数据库，换成 PostgreSQL 17 + pgvector**，做法照搬 ragent。

---

## 二、乱码：不是客户端的问题，是库里的字节真的坏了

### 2.1 现象【实测】

```
cs_knowledge.title = '退款到账时间'   （应为 6 个字）
实际 HEX = C3A9E282ACE282AC...        CHAR_LENGTH = 18   LENGTH = 40 字节
```

「退款」的 UTF-8 是 `E9 80 80`，库里的却是 `C3A9 E282AC E282AC` ——
**UTF-8 被当成 latin1 又编码了一次**，典型的双重编码。

### 2.2 根因复现【实测】

同一句 `INSERT`，只改客户端字符集：

| 客户端字符集 | 存出的字节 | 字数 |
|---|---|---|
| latin1（容器默认） | `C3A9E282AC...` 40 字节 | 18 字 |
| utf8mb4 | `E98080E6ACBE...` 18 字节 | 6 字 |

**第一行与库里 `cs_knowledge.title` 的字节逐字节相同** ⇒ 根因确定。

再往上游看：MySQL 8.0 官方镜像加载 `/docker-entrypoint-initdb.d` 时执行的是

```bash
mysql --defaults-extra-file=<(...) --protocol=socket -uroot -hlocalhost --socket=... --comments "$@"
```

**没有 `--default-character-set`**；而容器里 `LANG` 为空、`LC_CTYPE=POSIX`
⇒ 客户端按 **latin1** 声明自己的字节。脚本里本来就是 UTF-8 的中文，
于是被「当成 latin1」再转成 utf8mb4 存进去。

### 2.3 影响边界【实测】

| 写入路径 | 结果 |
|---|---|
| 容器 init 脚本（`mysql/init/01-schema.sql`） | ❌ `cs_knowledge` / `cs_order` / `cs_refund` 的中文全部双重编码 |
| 应用 JDBC（`characterEncoding=utf8`） | ✅ 正常 —— `cs_user.nickname`=爱丽丝、32 条聊天记录字节都是正确 UTF-8 |

⇒ **被污染的只有「脚本灌数据」这条旁路**，应用自己写的路径一直是好的。
这也解释了为什么站 9 的真机验证（走应用写库）没发现这个问题。

### 2.4 修复【实测】

1. **修数据**（修复公式 `CONVERT(BINARY(CONVERT(col USING latin1)) USING utf8mb4)`）：

   ```sql
   UPDATE cs_order     SET item_name     = CONVERT(BINARY(CONVERT(item_name     USING latin1)) USING utf8mb4),
                            receiver_name = CONVERT(BINARY(CONVERT(receiver_name USING latin1)) USING utf8mb4);
   UPDATE cs_refund    SET reason        = CONVERT(BINARY(CONVERT(reason        USING latin1)) USING utf8mb4);
   UPDATE cs_knowledge SET title = ..., content = ..., category = ...;
   ```

   修后 `HEX` = `E98080E6ACBE...`、`CHAR_LENGTH` 从 18 回到 6，与源文件逐字一致。

2. **修脚本**：给种子脚本首行加 `SET NAMES utf8mb4;`，并把上面这段证据写进注释。
   验证方式：把打补丁后的脚本改名库后，用**容器默认（latin1）客户端**加载
   （`docker exec -i` 必须带 `-i`，否则 stdin 传不进去）→ 存出的仍是正确字节。

3. **根治**：换到 PostgreSQL —— 数据库编码固定 UTF-8，没有这层协商，这类 bug 从根上消失。

> ⚠️ 备份：修复前的三张表 dump 在 `E:/tmp/seed_before_charsetfix.sql`（容器里的副本随容器删除已拷出）。

---

## 三、PG vs MySQL：这个场景怎么选【读码 + 实测】

| 维度 | MySQL 8.0 | PostgreSQL 17 | 对本项目的影响 |
|---|---|---|---|
| 字符集 | 四层协商（server/database/table/connection），客户端声明啥按啥转 | **数据库级固定 UTF-8** | 上面那个乱码在 PG 上结构性地不可能发生 |
| 向量检索 | **无原生向量类型** | pgvector（`vector` + HNSW + IVFFlat） | RAG 的决定性差异 |
| 全文检索 | 只有 ngram 全文索引，中文切分质量一般 | `tsvector`/`tsquery` + GIN，可加权可排序 | 知识库关键词检索 PG 更强 |
| JSON | JSON（可索引） | JSONB（操作符更丰富） | `answer_evidence` / 向量表 metadata |
| DDL | 非事务化 | **DDL 事务化** | 迁移可回滚 |
| 运维 | 工具链最普及 | 扩展多；Windows 本机装更麻烦（都走 Docker 时差别不大） | — |

**结论（分场景，不是「换个更好的」）**：

- **业务数据（用户/会话/消息/订单/退款）**：本项目的 MySQL 已经完全够用
  （结构化查询 + 强事务 + 游标分页），换库的迁移成本远大于收益。
  真正让这次换库成立的是 **RAG 方向**，不是「PG 更时髦」。
- **知识库 + 向量**：pgvector 是决定性优势 —— 所以这次连库带向量地基一起换。
- **口径**：对外说「为了做 RAG 把存储换成 PG + pgvector」，
  而不是「PG 比 MySQL 好所以换了」—— 面试官追问时前者站得住。

---

## 四、改了什么

| 层 | 改动 |
|---|---|
| compose | `mysql:8.0` → `pgvector/pgvector:pg17`（容器名 `mvp-postgres`，端口 5432，独立卷 `postgres-data`，`pg_isready` 健康检查） |
| schema | `mysql/init/01-schema.sql` → `postgres/init/01-schema.sql`（7 张表全部移植 + 新增 `cs_knowledge_vector`） |
| 扩展 | `vector`（pgvector 0.8.7）+ `citext`（用户名大小写不敏感） |
| 向量表 | `cs_knowledge_vector`：`vector(1536)` + `GIN(metadata)` + `HNSW(embedding vector_cosine_ops)` —— 结构照搬 ragent 的 `t_knowledge_vector` |
| 驱动 | `com.mysql:mysql-connector-j` → `org.postgresql:postgresql`（版本由 Boot 4.1.3 的 BOM 管理 → 42.7.14） |
| 配置 | `jdbc:mysql://…:3306/…` → `jdbc:postgresql://…:5432/customer_service`；`root` → `postgres` |
| DDL 等价物 | MySQL 的 `ON UPDATE CURRENT_TIMESTAMP` 在 PG 没有 ⇒ 建 `cs_touch_update_time()` 触发器补上 |
| 大小写语义 | MySQL 的 `utf8mb4_unicode_ci` 是大小写不敏感的 ⇒ PG 侧用 `CITEXT` 列保住同样语义（否则 'Alice' 与 'alice' 会变成两个账号） |
| json 列 | `cs_message.answer_evidence` 在 MySQL 是 `json`，MyBatis 传的是 VARCHAR，PG 对 `jsonb` 只收 jsonb 参数（会报 42804）⇒ 先用 `TEXT`，并把两条可选解法写在 schema 注释里 |

---

## 五、实测证据

### 5.1 初始化【实测】

```
CREATE EXTENSION vector  → pgvector 0.8.7
CREATE EXTENSION citext → citext 1.6
表：8 张（7 张移植 + cs_knowledge_vector）
索引：idx_kv_embedding USING hnsw (embedding vector_cosine_ops)
      idx_kv_metadata  USING gin (metadata)
中文：退款到账时间 → octet_length = 18 字节（6 字）✅ 无双重编码
```

官方镜像用 `psql -v ON_ERROR_STOP=1` 跑 init 脚本 ⇒ 有一条 SQL 失败就整体失败，
不会留下「建了一半的库」。

### 5.2 存量数据迁移【实测】

MySQL → PG，保留 `cs_message.id`（**它就是历史翻页的游标**，断了会串页）：

```
users = 3    messages = 32    消息 id 1..32 原样搬过去
SELECT setval(pg_get_serial_sequence('cs_message','id'), 32)   → 下一条 id = 33
中文：爱丽丝 / 我的订单 SO202611250001 到哪了？ ✅
```

### 5.3 应用侧【实测】

| 断言 | 结果 |
|---|---|
| alice 登录 | 200，`u-aa6c69f7cb3a4c0b` |
| 读自己的会话 `real-1` | 200，2 条，中文正常 |
| bob 读 alice 的会话 | `code=10002 无权访问该会话` |
| SSE 聊天 | 200，消息落库（id 33/34），中文正常 |
| **`IdType.AUTO` 主键回填** | ✅ id 由 PG identity 生成并回填到 PO（33→44 连续），翻页游标成立 |
| **并发门（7 个不同会话）** | 5 个成功 + **2 个被拒**（日志 `code=11003 同时进行的会话已达上限（5 个）`），且被拒的两个**一条消息都没写库** —— 门在 `open()` 就挡住了 |
| 序列推进 | `cs_message_id_seq.last_value = 44` |

### 5.4 向量链路【实测】

```
INSERT ... embedding = (SELECT array_agg(...) FROM generate_series(1,1536))::vector
→ vector_dims = 1536 ✅
→ metadata->>'category' = 退款 ✅（JSONB）
→ ORDER BY embedding <=> (查询向量)  ✅（余弦距离算子）
→ EXPLAIN: Index Scan using idx_kv_embedding ... Order By: (embedding <=> ...)  ✅（HNSW 真被用上）
```

> ⚠️ 踩坑记录：**PG 会缓存「不相关子查询」的结果** ——
> 同一个 INSERT 里写 `SELECT array_agg(...)` 两次，两行拿到的是**同一个向量**。
> 要生成不同向量得让子查询引用外层行（`LATERAL`）或分成多条 INSERT 执行。

---

### 5.5 附：配置命名空间错位 —— 一个被「启动方式」掩盖的真 bug【实测】

**现象**：用户从 IDEA 点「运行」起后端，登录直接返回

```
[business] code=10004 message=账户服务不可用（数据库未配置：设置 MVP_DATASOURCE_ENABLED=true）
```

**根因**：`application.yml` 里三块**本项目自己的开关**被写在了 `spring:` 命名空间下，
而代码读的是 `mvp.*`：

| 代码读取的键 | 改之前的 yml 位置 | 后果 |
|---|---|---|
| `mvp.datasource.enabled`（`@ConditionalOnProperty`） | `spring.datasource.enabled` | 开关永不生效 → 账户服务不注册 → 10004 |
| `mvp.chat-log.store`（`@ConfigurationProperties`） | `spring.chat-log.store` | 落库开关永不生效（一直 memory） |
| `mvp.auth.jwt-secret`（`@Value`） | `spring.auth.jwt-secret` | ⚠️ **JWT 一直用硬编码的开发默认密钥**，`.env` 里的 `MVP_JWT_SECRET` 从未生效 |

**为什么之前几站没暴露**：每次验证都是用 **OS 环境变量**启动的
（`MVP_DATASOURCE_ENABLED=true ... java -cp ...`）。
Spring 的 `systemEnvironment` 属性源有「下划线 → 点」的映射，
`MVP_DATASOURCE_ENABLED` 恰好能映射成 `mvp.datasource.enabled` ⇒ 歪打正着；
而 `.env` 是 **properties 文件**，没有这套映射 ⇒ 换成 `.env` 启动就全崩。

**探针证据**（临时测试打印 Environment，跑完即删）：

```
PROBE|MVP_DATASOURCE_ENABLED|true        ← .env 读到了
PROBE|mvp.datasource.enabled|<null>      ← 代码查的那个键是 null
PROBE|mvp.model.api-key|<len=125>        ← 不冲突的键就正常
PROBE|SRC|Config resource 'file [.env]' via location 'optional:file:.env[.properties]'
```

**修法**：把 `auth` / `chat-log` / `datasource.enabled` 三块挪到 `mvp:` 命名空间下
（`spring.datasource` 只保留 Spring Boot 自己的 JDBC 连接配置：url/账号/驱动/hikari）。

**修后实测**（**不带任何环境变量**，只靠 `.env`）：

```
[chat-log] store=jdbc（MyBatis-Plus，表 cs_message）   ← 之前是 memory
（无「开发默认密钥」WARN）                                ← 密钥真的从 .env 解析到了
POST /api/auth/login → code=0，拿到 token
```

> ⚠️ 修好之后，之前签发的 JWT 全部失效（密钥从开发默认值变成了 `.env` 里的真值）——
> 这是**预期**的：那个默认值本来就是不该在生产用的。

## 六、三条经验

1. **「初始化脚本灌的数据」与「应用写的数据」是两条路，只有前者会踩字符集的坑。**
   应用走 JDBC（`characterEncoding=utf8`）永远是对的；
   脚本灌数据走的是另一个客户端，字符集声明错了就双重编码。
   ⇒ 任何 SQL 脚本第一行都该写 `SET NAMES utf8mb4;`（MySQL）/ 用 PG（UTF-8 固定）。
2. **换库不是「改个连接串」**：DDL 方言（`AUTO_INCREMENT`→identity、`ON UPDATE`→触发器）、
   排序规则语义（`utf8mb4_unicode_ci`→`CITEXT`）、类型映射（`json`→`TEXT`/`jsonb`）、
   驱动版本（Boot BOM 管理 → 本地仓库没这个版本要先联网拉一次）都得跟着走。
3. **「兼容」要落到「行为等价」，不只是语法能跑。**
   本次最容易被漏掉的就是大小写：MySQL 的 `utf8mb4_unicode_ci` 让 'Alice' 与 'alice' 是同一个账号，
   PG 默认大小写敏感 —— 不加 `CITEXT` 就是**行为漂移**（注册校验用的等值查询会漏判）。

---

## 七、还没做的（下一站）

- `cs_knowledge_vector` 只有表和索引，**还没有切块 + embedding + 召回的代码**。
  召回接口的形状参考 ragent：`PgVectorRetrieverService` + HNSW `iterative_scan=relaxed_order`
  （消除「带元数据过滤的召回悬崖」）。
- `cs_session` 与 `cs_audit_log` 仍是**空表**（代码不写它们）—— 站 9 就发现了，一直没接。
- `cs_message.answer_evidence` 还是 `TEXT`，RAG 落地时按需换 `jsonb`（换 TypeHandler 或 JDBC 加 `stringtype=unspecified`）。
