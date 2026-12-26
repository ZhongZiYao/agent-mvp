-- ★ 站 114（批次 C 重做）：<b>技能（Skill）= 写给模型看的办事手册</b>。
--
-- ★ 一句话说清这个功能：
--   每轮进上下文的是「技能清单」（名称 + 适用场景），
--   模型的正文（Markdown 手册）要等它【主动调用 load_skill】才进上下文，
--   而手册里勾选的工具在加载之前【不出现】在给模型的工具列表里（加载后才解锁）。
--
-- ★ 字段说明：
--   skill_code   技能标识（小写字母开头 + 字母数字下划线）；★ 创建后不可改
--   name         技能名称（给人看）
--   description  适用场景（★ 模型靠它判断什么时候该加载，所以不能为空）
--   content      技能正文（Markdown 手册；只在模型主动加载时进上下文）
--   tool_ids     加载后解锁的工具（jsonb 数组；★ 这些工具在加载前不暴露给模型）
--   sort_order   排序（清单里的顺序）
--   enabled      状态（停用的技能不进清单）
--
-- ★ 这张表【没有 user_id】：技能是全局资产，不属于任何用户
--   ⇒ 必须进 UserScopeLineHandler 的忽略名单。
CREATE TABLE IF NOT EXISTS cs_skill (
    skill_code   VARCHAR(64)  PRIMARY KEY,
    name         VARCHAR(64)  NOT NULL,
    description  VARCHAR(512) NOT NULL,
    content      TEXT         NOT NULL DEFAULT '',
    tool_ids     JSONB        NOT NULL DEFAULT '[]'::jsonb,
    sort_order   INT          NOT NULL DEFAULT 0,
    enabled      SMALLINT     NOT NULL DEFAULT 1,
    updated_by   VARCHAR(64),
    update_time  TIMESTAMP    NOT NULL DEFAULT now()
);

COMMENT ON TABLE  cs_skill IS '技能手册（站 114）：清单每轮给模型，正文按需加载，工具加载后解锁';
COMMENT ON COLUMN cs_skill.skill_code  IS '技能标识（如 leave_apply）；创建后不可改';
COMMENT ON COLUMN cs_skill.description IS '适用场景（模型靠它判断何时该加载 ⇒ 必填）';
COMMENT ON COLUMN cs_skill.content     IS '技能正文（Markdown）；★ 只在模型主动加载时才进上下文';
COMMENT ON COLUMN cs_skill.tool_ids    IS '加载后解锁的工具（jsonb 数组）；加载前不暴露给模型';

-- ★ 种一个示例技能（用我们自己的退款流程做例子）
INSERT INTO cs_skill (skill_code, name, description, content, tool_ids, sort_order, enabled) VALUES
    ('refund_flow', '退款处理',
     '员工要处理退款申请、查退款条件、提交或催退款时，按本手册办事',
     E'## 什么时候用\n\n员工说「我要退款」「帮我催个退款」时按本手册办。\n\n## 办事步骤\n\n1. 先问清退款类型、起止日期、事由，缺一项就追问，不要替用户猜\n2. 用 check_refund_eligibility 校验资格，通过后用 submit_refund_request 提交申请，提交前会弹确认卡给用户核对
3. 提交成功后把申请单号回给用户\n\n## 注意\n\n- 审批人不同：年假报直属主管，年假报 HR\n- 用户没说明日期时不要按今天默认',
     '["query_refund_status","check_refund_eligibility","submit_refund_request","collect_refund_info"]'::jsonb,
     10, 1)
ON CONFLICT (skill_code) DO NOTHING;
