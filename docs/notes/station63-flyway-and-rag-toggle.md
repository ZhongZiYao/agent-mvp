# 站 63：上 Flyway（schema 只留一份真相）＋ 修 `mvp.rag.enabled=false` 起不来的 bug

> 日期：2026-12-16 ｜ 性质：工程基建归一（用户指令：「上 Flyway 吧」＋「`mvp.rag.enabled=false` 起不来是 bug 吗，是的话修复」）

## 〇、先回答两个问题

### Q1：Flyway 是什么

**一句话**：Flyway 是「数据库迁移工具」——把「改表结构」写成**有版本号、有顺序、可重复执行**的脚本文件，
由它在应用启动时**自动执行**，并在库里留一张 `flyway_schema_history` 表记录「这个库现在到第几版了」。

为什么需要它（本项目此前就是缺它才出问题）：

| 没有 Flyway 时（本项目站 63 之前） | 后果（实测） |
|---|---|
| 新环境：容器首启跑 `postgres/init/01-schema.sql` 建表 | 那份脚本只覆盖到 **V12 时代** ⇒ **新环境起容器会缺 V13~V20 的表**（站 62 记下的 C8 缺口）⇒ 而且我加的两条 `CREATE INDEX` 指向 V13+ 的表 ⇒ 官方镜像 `ON_ERROR_STOP=1` ⇒ **初始化直接失败** |
| 老环境：手工 `psql -f postgres/migrations/V*.sql` | 忘了跑就漂移；跑重了就报错；**没有记录** ⇒ 谁也不知道这个库到底是哪一版 |
| 两份 schema 真相（init 脚本 + 迁移文件） | 必然漂移 ⇒ 上面的两个坑都是它长出来的 |

有了它之后：**改表 = 加一个迁移文件**，其余交给 Flyway。

⚠️ 三个必须知道的点（本项目全踩过）：

1. **`spring-boot-starter-flyway` 只带 `flyway-core`**；PostgreSQL 支持从 Flyway 10 起拆成独立模块
   ⇒ 必须同时引 `flyway-database-postgresql`（否则运行期报 `Unsupported Database`）。
2. **Flyway 默认会连库** ⇒ 本项目 `spring.datasource.url` 一直配着 ⇒
   必须把 `spring.flyway.enabled` 跟 `mvp.datasource.enabled` 同源，
   否则「不装数据库也能跑」这条便利没了。
3. **`mvn compile` 不删旧资源** ⇒ 归档过的迁移文件会**残留在 `target/classes`** 里继续被执行
   ⇒ 归档迁移后必须清一次 `target/classes/db/migration`（实测踩到：V3 的 RENAME 仍然在跑）。

### Q2：`mvp.rag.enabled=false` 起不来是 bug 吗？

**是 bug**，而且是**违反项目自己写下的约定**的 bug。

- `RagConfig` 的类注释写着：「没有数据库 / 关掉 RAG 时，应用要**照常起来** —— 不装向量检索也能跑」；
- 实测：`MVP_RAG_ENABLED=false` ⇒ 启动失败
  `NoSuchBeanDefinitionException: KnowledgeIngestService`；
- 机理：**两个开关不是同一个** ——
  `KnowledgeIndexService` 的条件是 `mvp.knowledge.enabled`，
  它构造器要的 `KnowledgeIngestService` 的条件是 `mvp.rag.enabled`
  ⇒ 关掉 RAG 时后者不存在 ⇒ 构造器注入失败 ⇒ **整个应用起不来**。

⇒ 修法：那个依赖改成**可选**（`@Nullable`）⇒ 没有它就**只写块行**（关键词路的语料照常可用）、
跳过向量写入 ⇒ **降级，而不是起不来**。

## 一、这一站做的四件事

### ① 修 RAG 开关的 bug（`KnowledgeIndexService`）

- `ingestService` 改成 `@Nullable`（Spring 的构造器可选依赖）；
- `index()`：没有它 ⇒ 只写块行 + 打一行 WARN（「只写块行，关键词路可用」）；
- `deleteDocument()`：没有它 ⇒ 跳过向量分块删除。

