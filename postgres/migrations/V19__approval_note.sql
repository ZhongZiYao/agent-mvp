-- ★ 站 60：审批意见 / 驳回理由落库
--
-- 为什么加这一列：站 59 的审批动作带了 note（审批意见 / 驳回理由），
-- 但表里只有 approver / approve_time ⇒ 理由只进了审计日志，
-- **用户侧查不到** —— 用户问「为什么被驳回」，客服答不出来，
-- 「审批结果回显」就只回显了半截。
--
-- ⚠️ 只给【进了审批队列】的两张表加：退款与售后。
--   发票申请表（cs_invoice_request）目前还没有接入审批队列
--   （站 59 的勘误：发票其实有工具与服务，缺的是「进队列」这一步），
--   等它接进队列时再补这一列 —— 宁可晚加，不要留一列永远为空的字段。

ALTER TABLE cs_refund
    ADD COLUMN IF NOT EXISTS approve_note VARCHAR(512);

ALTER TABLE cs_after_sale_request
    ADD COLUMN IF NOT EXISTS approve_note VARCHAR(512);

COMMENT ON COLUMN cs_refund.approve_note
    IS '审批意见 / 驳回理由（用户侧可见，客服可直接转述）';
COMMENT ON COLUMN cs_after_sale_request.approve_note
    IS '审批意见 / 驳回理由（用户侧可见，客服可直接转述）';
