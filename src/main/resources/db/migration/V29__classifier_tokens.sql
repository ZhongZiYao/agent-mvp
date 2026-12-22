-- ★ 站 94：意图分类器自己的 token 成本（★ 站 90 只做了耗时，token 仍不可见）
--
-- 分类器是【独立 Agent】⇒ 它的 token 不在主链路的 prompt_tokens + completion_tokens 里
-- ⇒ 此前「分类器一共烧了多少 token」在系统里【无处可查】
-- ⇒ 补一列把它记下来（可空 ⇒ 存量行不受影响）。

ALTER TABLE cs_turn_trace
    ADD COLUMN IF NOT EXISTS classifier_tokens integer;

COMMENT ON COLUMN cs_turn_trace.classifier_tokens IS '本轮意图分类器自己烧掉的 token（prompt + completion）——★ 它不在主链路的 token 计数里';
