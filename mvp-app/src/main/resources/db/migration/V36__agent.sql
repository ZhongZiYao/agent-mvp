-- ★ 站 112（批次 B）：<b>智能体</b>。
--
-- ★ 为什么要有这张表：原先「人设」只有两个全局提示词槽位（system.core /
--   system.policy.override），改一次就是改【整个系统】的说话方式
--   ⇒ 想给「退款助手」「物流助手」各自一套人设，只能再加槽位键，键会爆炸。
--   ⇒ 引入「智能体」实体：每个智能体有自己的【槽位前缀】，
--   槽位键 = 前缀 + 基础键（refund. + system.core = refund.system.core）。
--
-- ★ 默认智能体（prefix = ''）沿用既有的两个槽位键
--   ⇒ 迁移后【运行时行为不变】，已有数据也不用搬。
CREATE TABLE IF NOT EXISTS cs_agent (
    id             VARCHAR(64)  PRIMARY KEY,
    name           VARCHAR(64)  NOT NULL,
    description    VARCHAR(512),
    -- ★ 槽位前缀：空 = 默认智能体；非空必须以 '.' 结尾（保证与基础键不粘连）
    prompt_prefix  VARCHAR(32)  NOT NULL DEFAULT '',
    -- ★ 激活标记：同一时刻至多一个（激活新的会先把旧的置 0）
    active         SMALLINT     NOT NULL DEFAULT 0,
    created_by     VARCHAR(64),
    create_time    TIMESTAMP    NOT NULL DEFAULT now(),
    update_time    TIMESTAMP    NOT NULL DEFAULT now()
);

COMMENT ON TABLE  cs_agent IS '智能体（站 112）：每个智能体有自己的槽位前缀与激活态';
COMMENT ON COLUMN cs_agent.prompt_prefix IS '槽位前缀；空 = 默认智能体（沿用 system.core / system.policy.override）';
COMMENT ON COLUMN cs_agent.active        IS '是否被新会话采用；同一时刻至多一个';

-- ★ 种一行默认智能体（迁移后运行时行为不变：还是读那两个全局槽位）
INSERT INTO cs_agent (id, name, description, prompt_prefix, active, created_by)
VALUES ('default', '默认智能体',
        '★ 前缀为空 ⇒ 沿用既有的 system.core / system.policy.override 两个槽位',
        '', 1, 'system')
ON CONFLICT (id) DO NOTHING;
