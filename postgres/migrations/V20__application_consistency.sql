-- ★ 站 62：申请类表与订单之间的一致性（清理历史脏数据 + 加外键）
--
-- ★ 为什么有这一站：
--   前面这些表之间【没有外键】⇒ 删订单不会连带删它的申请/轨迹
--   ⇒ 留下【悬挂行】（order_no 在 cs_order 里已经不存在）
--   ⇒ 而申请是【按单号查】的、不与订单联动 ⇒ **用户能查到一笔挂在不存在订单上的申请**
--   （真机实测：模型如实转述「退款单 RF… 存在」——库里确实有，但它的订单已经没了）
--
--   ⇒ 这一站从根上解决：申请/轨迹**必须**挂在真实存在的订单上。
--
-- ⚠️ 本文件【可重复执行】：清理部分是幂等的 DELETE，约束部分用 DO 块判存在再加。

-- ─────────────────────────────────────────────────────────────
-- ① 清理历史不一致
-- ─────────────────────────────────────────────────────────────

-- ①-0 发票申请表也补上「审批意见」列 ——
--   站 60 只给退款/售后两表加了（发票当时还没进审批队列），
--   但三张申请表的形状应当一致 ⇒ 这里补齐，避免发票进队列时又是一次结构漂移。
ALTER TABLE cs_invoice_request
    ADD COLUMN IF NOT EXISTS approve_note VARCHAR(512);

COMMENT ON COLUMN cs_invoice_request.approve_note
    IS '审批意见 / 驳回理由（用户侧可见）';

-- ①-1 孤儿行：订单没了 ⇒ 这笔申请/轨迹没有意义 ⇒ 删
DELETE FROM cs_refund r
WHERE NOT EXISTS (SELECT 1 FROM cs_order o WHERE o.order_no = r.order_no);

DELETE FROM cs_after_sale_request a
WHERE NOT EXISTS (SELECT 1 FROM cs_order o WHERE o.order_no = a.order_no);

DELETE FROM cs_invoice_request i
WHERE NOT EXISTS (SELECT 1 FROM cs_order o WHERE o.order_no = i.order_no);

DELETE FROM cs_logistics_trace t
WHERE NOT EXISTS (SELECT 1 FROM cs_order o WHERE o.order_no = t.order_no);

-- ①-2 状态与审批位打架 —— 两种方向各修一次：
--   (a) 状态说「人工已决定」，却没有审批人/审批时间 ⇒ 这条决定【不可追溯】
--       ⇒ 保守回退成待审，并把审批信息清空（一致优先；渠道事实态不动，见下）
--   (b) 状态说「待审」，却带着审批位/审批意见 ⇒ 矛盾 ⇒ 清空审批位与意见
--
-- ⚠️ 【渠道事实态】不动：REFUNDED（钱已退）与 ISSUED（票已开）是【支付/开票渠道的事实】，
--   不是「人工审批」⇒ 即使没有审批人也成立 ⇒ 回退它们会把真退款说成待审 ⇒ 那是更糟的数据。

-- (a) 人工决定态缺审批位 ⇒ 回退成待审（退款 / 售后 / 发票各有自己的待审词）
UPDATE cs_refund
SET status = 'APPLYING', approver = NULL, approve_time = NULL, approve_note = NULL
WHERE status IN ('APPROVED', 'REJECTED')
  AND (approver IS NULL OR approve_time IS NULL);

UPDATE cs_after_sale_request
SET status = 'PENDING_REVIEW', approver = NULL, approve_time = NULL, approve_note = NULL
WHERE status IN ('APPROVED', 'REJECTED')
  AND (approver IS NULL OR approve_time IS NULL);

UPDATE cs_invoice_request
SET status = 'PENDING_REVIEW', approver = NULL, approve_time = NULL, approve_note = NULL
WHERE status = 'REJECTED'
  AND (approver IS NULL OR approve_time IS NULL);

