-- ★ 站 32 阶段二：长期记忆（写侧）
--
-- 两张表：
--   cs_long_term_memory        —— 记忆本体（一条 = 一句值得记住的事实）
--   cs_long_term_memory_cursor —— 每用户一个游标（后台学习的增量界线）
--
-- ⚠️ 设计要点：
--   ① 删除走【失效】（invalid_at）而不是物理删 ⇒ 事后能查「什么时候被删的、为什么被删的」
--   ② 记忆表【不在】DAO 层用户过滤白名单里 ⇒ TenantLineInnerInterceptor 自动补
--      AND user_id = 当前身份 ⇒ 用户隔离在 SQL 层自动生效
--   ③ 游标表【在】白名单里（主键就是 user_id，没有 user_id 列）⇒ 见 UserScopeLineHandler
--   ④ 游标推进走 CAS（见 LongTermMemoryCursorMapper#advance）⇒ 多实例下不会重复学习

CREATE TABLE IF NOT EXISTS cs_long_term_memory (
    id                BIGSERIAL PRIMARY KEY,
    user_id           VARCHAR(64)  NOT NULL,
    content           TEXT         NOT NULL,
    -- 来源类型：BACKGROUND（后台抽取）/ FLUSH（模型主动落盘）
    source_type       VARCHAR(32)  NOT NULL DEFAULT 'BACKGROUND',
    -- 来源消息号（可追溯到「这句话是从哪条消息学来的」）
    source_message_id VARCHAR(64),
    -- 这条事实在对话里被表达的时间
    expressed_at      TIMESTAMP,
    -- 失效时间；NULL = 有效
    invalid_at        TIMESTAMP,
    create_time       TIMESTAMP    NOT NULL DEFAULT now(),
    update_time       TIMESTAMP    NOT NULL DEFAULT now()
);

-- 读「当前有效记忆」的主索引：WHERE user_id = ? AND invalid_at IS NULL ORDER BY create_time, id
CREATE INDEX IF NOT EXISTS idx_ltm_user_active
    ON cs_long_term_memory (user_id, invalid_at, create_time, id);

CREATE TABLE IF NOT EXISTS cs_long_term_memory_cursor (
    -- 主键就是 user_id（一个用户一条游标）
    user_id           VARCHAR(64) PRIMARY KEY,
    -- 最后一个已学消息的 id；还没推进过时为 NULL
    last_message_id   VARCHAR(64),
    create_time       TIMESTAMP    NOT NULL DEFAULT now(),
    update_time       TIMESTAMP    NOT NULL DEFAULT now()
);
