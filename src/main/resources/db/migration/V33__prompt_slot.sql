-- ★ 站 104：提示词按槽位配置
--
-- ★ 为什么需要它：提示词现在写死在代码里 ⇒ 改一句话要【改代码 + 发版 + 重启】
--   ⇒ 运营临时加一条约束（比如「大促期间退款时效 15 天」）要等一次发布。
--   ⇒ 槽位化之后：提示词本体进库 ⇒ 管理台改完，**新建会话立即生效**。
--
-- ★ 表结构支持多个槽位（slot_key 主键）⇒ 以后要拆「语言段 / 工具段」不用改表。

CREATE TABLE IF NOT EXISTS cs_prompt_slot (
    slot_key     VARCHAR(64)  PRIMARY KEY,
    content      TEXT         NOT NULL,
    updated_by   VARCHAR(64),
    update_time  TIMESTAMP    NOT NULL DEFAULT now()
);

COMMENT ON TABLE  cs_prompt_slot IS '提示词槽位（站 104）：按槽位覆盖提示词，改完不用发版';
COMMENT ON COLUMN cs_prompt_slot.slot_key   IS '槽位键（system.core / system.policy.override …）';
COMMENT ON COLUMN cs_prompt_slot.content    IS '覆盖后的内容；★ 删掉这一行即可回到内置值';
COMMENT ON COLUMN cs_prompt_slot.updated_by IS '谁改的';
