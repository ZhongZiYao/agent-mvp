-- ★ 站 68：客服闭环的另一半 —— 满意度 / 差评（badcase）/ 死信
--
-- 【为什么要有这三张表】
--   站 50~67 把「用户 → 工具 → 答复」这条路修得很干净，但缺了**回头看**的能力：
--   ① 用户说「这条答得不对 / 我不满意」⇒ 现在无处可落 ⇒ 改进无从谈起；
--   ② 异步写侧（MQ 切块/入库）失败 ⇒ 消息重试 16 次后就**丢了** ⇒ 没有留痕；
--   ⇒ 这三张表就是「回头看」的落点：反馈能收、坏案例能捞、死信能查。

-- ── ① 满意度 ────────────────────────────────────────────────────────
CREATE TABLE IF NOT EXISTS cs_chat_satisfaction (
    id          BIGSERIAL PRIMARY KEY,
    session_id  VARCHAR(64)  NOT NULL,
    user_id     VARCHAR(64)  NOT NULL,
    rating      INT          NOT NULL,                    -- 1~5
    comment     VARCHAR(512),
    create_time TIMESTAMP    NOT NULL DEFAULT now(),
    update_time TIMESTAMP    NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_satisfaction_user ON cs_chat_satisfaction (user_id, create_time);
CREATE INDEX IF NOT EXISTS idx_satisfaction_session ON cs_chat_satisfaction (session_id);

-- ── ② 差评 / 坏案例 ─────────────────────────────────────────────────
-- ★ 低分（<=2）或有文字意见的会话【自动】进这张表 ⇒ 改进的输入就是它。
CREATE TABLE IF NOT EXISTS cs_badcase (
    id          BIGSERIAL PRIMARY KEY,
    session_id  VARCHAR(64)  NOT NULL,
    user_id     VARCHAR(64)  NOT NULL,
    question    TEXT,                                     -- 用户问的（服务端从会话里取，不信前端）
    answer      TEXT,                                     -- 模型的答复（同上）
    rating      INT,                                      -- 当时的评分
    reason      VARCHAR(64),                              -- 用户给的原因（如「答错了」「查不到」）
    status      VARCHAR(16) NOT NULL DEFAULT 'OPEN',      -- OPEN / REVIEWED / IGNORED
    create_time TIMESTAMP    NOT NULL DEFAULT now(),
    update_time TIMESTAMP    NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_badcase_status ON cs_badcase (status, create_time);
CREATE INDEX IF NOT EXISTS idx_badcase_user ON cs_badcase (user_id, create_time);

-- ── ③ 死信 ──────────────────────────────────────────────────────────
-- ★ 异步写侧失败的留痕：MQ 重试耗尽后消息就没了 ⇒ 这里记下来，至少能查、能人工处理。
CREATE TABLE IF NOT EXISTS cs_dead_letter (
    id          BIGSERIAL PRIMARY KEY,
    source      VARCHAR(64)  NOT NULL,                    -- 来源（消费者/主题）
    payload     TEXT,                                     -- 原始载荷
    error       VARCHAR(512),                             -- 失败原因
    attempts    INT          NOT NULL DEFAULT 1,           -- 累计失败次数
    status      VARCHAR(16)  NOT NULL DEFAULT 'PENDING',  -- PENDING / REDONE / IGNORED
    create_time TIMESTAMP    NOT NULL DEFAULT now(),
    update_time TIMESTAMP    NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_dead_letter_status ON cs_dead_letter (status, create_time);
-- ★ 幂等查询是「同源 + 同载荷 + PENDING」⇒ 索引到 source + status 就够
--   （⚠️ 载荷是 TEXT，不能写 payload(64) —— PG 会把它当成调用 payload 函数 ⇒ 报
--     「function payload(integer) does not exist」；前缀索引要写 substring(payload,1,64)）
CREATE INDEX IF NOT EXISTS idx_dead_letter_source ON cs_dead_letter (source, status);
