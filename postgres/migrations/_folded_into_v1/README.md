# 归档：V2~V7（效果已被 V1 基线吸收，**留在链里反而会撞车**）

★ 站 63 起的 schema 真相只有一个：**Flyway**（`src/main/resources/db/migration/`）。

| 文件 | 为什么归档 |
|---|---|
| `V2__tool_tables.sql` | `cs_logistics_trace` 已在基线里 ⇒ 重跑是空操作 |
| `V3__rag_vector_store.sql` | ★ 基线里的 `cs_knowledge_vector` **已经是 V3 之后的形状**（`chunk_id`/`payload`/`vector(1024)`）⇒ 重跑 V3 会报 `column "collection_name" does not exist`（**实测**） |
| `V4__knowledge_corpus_expansion.sql`、`V5__knowledge_corpus_expansion_v2.sql` | 51 条语料种子已在基线里 ⇒ 重跑是 upsert 无变化 |
| `V6__knowledge_admin_and_role.sql` | `cs_knowledge_document` 与 `cs_user.role` 已在基线里 |
| ~~`V7__knowledge_chunk_model.sql`~~ | ★ **已放回链里**（站 63 实测推翻）：它的效果**没被基线吸收** —— chunk 模型 4 列（`chunk_index`/`embedding_text`/`outline_path`/`content_hash`）、`rule_count → block_count` 改名、`uk_doc_chunk` 唯一索引 |

## ★ 判据：一条迁移该不该留在链里，看的是「它的效果有没有被 V1 基线吸收」

- **被吸收了** ⇒ 归档（重跑不是空操作就是直接报错）；
- **没被吸收** ⇒ 留在链里。
  ★ 两个真实的例子（都是站 63 实测出来的，不是猜的）：
  - `V7`：基线里的 `cs_knowledge` 还在用旧的「规则」口径（`rule_count`），
    迁移才把它改成「块」口径（`block_count` + 4 个 chunk 列 + `uk_doc_chunk`）；
  - `V8~V12`：基线里**根本没有** `cs_long_term_memory` 这几张表。

## 不在链里的 V2~V12 效果怎么办

- 全部在 **V1 基线**里（`V1__baseline.sql` = 原 `postgres/init/01-schema.sql` 的内容）；
- 存量库靠 `spring.flyway.baseline-version=7` 接上（存量库确实有 V1~V7 的效果）
  ⇒ `V8~V20` 会在它上面跑一遍（幂等）⇒ **两边同源**。

⚠️ 别再手工 `psql -f` 这些文件 —— 现在的流程是应用启动时 Flyway 自动应用 `db/migration/`。
应急仍可用 `scripts/ApplySql.java`（单文件源码模式）。
