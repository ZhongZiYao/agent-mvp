-- ★ 站 90：意图分类器自己的耗时与调用次数（【此前完全不可见】）
--
-- 分类器是主链路的前置调用（ToolScopeMiddleware 在主 Agent 之前跑它）
-- ⇒ 它的耗时全部落在用户的等待时间里
-- ⇒ 而此前 cs_turn_trace 里【没有任何一列】记它 ⇒ 「分类器值不值得开」没有成本数据。
--
-- ⚠️ 两列都【可空】：存量行没有这两个值，不该被 NOT NULL 挡住
--   （★ 站 77 的教训：加列忘了赋值 ⇒ NOT NULL 违反 ⇒ 整张表落库失败、观测静默失效）。

ALTER TABLE cs_turn_trace
    ADD COLUMN IF NOT EXISTS classifier_calls integer,
    ADD COLUMN IF NOT EXISTS classifier_ms    integer;

COMMENT ON COLUMN cs_turn_trace.classifier_calls IS '本轮意图分类器的调用次数（0 = 没跑，例如分类器关着）';
COMMENT ON COLUMN cs_turn_trace.classifier_ms    IS '本轮意图分类器的总耗时（毫秒）——用户白等的那部分';
