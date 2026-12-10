-- ★ 站 32 阶段三补：长期记忆分类标签
--
-- 为什么加：相关性召回对【身份类】记忆是失灵的 ——
-- 「我叫张三」在问「今天天气」时与问题没有任何共同 gram ⇒ 召不回来
-- ⇒ 模型那一轮不知道用户是谁。
-- ⇒ 给记忆打三类标签，IDENTITY 类无条件注入。
--
-- ⚠️ category 为 NULL 时，Java 侧按 LongTermMemoryItem#classify 的规则兜底
--    ⇒ 【老数据不回填也能用】；这里仍然回填，让数据本身是干净的。

ALTER TABLE cs_long_term_memory ADD COLUMN IF NOT EXISTS category VARCHAR(16);

-- 回填：命中身份标记词的判为 IDENTITY
UPDATE cs_long_term_memory SET category = 'IDENTITY'
WHERE content LIKE '%我叫%'
   OR content LIKE '%我的名字%'
   OR content LIKE '%名字叫%'
   OR content LIKE '%我的姓名%'
   OR content LIKE '%我的工号%'
   OR content LIKE '%我的账号%'
   OR content LIKE '%我的帐号%'
   OR content LIKE '%我的手机号%'
   OR content LIKE '%我的邮箱%'
   OR content LIKE '%我的地址%'
   OR content LIKE '%我的住址%'
   OR content LIKE '%我的收货地址%'
   OR content LIKE '%我的生日%'
   OR content LIKE '%我的年龄%'
   OR content LIKE '%我的职位%'
   OR content LIKE '%我的公司%'
   OR content LIKE '%我的身份证%'
   OR content LIKE '%我的抬头%'
   OR content LIKE '%我的发票抬头%'
   OR content LIKE '%我的电话%'
   OR content LIKE '%我的会员%'
   OR content LIKE '%我的昵称%'
   OR content LIKE '%我是会员%'
   OR content LIKE '%我是vip%'
   OR content LIKE '%我是学生%'
   OR content LIKE '%我是老师%'
   OR content LIKE '%我是医生%'
   OR content LIKE '%我是程序员%'
   OR content LIKE '%我是工程师%'
   OR content LIKE '%我是设计师%'
   OR content LIKE '%我是运营%'
   OR content LIKE '%我是客服%';

-- 其余按规则兜底为 PREFERENCE（约束类由裁决器判，老数据没有这个信息）
UPDATE cs_long_term_memory SET category = 'PREFERENCE' WHERE category IS NULL;

CREATE INDEX IF NOT EXISTS idx_ltm_user_category
    ON cs_long_term_memory (user_id, category, invalid_at, create_time, id);
