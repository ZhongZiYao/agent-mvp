-- ★ 站 50 集成补正：演示账号 cs_user 种子
--
-- 各业务域的种子都以 u-demo 为用户，但 cs_user 里一直没有这一行 ⇒
-- resolve_account_issue（账户/登录类指引）对演示用户只能走「账户表里没有查到记录」那条路。
--
-- ⚠️ password_hash 是**占位串**，不是任何真实口令的散列，也不对应任何可登录账号：
--    演示账号走的是注册/登录流程写入真实行；这一行只为让账户类工具有可读的状态。

INSERT INTO cs_user (user_id, username, password_hash, nickname, status, role)
SELECT 'u-demo', 'demo', 'not-a-real-password-hash', '演示用户', 'ACTIVE', 'USER'
WHERE NOT EXISTS (SELECT 1 FROM cs_user WHERE user_id = 'u-demo');
