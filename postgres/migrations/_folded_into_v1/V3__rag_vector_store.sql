-- ★ 站 19：向量表对齐【AgentScope 框架的 PgVectorStore】+ 维度跟随实际 embedding 模型
--
-- 【实测，javap 核实，非猜测】框架的 PgVectorStore 写的列是这 6 个：
--   id (VARCHAR(64) PK) / embedding (vector(N)) / doc_id (VARCHAR)
--   / chunk_id (VARCHAR) / content (TEXT) / payload (JSONB)
-- 而站 10 建的本项目表是：
--   id / doc_id / collection_name / content / metadata / embedding / create_time
--   ⇒ 列名对不上（collection_name ↔ chunk_id、metadata ↔ payload）。
--   ⚠️ 而框架的建表语句是 CREATE TABLE IF NOT EXISTS —— 表已存在时它【不会】改结构，
--     于是第一次写入就会报「column chunk_id does not exist」。
--
-- ⇒ 本迁移做四件事（表是空的 ⇒ 零数据损失）：
--   ① 列名改名，对齐框架的列集合；
--   ② 维度 1536 → 1024：维度必须与实际使用的 embedding 模型一致，
--      本项目用本地 Ollama 的 bge-m3（【实测】1024 维），否则 pgvector 直接拒写；
--      ⚠️ 「与 ragent 同构的 1536」是 ragent 用百炼 text-embedding-v4 的选择，
--         本站用本地模型 ⇒ 维度跟着自己的 embedding 走；
--   ③ 索引名对齐框架的推导规则（框架自己会 CREATE INDEX IF NOT EXISTS
--      idx_<表名>_doc_id 与 idx_<表名>_vector）—— 先建好，框架那步就是 no-op，
--      不会出现两个 HNSW 索引；
--   ④ payload 的 GIN 索引改名（保留：将来若按元数据过滤要用）。

-- ① 列名对齐框架
ALTER TABLE cs_knowledge_vector RENAME COLUMN collection_name TO chunk_id;
ALTER TABLE cs_knowledge_vector RENAME COLUMN metadata TO payload;

-- ② 维度跟随实际使用的 embedding 模型（本地 bge-m3 = 1024 维，实测）
ALTER TABLE cs_knowledge_vector ALTER COLUMN embedding TYPE vector(1024);

-- ③ 索引：旧的（站 10 建的）改名/替换成框架推导出来的名字
DROP INDEX IF EXISTS idx_kv_collection_name;
DROP INDEX IF EXISTS idx_kv_embedding;
ALTER INDEX IF EXISTS idx_kv_metadata RENAME TO idx_cs_knowledge_vector_payload;

CREATE INDEX IF NOT EXISTS idx_cs_knowledge_vector_doc_id ON cs_knowledge_vector (doc_id);
CREATE INDEX IF NOT EXISTS idx_cs_knowledge_vector_vector ON cs_knowledge_vector USING hnsw (embedding vector_cosine_ops);

-- ④ 注释同步（COMMENT ON COLUMN 的旧名已经随改名失效，重写一遍）
COMMENT ON TABLE  cs_knowledge_vector                IS '知识库向量存储表（AgentScope PgVectorStore 结构）';
COMMENT ON COLUMN cs_knowledge_vector.id             IS '分块 ID（框架的主键，upsert 用它）';
COMMENT ON COLUMN cs_knowledge_vector.doc_id         IS '所属知识文档 id（关联 cs_knowledge.doc_id）';
COMMENT ON COLUMN cs_knowledge_vector.chunk_id       IS '分块序号（框架的 chunk_id 列）';
COMMENT ON COLUMN cs_knowledge_vector.content        IS '分块文本内容';
COMMENT ON COLUMN cs_knowledge_vector.payload        IS '元数据（框架的 payload 列，JSONB）';
COMMENT ON COLUMN cs_knowledge_vector.embedding      IS '向量（维度 = 本项目实际使用的 embedding 模型维度：本地 bge-m3 = 1024）';
COMMENT ON COLUMN cs_knowledge_vector.create_time    IS '创建时间';