-- (b) 待审态却有审批位 ⇒ 清空审批位
UPDATE cs_refund
SET approver = NULL, approve_time = NULL
WHERE status = 'APPLYING' AND (approver IS NOT NULL OR approve_time IS NOT NULL);

UPDATE cs_after_sale_request
SET approver = NULL, approve_time = NULL
WHERE status = 'PENDING_REVIEW' AND (approver IS NOT NULL OR approve_time IS NOT NULL);

UPDATE cs_invoice_request
SET approver = NULL, approve_time = NULL
WHERE status = 'PENDING_REVIEW' AND (approver IS NOT NULL OR approve_time IS NOT NULL);

-- ①-3 待审态却带着审批意见（意见属于某一次「决定」）⇒ 清空
UPDATE cs_refund SET approve_note = NULL
WHERE status = 'APPLYING' AND approve_note IS NOT NULL;

UPDATE cs_after_sale_request SET approve_note = NULL
WHERE status = 'PENDING_REVIEW' AND approve_note IS NOT NULL;

UPDATE cs_invoice_request SET approve_note = NULL
WHERE status = 'PENDING_REVIEW' AND approve_note IS NOT NULL;

-- ─────────────────────────────────────────────────────────────
-- ② 加外键：删订单 ⇒ 连带删它的申请/轨迹（ON DELETE CASCADE）
-- ─────────────────────────────────────────────────────────────
--
-- 为什么是 CASCADE 而不是 RESTRICT：
--   订单没了 ⇒ 这笔申请/轨迹【没有意义】⇒ 留着就是悬挂行 ⇒ CASCADE 与业务语义一致。
--
-- ⚠️ 子表列上要建索引（PG 不会自动建）⇒ 否则级联删除会全表扫。

CREATE INDEX IF NOT EXISTS idx_cs_refund_order_no ON cs_refund(order_no);
CREATE INDEX IF NOT EXISTS idx_cs_after_sale_order_no ON cs_after_sale_request(order_no);
CREATE INDEX IF NOT EXISTS idx_cs_invoice_request_order_no ON cs_invoice_request(order_no);
CREATE INDEX IF NOT EXISTS idx_cs_logistics_trace_order_no ON cs_logistics_trace(order_no);

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_cs_refund_order') THEN
        ALTER TABLE cs_refund
            ADD CONSTRAINT fk_cs_refund_order
            FOREIGN KEY (order_no) REFERENCES cs_order(order_no) ON DELETE CASCADE;
    END IF;

    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_cs_after_sale_order') THEN
        ALTER TABLE cs_after_sale_request
            ADD CONSTRAINT fk_cs_after_sale_order
            FOREIGN KEY (order_no) REFERENCES cs_order(order_no) ON DELETE CASCADE;
    END IF;

    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_cs_invoice_request_order') THEN
        ALTER TABLE cs_invoice_request
            ADD CONSTRAINT fk_cs_invoice_request_order
            FOREIGN KEY (order_no) REFERENCES cs_order(order_no) ON DELETE CASCADE;
    END IF;

    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_cs_logistics_trace_order') THEN
        ALTER TABLE cs_logistics_trace
            ADD CONSTRAINT fk_cs_logistics_trace_order
            FOREIGN KEY (order_no) REFERENCES cs_order(order_no) ON DELETE CASCADE;
    END IF;
END
$$;

COMMENT ON CONSTRAINT fk_cs_refund_order ON cs_refund
    IS '★ 站 62：申请必须挂在真实订单上（删订单连带删申请）—— 防「悬挂申请」';
COMMENT ON CONSTRAINT fk_cs_after_sale_order ON cs_after_sale_request
    IS '★ 站 62：申请必须挂在真实订单上（删订单连带删申请）';
COMMENT ON CONSTRAINT fk_cs_invoice_request_order ON cs_invoice_request
    IS '★ 站 62：申请必须挂在真实订单上（删订单连带删申请）';
COMMENT ON CONSTRAINT fk_cs_logistics_trace_order ON cs_logistics_trace
    IS '★ 站 62：物流轨迹必须挂在真实订单上（删订单连带删轨迹）';
