-- ★ 站 70：<b>知识缺口闭环</b>（差距表 B8）
--
-- 【这条闭环是什么】
--   检索「没命中」⇒ 记一条【知识缺口】⇒ 人工/复评派生出【候选规则】⇒ 人工批准 ⇒
--   【发布】到知识库 ⇒ 以后同一个问题就能命中了。
--
-- ★ 为什么缺口是【全局】的：政策对所有用户一致 ⇒ 同一个问题没命中，
--   对所有用户都是缺口 ⇒ 不按用户分桶（检索工具本身也刻意不注入身份）。
--
-- ★ 为什么「发布」只要写【块行】：cs_knowledge 是业务真相，cs_knowledge_vector 是
--   【派生索引】（启动时重建，站 19 的纪律）⇒ 发布 = 写一条块行，不需要碰向量表。

CREATE TABLE IF NOT EXISTS cs_knowledge_gap (
    id          BIGSERIAL PRIMARY KEY,
    question    TEXT        NOT NULL,                  -- 用户问的原话
    category    VARCHAR(64),                           -- 检索时带的分类（可空）
    source      VARCHAR(32) NOT NULL DEFAULT 'NOT_HIT', -- NOT_HIT（没命中）/ BADCASE（低分反馈）
    session_id  VARCHAR(64),                           -- 来源会话（可空）
    user_id     VARCHAR(64),                           -- 来源用户（可空）
    status      VARCHAR(16) NOT NULL DEFAULT 'OPEN',  -- OPEN / CANDIDATED / DISMISSED
    candidate_id BIGINT,                               -- 派生出的候选规则 id
    create_time TIMESTAMP   NOT NULL DEFAULT now(),
    update_time TIMESTAMP   NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_knowledge_gap_status ON cs_knowledge_gap (status, create_time);
-- ⚠️ 【同一个坑第二次踩】（V23 已修过一次）：PG 里 `question(64)` 是【函数调用】不是前缀索引
--   ⇒ 会报「function question(integer) does not exist」；前缀索引要写 substring(question,1,64)
CREATE INDEX IF NOT EXISTS idx_knowledge_gap_question ON cs_knowledge_gap (substring(question, 1, 64));

CREATE TABLE IF NOT EXISTS cs_knowledge_candidate (
    id          BIGSERIAL PRIMARY KEY,
    gap_id      BIGINT,                                -- 来源缺口（可空：也可人工直接建候选）
    doc_id      VARCHAR(64),                           -- 发布后的 doc_id（kb-candidate-<id>）
    title       VARCHAR(256) NOT NULL,
    content     TEXT        NOT NULL,
    category    VARCHAR(64),
    source      VARCHAR(32) NOT NULL DEFAULT 'GAP',
    status      VARCHAR(16) NOT NULL DEFAULT 'PENDING', -- PENDING / APPROVED / REJECTED / PUBLISHED
    reviewer    VARCHAR(64),                           -- 复评人
    review_note VARCHAR(512),                          -- 复评意见
    create_time TIMESTAMP   NOT NULL DEFAULT now(),
    update_time TIMESTAMP   NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_knowledge_candidate_status ON cs_knowledge_candidate (status, create_time);
