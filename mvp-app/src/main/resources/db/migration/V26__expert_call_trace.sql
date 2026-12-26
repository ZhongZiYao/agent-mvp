-- ★ 站 77：轮次留痕加【专家派单】三列（多 Agent P1：派单工具）
--
-- 为什么进留痕表而不是新建一张表：
--   派单是【一轮里的一个动作】，与「本轮路由到哪 / 调了哪些工具 / token 花了多少」同属一轮的画像
--   ⇒ 放进同一行才能直接算「派单率」「派单耗时占比」「派单后是否更准」这些跨维度指标。
--
-- ⚠️ 幂等：ADD COLUMN IF NOT EXISTS ⇒ 存量库重复执行也安全（Flyway 只执行一次，但手工补跑不炸）。

ALTER TABLE cs_turn_trace ADD COLUMN IF NOT EXISTS expert_calls INTEGER NOT NULL DEFAULT 0;
ALTER TABLE cs_turn_trace ADD COLUMN IF NOT EXISTS expert_failures INTEGER NOT NULL DEFAULT 0;
ALTER TABLE cs_turn_trace ADD COLUMN IF NOT EXISTS expert_total_ms BIGINT NOT NULL DEFAULT 0;

COMMENT ON COLUMN cs_turn_trace.expert_calls IS '专家派单次数（站 77）';
COMMENT ON COLUMN cs_turn_trace.expert_failures IS '专家派单失败次数（站 77）';
COMMENT ON COLUMN cs_turn_trace.expert_total_ms IS '专家派单总耗时毫秒（站 77）';