### ② 引入 Flyway（pom + 配置）

```xml
<dependency><groupId>org.springframework.boot</groupId><artifactId>spring-boot-starter-flyway</artifactId></dependency>
<dependency><groupId>org.flywaydb</groupId><artifactId>flyway-database-postgresql</artifactId></dependency>
```

```yaml
spring:
  flyway:
    enabled: ${MVP_FLYWAY_ENABLED:${MVP_DATASOURCE_ENABLED:false}}
    locations: classpath:db/migration
    baseline-on-migrate: true
    baseline-version: 7
    validate-on-migrate: true
```

### ③ 迁移链归一（★ 这一站最费工的部分）

`postgres/init/01-schema.sql` **退役**（compose 里那个 initdb 挂载也撤了）⇒
schema 的唯一真相变成 `src/main/resources/db/migration/`。

⚠️ 但「归一」不是搬文件那么简单 —— **实测推翻了三个想当然的判断**：

| 想当然的判断 | 实测 | 结论 |
|---|---|---|
| ① init 基线 = 「V12 时代的快照」，V2~V12 的效果都在它里面 ⇒ 可以把 V2~V12 归档 | **不成立**：V3 的 `RENAME COLUMN collection_name → chunk_id` 在基线上直接报 `column "collection_name" does not exist`（基线里的向量表**早就是 V3 之后的形状**）；而 V8~V12 建的 `cs_long_term_memory` 等表**基线里根本没有** | ⇒ **判据要按「效果有没有被基线吸收」逐条判**：吸收了 ⇒ 归档；没吸收 ⇒ 留在链里 |
| ② 把 V2~V12 全放回链里最忠实 | **不成立**：归档 V7 之后，新库的 `cs_knowledge_document` 停在旧的「规则」口径（`rule_count`），而存量库已经是「块」口径（`block_count`）⇒ 差集 | ⇒ **V7 放回链里**（它正是做这次改名的那条） |
| ③ 存量库 baseline 到 20（链的末版）就行 | **不成立**：存量库里 `cs_handoff` / `cs_member` / `cs_slot_filling_progress` / `cs_urge_request` **这四张表从来没建过**（V13/V16 建的）⇒ baseline 到 20 等于「假装它们建过了」⇒ 永远补不上 | ⇒ **baseline-version=7**（存量库确实有 V1~V7 的效果）⇒ V8~V21 在它上面重跑（都是幂等写法）⇒ **那四张表被补齐** |

**最终链**（`src/main/resources/db/migration/`，16 个文件）：

```
V1  基线（原 init 脚本的内容）
V7  知识块模型        ← 效果没被基线吸收 ⇒ 留在链里
V8~V12  长期记忆族    ← 基线里根本没有这些表 ⇒ 留在链里
V13~V20  业务域       ← 原样搬入
V21  收敛迁移         ← 新增：把存量库手工加的东西固化进链
```

**归档**（`postgres/migrations/_folded_into_v1/`，留档不执行）：`V2` `V3` `V4` `V5` `V6`
—— README 里写清了**每一条为什么不能进链**（判据：效果有没有被基线吸收）。

### ④ 门禁与工具

| 件 | 作用 |
|---|---|
| `FlywayMigrationChainTest`（4 条） | 链里文件名合规 / 版本号不重号 / **归档文件不在链里** / baseline-version 指向链里真实存在的版本 / 启用开关与数据库开关同源 |
| `RagToggleStartupGuardTest`（3 条） | `mvp.rag.enabled=false` ⇒ 上下文能起来；`=true` ⇒ 向量路照旧注入；没有向量路时删文档不 NPE |
| `scripts/check-data-consistency.sql`（站 62） | 只读一致性校验 |

## 二、验证（全部真机跑过）

### ① 新环境路径（空库 ⇒ Flyway 从零建）

