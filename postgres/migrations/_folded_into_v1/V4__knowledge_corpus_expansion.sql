-- ★ 站 21：知识库语料扩容（4 条 → 24 条）+ 评测集配套
--
-- 【为什么扩】站 19 的召回阈值（0.6 / 相对 0.10）是在【4 条政策】上量出来的，
-- 那 4 条同属售后域、彼此语义极近 ⇒ 跨政策的相似度基线就有 0.67，
-- 绝对阈值根本分不开「答案」与「主题相邻」。语料一换，阈值必须重量，
-- 而重量需要【评测集】（问句 → 应命中的 doc_id）。
--
-- 【为什么刻意放互相容易混淆的规则】
--   多个规则共用同一个时间窗（7 天 / 15 天 / 3 个工作日 / 24 小时…），
--   分布在不同分类与不同来源文件里 ⇒ 只按语义粗召回，很容易召回「相邻但不对」的那一条。
--   没有这种混淆，评测集测不出东西 —— 检索好不好是量出来的，不是看出来的。
--
-- 【幂等】本迁移可重复执行（doc_id 上有唯一约束 ⇒ upsert）。

-- ① 站 19 的两条旧 doc_id 改名了（口径更准），删掉旧行避免召回时出现两份
DELETE FROM cs_knowledge WHERE doc_id IN ('kb-shipping-insurance', 'kb-exchange');

-- ② 语料本体
INSERT INTO cs_knowledge (doc_id, title, content, source, category)
VALUES ('kb-refund-arrival', '退款到账时间',
        '退款审核通过后，款项将在 3 个工作日内原路返回至原支付账户。银行卡到账时间可能再延迟 1-2 个工作日。',
        'after-sales-policy.md', '退款'),
       ('kb-refund-partial', '部分退款规则',
        '订单实付金额的 50% 以内可申请部分退款，审核通过后 24 小时内原路退回。超过 50% 的部分退款需要人工客服复核。',
        'after-sales-policy.md', '退款'),
       ('kb-refund-account-change', '退款账户变更',
        '退款只能原路退回原支付账户。需要更换收款账户的，须先提交账户变更申请，变更生效后 5 个工作日内重新发起退款。',
        'after-sales-policy.md', '退款'),
       ('kb-refund-overdue', '退款超时申诉',
        '退款发起后超过 15 个工作日仍未到账，可凭退款单号发起「退款超时」工单，平台在 3 个工作日内答复处理方案。',
        'after-sales-policy.md', '退款'),
       ('kb-refund-frozen', '退款失败与重试',
        '因银行卡冻结或风控拦截导致退款失败的，资金先退回平台账户，用户可在 7 个工作日内重新发起退款。',
        'after-sales-policy.md', '退款'),
       ('kb-return-window', '无理由退货时限',
        '商品签收后 7 天内且不影响二次销售，可申请无理由退货。定制类商品不支持无理由退货。',
        'after-sales-policy.md', '退货'),
       ('kb-return-quality', '质量问题退货',
        '质量问题退货不受 7 天时限限制，凭商品照片与质检单即可申请，退货运费由平台承担。',
        'after-sales-policy.md', '退货'),
       ('kb-return-refuse', '拒收退货',
        '快递已送达但用户拒收的，可直接申请退货退款，无需满足 7 天时限，也无需退回商品。',
        'after-sales-policy.md', '退货'),
       ('kb-return-amount', '退货退款金额',
        '退货退款金额按订单实付金额计算，不含优惠券与运费。运费险覆盖的运费优先由保险承担，不再重复退还。',
        'after-sales-policy.md', '退货'),
       ('kb-logistics-insurance', '运费险规则',
        '订单包含运费险时，退货运费由平台承担。已投保但未使用的运费险，在订单完成后 7 天内可申请退款。',
        'after-sales-policy.md', '物流'),
       ('kb-logistics-shipping', '发货时效',
        '现货商品在支付后 48 小时内发出，预售商品按商品详情页标注的发货时间发出。遇大促活动以活动公告为准。',
        'after-sales-policy.md', '物流'),
       ('kb-logistics-delayed', '物流停滞与催发货',
        '物流轨迹超过 5 天未更新且状态仍为「运输中」的，可提交「催发货」申请，平台在 24 小时内联系承运商核实。',
        'after-sales-policy.md', '物流'),
       ('kb-logistics-pickup', '门店自提保留期',
        '门店自提订单在到货通知后保留 7 天，超期未取的自动取消订单并原路退款。',
        'after-sales-policy.md', '物流'),
       ('kb-logistics-remote', '偏远地区时效',
        '新疆、西藏、内蒙古部分偏远地区的发货时效顺延 2 个工作日；遇不可抗力因素不计入时效考核。',
        'after-sales-policy.md', '物流'),
       ('kb-exchange-quality', '质量问题换货',
        '商品存在质量问题的，签收后 15 天内可申请换货。换出商品需为同型号同规格，运费由平台承担。',
        'after-sales-policy.md', '换货'),
       ('kb-exchange-freight', '非质量问题换货',
        '非质量问题的换货运费由用户承担。同一订单在 30 天内最多换货 2 次，超出后只支持退货退款。',
        'after-sales-policy.md', '换货'),
       ('kb-exchange-stock', '换货缺货处理',
        '同型号缺货时可换同价同级别商品，差价多退少补；不接受跨价位换货，也不接受改变商品规格的换货。',
        'after-sales-policy.md', '换货'),
       ('kb-invoice-timing', '发票开具时间',
        '电子发票在订单完成后 24 小时内开具。抬头开错的可在「我的订单」里作废重开，作废次数不限但需说明原因。',
        'billing-policy.md', '发票'),
       ('kb-invoice-company', '企业抬头发票',
        '企业抬头的发票需提供纳税人识别号；个人抬头的订单退款后不提供红字发票，由平台开具退款凭证替代。',
        'billing-policy.md', '发票'),
       ('kb-price-protection', '价保规则',
        '价保在商品签收后 15 天内有效，且需降价幅度超过 10% 才补差。参与限时秒杀、预售清仓的商品不参与价保。',
        'promotion-policy.md', '价保'),
       ('kb-coupon-refund', '优惠券订单退款',
        '使用优惠券的订单退款时优惠券不予返还；订单实付金额为 0（全额优惠券抵扣）的订单不予退款，直接取消订单。',
        'promotion-policy.md', '优惠券'),
       ('kb-coupon-stack', '优惠券叠加规则',
        '同一订单最多使用 2 张优惠券，且仅限一张平台券与一张店铺券；不可与满减活动同时使用。',
        'promotion-policy.md', '优惠券'),
       ('kb-account-order-status', '退款后订单状态',
        '退款成功后订单状态在 24 小时内同步为「已退款」。该期间重复提交退款申请会被幂等拦截，不会重复打款。',
        'account-policy.md', '账号'),
       ('kb-policy-scope', '政策适用范围',
        '本政策仅适用于平台自营商品；第三方店铺商品按店铺公示的售后规则执行，平台不代为担保。',
        'account-policy.md', '账号')
ON CONFLICT (doc_id) DO UPDATE SET
    title = EXCLUDED.title,
    content = EXCLUDED.content,
    source = EXCLUDED.source,
    category = EXCLUDED.category,
    update_time = now();
