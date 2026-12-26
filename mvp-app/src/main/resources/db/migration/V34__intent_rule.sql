-- ★ 站 106：意图规则表
--
-- ★ 为什么需要它：意图现在是【代码里的规则】⇒ 运营改不动
--   （「退款」这类问法该归到哪个意图、该带哪些分类，只能改代码发版）。
--   ⇒ 规则进库 ⇒ 管理台可维护。
--
-- ⚠️ 本轮先落表 + 管理面；【尚未接进分类器的判定链路】
--   （分类器是 LLM，规则表作为【关键词兜底】接入是下一轮的事）—— 别以为改了表就生效了。

CREATE TABLE IF NOT EXISTS cs_intent_rule (
    intent      VARCHAR(64)  PRIMARY KEY,
    keywords    TEXT,
    category    VARCHAR(64),
    enabled     SMALLINT     NOT NULL DEFAULT 1,
    updated_by  VARCHAR(64),
    update_time TIMESTAMP    NOT NULL DEFAULT now()
);

COMMENT ON TABLE  cs_intent_rule IS '意图规则（站 106）：关键词 ⇒ 意图 ⇒ 分类（★ 尚未接进判定链路）';
COMMENT ON COLUMN cs_intent_rule.keywords IS '逗号分隔的关键词（命中任一即算命中）';
COMMENT ON COLUMN cs_intent_rule.enabled  IS '1=启用 / 0=停用';
