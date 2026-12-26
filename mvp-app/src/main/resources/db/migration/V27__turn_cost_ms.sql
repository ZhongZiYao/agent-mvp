-- ★ 站 78：轮次留痕加【本轮总耗时】
--
-- 为什么需要：站 78 要量化「派单的耗时成本」⇒ 必须有「这一轮花了多久」，
-- 而之前只有专家派单那一段（expert_total_ms），没有整轮耗时
-- ⇒ 「派单轮 vs 不派单轮」的耗时差算不出来。

ALTER TABLE cs_turn_trace ADD COLUMN IF NOT EXISTS cost_ms BIGINT NOT NULL DEFAULT 0;

COMMENT ON COLUMN cs_turn_trace.cost_ms IS '本轮总耗时毫秒（站 78）';