```
Migrating schema "public" to version "1 - baseline" … "21 - converge legacy extras"
Successfully applied 16 migrations to schema "public", now at version v21 (execution time 00:00.462s)
```

### ② 存量库路径（非空库 ⇒ baseline + 增量）

```
Successfully applied 14 migrations to schema "public", now at version v21 (execution time 00:00.249s)
-- history: BASELINE@7 ⇒ V8…V21
```

### ③ ★ 两库对拍（收敛后存量库 vs 全新建的库）

结构级逐条比对（表 / 列 / 约束 / 索引 / 扩展）：

| 维度 | 差异 |
|---|---|
| 表 | **1**（`cs_knowledge_vector_v5`） |
| 列 | **7**（全在那张死表上） |
| 约束 | **0** |
| 索引 | **4**（全是那张死表的索引） |
| 扩展 | **0** |

⇒ **12 条差异全部来自那张死表**；其余（4 张缺失的表、`cs_order.receiver_address`、
`block_count`、`uk_doc_chunk`、trgm 扩展与索引）**全部对齐** ⇒ 两库同源。

### ④ 真机（应用层）

- `mvp.rag.enabled=false` ⇒ **应用启动成功**（`Started MvpApplication in 12.848 seconds`）⇒ bug 已修；
- 数据一致性自检：`[consistency] 数据一致性自检通过（孤儿行 / 审批位 / 状态矛盾 均为 0）`；
- 注册 → 登录 → 聊天：MiniMax 2.2s 正常答复（探针账号已清理：账号 / 5 笔种子订单 / 轨迹 / 消息全删）。

### ⑤ 单测（含变异测试）

| 用例 | 断言 |
|---|---|
| `RagToggleStartupGuardTest` | 3 条；★ **变异**：去掉 `@Nullable` ⇒ 复现 `NoSuchBeanDefinitionException` ⇒ 打红 |
| `FlywayMigrationChainTest` | 4 条；★ **变异**：`baseline-version=99` ＋ 把归档的 V3 拷回链 ⇒ 2 条打红 |

### ⑥ 全量

`mvn -B -o test -Djacoco.skip=true` ⇒ **707 条，0 失败 0 错误**（本批 +7）。

## 三、★ 顺手记下的三件事

1. **本机库多了一张误建的 `flyway_schema_history`**（BASELINE@20）：
   某次验证实例连到了默认库 customer_service ⇒ Flyway 记了一笔 baseline。
   ⇒ 已删掉（那只是我自己的误留产物，不是用户数据）；**复核：21 张表 / 455 订单 / 64 用户完好**。
   ⇒ 之后真库是 `BASELINE@7 + V8~V21`，与其它环境一致。
2. **真库多了 1 个用户 + 3 笔订单**：`u-demo` 与它的 3 笔订单 ——
   那是 **V13/V18 迁移自带的种子数据**（迁移的种子本来就该落库）⇒ 不是探针残留。
3. **死表 `cs_knowledge_vector_v5`（68 行旧向量数据）**：站 63 先**没删**（删表 = 删数据 ⇒ 要人工确认）
   ⇒ ★ **站 64 已按用户拍板清掉**（走 `V22` 迁移）⇒ 两库结构差异归零 ⇒ 详见 `station64-drop-legacy-vector-table.md`。

## 四、下一格的候选

| 候选 | 说明 |
|---|---|
| ~~死表 `cs_knowledge_vector_v5` 清不清~~ | ✅ **站 64 已清**（用户拍板「清掉，两库完全一致」）⇒ 走 `V22` 迁移，两库结构差异 **0** |
| `init/01-schema.sql` 的历史引用 | 站 10~32 的历史文档里还写着那个路径 ⇒ **历史记录不改**，但要知道它们指的是过去 |
| 发票申请进审批队列 | 站 59 勘误留下的（表/工具/服务/审批位都齐了） |
| 答复前的**审批状态**断言 | 站 57 只覆盖完成态 ⇒ 「已通过/已驳回」没有对应断言 |
