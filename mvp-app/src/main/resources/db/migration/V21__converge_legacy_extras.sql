-- ★ 站 63：<b>收敛迁移</b> —— 把存量库手工加的东西固化进迁移链
--
-- 【为什么有这一条】
--   站 63 把 schema 交给 Flyway 时，做了一次【存量库 vs 全新建的库】的结构比对（实测），
--   发现存量库里有两个【不在任何迁移里】的东西 —— 当年手工加的：
--
--   ① pg_trgm 扩展 + idx_knowledge_trgm（cs_knowledge 的「标题+正文」trigram GIN 索引）
--      ⇒ 这是【有用的优化】⇒ 固化进链：存量库与新库从此都有它。
--
--   ② cs_knowledge_vector_v5（旧向量表，68 行旧向量数据）
--      ⇒ 这是【死表】：框架的 PgVectorStore 用的是 cs_knowledge_vector（V3 对齐后的名字），
--        旧表没人读也没人写。
--      ⇒ ★ 但删它 = 删 68 行历史向量数据 ⇒ **本迁移不删**（要删得人工确认，见站 63 文档）。
--      ⇒ 于是新库没有这张表、存量库有 ⇒ 这是【有意保留的已知差异】，不是漂移。
--
-- ⚠️ 本迁移只做【加法】：不删表、不删行、不改已有列。
--   （原则：迁移只往前修结构，历史数据的去留是【人的决定】，不是脚本顺手做的。）

-- ① trigram 全文索引（知识库关键词路用）
CREATE EXTENSION IF NOT EXISTS pg_trgm;

CREATE INDEX IF NOT EXISTS idx_knowledge_trgm
    ON cs_knowledge USING gin ((title || ' ' || content) gin_trgm_ops);
