-- ★ 站 32 阶段四：长期记忆的合规与生命周期
--
-- 两件事：
--   ① cs_long_term_memory_consent —— 用户自己的「记忆开关」
--      （关 ⇒ 不写新记忆、不注入旧记忆；这是 ragent/customer_work 都有的「同意/撤回」的最小形态）
--   ② cs_long_term_memory 的 create_time 索引 —— 保留期定时清理要用
--
-- ⚠️ 本项目是单租户 demo，所以没有 tenant_id / scope_id 那套四维主体键
--    （customer_work 有 ⇒ 因为它要多租户 + 行级隔离 + 主体访问权）

CREATE TABLE IF NOT EXISTS cs_long_term_memory_consent (
    -- 主键就是用户 id（一人一条）
    user_id           VARCHAR(64) PRIMARY KEY,
    -- 是否允许系统记住关于这个用户的事
    --   TRUE  = 允许（默认；未建行时按允许处理，与 customer_work 的「默认拒绝」相反——
    --          因为本项目是给人看的 demo，第一次用就该能体验到记忆）
    --   FALSE = 用户关掉了 ⇒ 不写新记忆、不注入旧记忆
    enabled           BOOLEAN     NOT NULL DEFAULT TRUE,
    -- 用户最后一次改这个开关的时间
    updated_at        TIMESTAMP   NOT NULL DEFAULT now(),
    create_time       TIMESTAMP   NOT NULL DEFAULT now()
);

COMMENT ON TABLE cs_long_term_memory_consent IS '长期记忆的用户开关（关掉即停止写入与注入）';

-- 保留期清理用：按写入时间扫过期行
CREATE INDEX IF NOT EXISTS idx_ltm_expire
    ON cs_long_term_memory (invalid_at, create_time);
