# 站 64：清掉旧向量表（两库彻底一致）

> 日期：2026-12-16 ｜ 性质：站 63 收尾（用户拍板：「清掉，两库完全一致」）

## 〇、这一站做什么

站 63 上 Flyway 后做了【存量库 vs 全新建的库】结构对拍，**唯一剩下的差异**是一张死表：

```
cs_knowledge_vector_v5 —— V3 把向量表对齐框架之前的旧名，68 行【旧语料的向量】
                          （doc_id 形如 kb-refund-overdue，embedding 是旧版语料的）
```

⇒ 它**没人读也没人写**：框架的 `PgVectorStore` 用的是 `cs_knowledge_vector`
（★ 别删错 —— 活的那张 170 行，是当前语料的向量；删错了 RAG 直接瘫）。

## 一、为什么用**迁移**删，而不是手工 `psql`

迁移 = 「**所有环境做同一件事**」⇒

- 新库：本来就没有这张表 ⇒ `DROP TABLE IF EXISTS` 是**空操作**，不报错；
- 存量库：删掉 ⇒ 两边收敛；
- 而手工 SQL **只会改我这一个库** ⇒ 下次重建环境又漂回去了 ⇒ 那就等于没做。

⇒ `src/main/resources/db/migration/V22__drop_legacy_vector_table.sql`：

```sql
DROP TABLE IF EXISTS cs_knowledge_vector_v5;
```

★ 历史保留：git 里随时能找回删之前的版本，不需要额外备份文件。

## 二、验证

| 项 | 结果 |
|---|---|
| 迁移应用 | `Migrating schema "public" to version "22 - drop legacy vector table"` ⇒ `Successfully applied 1 migration … now at version v22`（0.021s） |
| 死表 | **已不存在**（`information_schema` 里 0 行） |
| 活表 | `cs_knowledge_vector` **170 行完好**（没碰） |
| ★ 两库对拍（真实库 vs 从零建的库） | 表 **0** / 列 **0** / 约束 **0** / 索引 **0** / 扩展 **0** ⇒ **结构差异 0 ⇒ 两库完全一致** |
| 新库路径 | 从零建库：`Successfully applied 17 migrations … v22`（0.479s，V22 在新库上是空操作） |

## 三、★ 顺带再记一个坑（同一个坑的第二次出现）

**`mvn compile` 不删旧资源** ⇒ 归档过的迁移文件会**残留在 `target/classes/db/migration/`** 里
⇒ Flyway 从 classpath 读 ⇒ **归档的 V3 又被执行** ⇒ 新库直接建不起来：

```
Migration of schema "public" to version "3 - rag vector store" failed!
Message : ERROR: column "collection_name" does not exist
```

⇒ 归档迁移后必须清一次：

```bash
rm -rf target/classes/db/migration && mvn -o compile
```

⚠️ **CI 与镜像构建不受影响**（`ci.yml` 与 `Dockerfile` 都用 `mvn clean ...`）⇒ 只是本地开发的坑。
⚠️ 但它**值得写进文档**：本地开发最常犯的错就是「以为归档了，结果它还在跑」。
