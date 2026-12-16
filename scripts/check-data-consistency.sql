-- ★ 站 62：数据一致性校验（人工 / CI 跑；只读，不改数据）
--
-- 用法：psql -U postgres -d customer_service -f scripts/check-data-consistency.sql
--
-- 与启动自检（DataConsistencyChecker）同一套口径 ⇒ 两边数字能对上。

\echo '=== ① 孤儿行：申请/轨迹挂在不存在的订单上（应为 0）==='
SELECT 'cs_refund' AS tbl, count(*) FROM cs_refund r
LEFT JOIN cs_order o ON o.order_no = r.order_no WHERE o.order_no IS NULL
UNION ALL
SELECT 'cs_after_sale_request', count(*) FROM cs_after_sale_request a
LEFT JOIN cs_order o ON o.order_no = a.order_no WHERE o.order_no IS NULL
UNION ALL
SELECT 'cs_invoice_request', count(*) FROM cs_invoice_request i
LEFT JOIN cs_order o ON o.order_no = i.order_no WHERE o.order_no IS NULL
UNION ALL
SELECT 'cs_logistics_trace', count(*) FROM cs_logistics_trace t
LEFT JOIN cs_order o ON o.order_no = t.order_no WHERE o.order_no IS NULL;

\echo '=== ② 人工决定态缺审批位（应为 0）==='
SELECT 'cs_refund' AS tbl, count(*) FROM cs_refund
WHERE status IN ('APPROVED','REJECTED') AND (approver IS NULL OR approve_time IS NULL)
UNION ALL
SELECT 'cs_after_sale_request', count(*) FROM cs_after_sale_request
WHERE status IN ('APPROVED','REJECTED') AND (approver IS NULL OR approve_time IS NULL)
UNION ALL
SELECT 'cs_invoice_request', count(*) FROM cs_invoice_request
WHERE status = 'REJECTED' AND (approver IS NULL OR approve_time IS NULL);

\echo '=== ③ 待审态却带着审批位或审批意见（应为 0）==='
SELECT 'cs_refund' AS tbl, count(*) FROM cs_refund
WHERE status = 'APPLYING' AND (approver IS NOT NULL OR approve_time IS NOT NULL OR approve_note IS NOT NULL)
UNION ALL
SELECT 'cs_after_sale_request', count(*) FROM cs_after_sale_request
WHERE status = 'PENDING_REVIEW' AND (approver IS NOT NULL OR approve_time IS NOT NULL OR approve_note IS NOT NULL)
UNION ALL
SELECT 'cs_invoice_request', count(*) FROM cs_invoice_request
WHERE status = 'PENDING_REVIEW' AND (approver IS NOT NULL OR approve_time IS NOT NULL OR approve_note IS NOT NULL);

\echo '=== ④ 外键约束是否都在（应为 4）==='
SELECT conname, pg_get_constraintdef(oid) AS definition
FROM pg_constraint
WHERE contype = 'f'
  AND conrelid IN ('cs_refund'::regclass, 'cs_after_sale_request'::regclass,
                   'cs_invoice_request'::regclass, 'cs_logistics_trace'::regclass)
ORDER BY conname;
