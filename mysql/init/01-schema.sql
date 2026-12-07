-- =============================================================================
-- agent-mvp —— 数据库初始化（mysql 容器首次启动时自动执行）
--
-- 风格参照苍穹外卖的 .devops/sql/sky.sql：每张表带中文 COMMENT、
-- DROP TABLE IF EXISTS 前置、ENGINE=InnoDB、显式 utf8mb4。
--
-- ⚠️ 字符集必须是 utf8mb4 —— utf8（MySQL 的假 utf8）只有 3 字节，
--    存不了 emoji 与部分生僻字；知识库内容里有中文，必须 utf8mb4。
--
-- 建表策略：
--   本文件负责【本地开发与演示】的建表（compose 起完就能用）。
--   生产环境的表结构变更走 Flyway，两边不重复维护。
-- =============================================================================

CREATE DATABASE IF NOT EXISTS `customer_service`
    DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE `customer_service`;

-- ── 用户账户（站 9：鉴权）────────────────────────────────────────────
-- 密码存 BCrypt 哈希，【绝不存明文】。
-- session_epoch 是「踢人」的关键：无状态 JWT 原本做不到「让某用户旧令牌失效」，
-- 加一个 epoch 版本号比对即可（JWT 里带这个 claim，验签时与库里的比对）。
DROP TABLE IF EXISTS `cs_user`;
CREATE TABLE `cs_user` (
  `id`            bigint      NOT NULL AUTO_INCREMENT COMMENT '主键',
  `user_id`       varchar(64) NOT NULL COMMENT '用户标识（对外暴露的 id，框架按它落状态槽位）',
  `username`      varchar(64) NOT NULL COMMENT '登录名（唯一）',
  `password_hash` varchar(128) NOT NULL COMMENT 'BCrypt 哈希（绝不明文）',
  `nickname`      varchar(64)          DEFAULT NULL COMMENT '昵称',
  `session_epoch` bigint      NOT NULL DEFAULT 0 COMMENT '令牌纪元：递增即让该用户所有旧 JWT 失效',
  `status`        varchar(16) NOT NULL DEFAULT 'ACTIVE' COMMENT '状态：ACTIVE/DISABLED',
  `create_time`   datetime    NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '注册时间',
  `update_time`   datetime    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_id` (`user_id`),
  UNIQUE KEY `uk_username` (`username`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT '用户账户';

-- ── 会话 ─────────────────────────────────────────────────────────────
DROP TABLE IF EXISTS `cs_session`;
CREATE TABLE `cs_session` (
  `id`          bigint      NOT NULL AUTO_INCREMENT COMMENT '主键',
  `session_id`  varchar(64) NOT NULL COMMENT '会话号（框架按 userId+sessionId 落状态槽位）',
  `user_id`     varchar(64) NOT NULL COMMENT '用户标识',
  `title`       varchar(128)         DEFAULT NULL COMMENT '会话标题（取首条用户消息的前 N 字）',
  `channel`     varchar(32) NOT NULL DEFAULT 'web' COMMENT '渠道：web/ws',
  `status`      varchar(16) NOT NULL DEFAULT 'ACTIVE' COMMENT '状态：ACTIVE/CLOSED',
  `agent_name`  varchar(64)          DEFAULT NULL COMMENT '本轮使用的 Agent 名',
  `create_time` datetime    NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `update_time` datetime    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_session_id` (`session_id`),
  -- 会话列表按「用户 + 最近活跃」查，这个复合索引是它的支撑
  KEY `idx_user_update` (`user_id`, `update_time`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT '客服会话';

-- ── 消息 ─────────────────────────────────────────────────────────────
-- ★ message_id：业务消息号，用于幂等与归属校验（与 customer_work 的 ChatMessageDO 对齐）。
-- ★ id 既是主键也是【游标】：历史翻页用 beforeId 取更早的（id < beforeId）。
DROP TABLE IF EXISTS `cs_message`;
CREATE TABLE `cs_message` (
  `id`                bigint      NOT NULL AUTO_INCREMENT COMMENT '主键（同时是历史翻页的游标）',
  `message_id`        varchar(64) NOT NULL COMMENT '业务消息号（幂等 / 归属校验）',
  `session_id`        varchar(64) NOT NULL COMMENT '会话号',
  `user_id`           varchar(64) NOT NULL COMMENT '用户标识',
  `role`              varchar(16) NOT NULL COMMENT '角色：USER/ASSISTANT',
  `content`           text        NOT NULL COMMENT '消息正文（出站已脱敏）',
  `finish_reason`     varchar(32)          DEFAULT NULL COMMENT '结束原因（框架写进消息元数据）',
  `prompt_tokens`     int                  DEFAULT NULL COMMENT '输入 token',
  `completion_tokens` int                  DEFAULT NULL COMMENT '输出 token',
  `answer_evidence`   json                 DEFAULT NULL COMMENT '随正文同次保存的答复证据（引用来源等，RAG 落地时用）',
  `create_time`       datetime    NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_message_id` (`message_id`),
  -- 游标翻页：WHERE session_id = ? AND id < ? ORDER BY id DESC LIMIT ?
  KEY `idx_session_cursor` (`session_id`, `id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT '客服消息';

-- ── 订单（工具的真实数据源）───────────────────────────────────────────
-- ⚠️ agent-mvp 的 OrderTools 之前是【假数据】（按订单号末位判断状态）。
--    这张表是它落地的目标 —— 工具改成查这张表。
DROP TABLE IF EXISTS `cs_order`;
CREATE TABLE `cs_order` (
  `id`             bigint         NOT NULL AUTO_INCREMENT COMMENT '主键',
  `order_no`       varchar(32)    NOT NULL COMMENT '订单号（形如 SO202611250001）',
  `user_id`        varchar(64)    NOT NULL COMMENT '下单用户',
  `status`         varchar(16)    NOT NULL COMMENT '状态：PENDING_PAYMENT/PAID/SHIPPED/COMPLETED/REFUNDED',
  `amount`         decimal(10, 2) NOT NULL DEFAULT 0.00 COMMENT '订单金额',
  `item_name`      varchar(128)            DEFAULT NULL COMMENT '商品名称',
  `receiver_phone` varchar(32)             DEFAULT NULL COMMENT '收货电话（出站需脱敏）',
  `receiver_name`  varchar(64)             DEFAULT NULL COMMENT '收货人',
  `shipping_no`    varchar(64)             DEFAULT NULL COMMENT '物流单号',
  `create_time`    datetime       NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '下单时间',
  `update_time`    datetime       NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_order_no` (`order_no`),
  KEY `idx_user_id` (`user_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT '订单';

-- ── 退款 ─────────────────────────────────────────────────────────────
DROP TABLE IF EXISTS `cs_refund`;
CREATE TABLE `cs_refund` (
  `id`           bigint         NOT NULL AUTO_INCREMENT COMMENT '主键',
  `refund_no`    varchar(32)    NOT NULL COMMENT '退款单号',
  `order_no`     varchar(32)    NOT NULL COMMENT '关联订单号',
  `user_id`      varchar(64)    NOT NULL COMMENT '申请用户',
  `amount`       decimal(10, 2) NOT NULL DEFAULT 0.00 COMMENT '退款金额',
  `reason`       varchar(256)            DEFAULT NULL COMMENT '退款原因',
  `status`       varchar(16)    NOT NULL DEFAULT 'APPLYING' COMMENT '状态：APPLYING/APPROVED/REJECTED/REFUNDED',
  `approver`     varchar(64)             DEFAULT NULL COMMENT '审批人',
  `approve_time` datetime                DEFAULT NULL COMMENT '审批时间',
  `create_time`  datetime       NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '申请时间',
  `update_time`  datetime       NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_refund_no` (`refund_no`),
  KEY `idx_order_no` (`order_no`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT '退款单';

-- ── 知识库（RAG）─────────────────────────────────────────────────────
DROP TABLE IF EXISTS `cs_knowledge`;
CREATE TABLE `cs_knowledge` (
  `id`          bigint      NOT NULL AUTO_INCREMENT COMMENT '主键',
  `doc_id`      varchar(64) NOT NULL COMMENT '文档 id（检索时的标识）',
  `title`       varchar(256) NOT NULL COMMENT '标题',
  `content`     longtext    NOT NULL COMMENT '正文（切块后的片段）',
  `source`      varchar(128)         DEFAULT NULL COMMENT '来源文件',
  `category`    varchar(64)          DEFAULT NULL COMMENT '分类（如 退货/退款/物流）',
  `embedding`   json                 DEFAULT NULL COMMENT '向量（1536 维，MiniMax embo-01 实测值）',
  `create_time` datetime    NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `update_time` datetime    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_doc_id` (`doc_id`),
  KEY `idx_category` (`category`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT '知识库片段';

-- ── 审计日志（治理留痕落库）──────────────────────────────────────────
-- ⚠️ 落库的是【脱敏后】的内容 —— 审计中间件在链上比脱敏更内（order 150 > 125），
--    脱敏先改写、审计后记录，所以这里落的是掩码后的手机号。
DROP TABLE IF EXISTS `cs_audit_log`;
CREATE TABLE `cs_audit_log` (
  `id`          bigint      NOT NULL AUTO_INCREMENT COMMENT '主键',
  `session_id`  varchar(64)          DEFAULT NULL COMMENT '会话号',
  `user_id`     varchar(64)          DEFAULT NULL COMMENT '用户标识',
  `action`      varchar(64) NOT NULL COMMENT '动作：TOOL_CALL/FINAL_REPLY/GUARD_REJECT',
  `detail`      text                 DEFAULT NULL COMMENT '详情（已脱敏）',
  `cost_ms`     int                  DEFAULT NULL COMMENT '耗时（毫秒）',
  `create_time` datetime    NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '记录时间',
  PRIMARY KEY (`id`),
  KEY `idx_session` (`session_id`),
  KEY `idx_action` (`action`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT '审计日志';

-- ── 演示数据 ─────────────────────────────────────────────────────────
-- ⚠️ 只在【本地开发与演示】用。生产不执行本段。
INSERT INTO `cs_order` (`order_no`, `user_id`, `status`, `amount`, `item_name`, `receiver_phone`, `receiver_name`, `shipping_no`)
VALUES ('SO202611250001', 'demo', 'SHIPPED', 128.00, '机械键盘', '13800138000', '张三', 'SF1234567890'),
       ('SO202611250002', 'demo', 'PAID', 89.50, '无线鼠标', '13800138000', '张三', NULL),
       ('SO202611250003', 'demo', 'COMPLETED', 299.00, '显示器支架', '13900139000', '李四', 'SF9876543210'),
       ('SO202611250004', 'demo', 'REFUNDED', 59.90, 'Type-C 数据线', '13800138000', '张三', NULL),
       ('SO202611250005', 'demo', 'PENDING_PAYMENT', 45.00, '鼠标垫', '13800138000', '张三', NULL);

INSERT INTO `cs_refund` (`refund_no`, `order_no`, `user_id`, `amount`, `reason`, `status`, `approver`, `approve_time`)
VALUES ('RF202611250001', 'SO202611250004', 'demo', 59.90, '七天无理由', 'REFUNDED', 'system', NOW()),
       ('RF202611250002', 'SO202611250002', 'demo', 89.50, '拍错型号', 'APPLYING', NULL, NULL);

-- ⚠️ 知识库内容必须是「模型不可能自己知道」的业务规则 ——
--    否则真机验证时分不清是「检索生效」还是「模型本来就会答」。
INSERT INTO `cs_knowledge` (`doc_id`, `title`, `content`, `source`, `category`)
VALUES ('kb-refund-arrival', '退款到账时间',
        '退款审核通过后，款项将在 3 个工作日内原路返回至原支付账户。银行卡到账时间可能再延迟 1-2 个工作日。',
        'after-sales-policy.md', '退款'),
       ('kb-return-window', '退货时限',
        '商品签收后 7 天内且不影响二次销售，可申请无理由退货。定制类商品不支持无理由退货。',
        'after-sales-policy.md', '退货'),
       ('kb-shipping-insurance', '运费险规则',
        '订单包含运费险时，退货运费由平台承担。已投保但未使用的运费险，在订单完成后 7 天内可申请退款。',
        'after-sales-policy.md', '物流'),
       ('kb-exchange', '换货条件',
        '商品存在质量问题的，签收后 15 天内可申请换货。换出商品需为同型号同规格，非质量问题换货需用户承担运费。',
        'after-sales-policy.md', '换货');
