-- ★ 站 30：知识库从「规则行」改成「块行」（对齐 ragent 的 t_knowledge_chunk）
--
-- 【为什么改】
--   站 28/29 的写入链路是「纯文本 → 按空行分段 → 叫它规则行 → 再切一刀」，
--   而【空行不是语义边界】：站 29 实测一份 3 页政策 PDF 被切成 18 条碎片，
--   句子被拦腰截断（"…最多可延后 20" 与 "个自然日，客户…" 成了两条规则）。
--   ragent 的做法是「文档 → 结构化 Block（标题/段落/列表/表格…）→ 按类型切
--   → 按标题分节打包 → 装配」，知识表里存的是【块】。
--
-- 【这次迁移做四件事】
--   ① cs_knowledge 加列：chunk_index / embedding_text / outline_path / content_hash
--   ② 唯一约束 doc_id → (doc_id, chunk_index)
--   ③ 种子语料回填：51 条手工政策 = 51 个「只有一个块的文档」
--   ④ 清理站 28/29 留下的 <docId>-rN 规则行（含两份简历 PDF 的 87 条碎片）
--
-- 【★ 为什么种子语料只回填、不重新解析】
--   评测集（src/test/resources/rag/golden-set.json，108 条）是按【doc_id】断言的
--   （expected: ["kb-refund-arrival"] …）⇒ 语料的粒度必须仍是「一条政策一个 doc_id」。
--   把 4 个源 .md 合成一个文档会把 doc_id 变成文件级 ⇒ 评测口径就变了。
--   ⇒ 种子保持「51 条手工政策 = 51 个单块文档」；切块改造的效果改用【上传链路】单独验收。
--
-- 【幂等】本迁移可重复执行（列/索引都是 IF NOT EXISTS，列改名走 DO 块判定）。

-- ① cs_knowledge 加列（块语义）
ALTER TABLE cs_knowledge ADD COLUMN IF NOT EXISTS chunk_index   INT         NOT NULL DEFAULT 0;
ALTER TABLE cs_knowledge ADD COLUMN IF NOT EXISTS embedding_text TEXT;
ALTER TABLE cs_knowledge ADD COLUMN IF NOT EXISTS outline_path  TEXT;
ALTER TABLE cs_knowledge ADD COLUMN IF NOT EXISTS content_hash   VARCHAR(64);

COMMENT ON COLUMN cs_knowledge.chunk_index   IS '块序号（同一文档内从 0 递增）';
COMMENT ON COLUMN cs_knowledge.embedding_text IS '向量文本：章节路径 + 正文（重建向量的唯一来源）';
COMMENT ON COLUMN cs_knowledge.outline_path  IS '章节层级路径（人读格式，如 售后政策 / 退款规则）';
COMMENT ON COLUMN cs_knowledge.content_hash  IS '块内容哈希（幂等/去重用）';

-- ② 唯一约束：一个文档可以有多个块
ALTER TABLE cs_knowledge DROP CONSTRAINT IF EXISTS uk_doc_id;
DROP INDEX IF EXISTS uk_doc_id;
CREATE UNIQUE INDEX IF NOT EXISTS uk_doc_chunk ON cs_knowledge(doc_id, chunk_index);

-- ③ 种子语料回填：手工写好的政策天然就是「只有一个块的文档」
UPDATE cs_knowledge SET embedding_text = content WHERE embedding_text IS NULL;
UPDATE cs_knowledge SET outline_path = title WHERE outline_path IS NULL;

-- ④ 清理旧的「规则行」（站 28/29 的 <docId>-rN 形状）
--    先把受影响的上传文档标成 FAILED 并说明原因（原件还在 MinIO，可重新上传），
--    再删规则行与它们的向量分块 —— 顺序反了就找不到受影响文档了。
UPDATE cs_knowledge_document d
   SET status = 'FAILED',
       last_error = '站 30 切块改造：旧的「按空行分段」规则已废弃，请重新上传该文档',
       rule_count = 0,
       chunk_count = 0
 WHERE EXISTS (SELECT 1 FROM cs_knowledge k WHERE k.doc_id LIKE d.doc_id || '-r%');

DELETE FROM cs_knowledge        WHERE doc_id ~ '^doc-[0-9a-f]+-r[0-9]+$';
DELETE FROM cs_knowledge_vector WHERE doc_id ~ '^doc-[0-9a-f]+-r[0-9]+$';

-- ⑤ 文档表的列名跟着改口径：rule_count → block_count（「规则」这个概念没了）
DO $$
BEGIN
  IF EXISTS (SELECT 1 FROM information_schema.columns
             WHERE table_name = 'cs_knowledge_document' AND column_name = 'rule_count') THEN
    ALTER TABLE cs_knowledge_document RENAME COLUMN rule_count TO block_count;
  END IF;
END $$;

COMMENT ON COLUMN cs_knowledge_document.block_count IS '解析出的块数（写进 cs_knowledge 的行数）';
COMMENT ON COLUMN cs_knowledge_document.chunk_count IS '写进向量表的分块数（= 块数）';
