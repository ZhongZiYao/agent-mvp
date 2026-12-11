-- ★ 站 32 阶段八：去掉长期记忆的分类标签
--
-- 阶段三曾加过 category（IDENTITY / PREFERENCE / CONSTRAINT），
-- 配合「身份类无条件注入」与「相关性召回」。
-- 阶段八按「量小就用全量注入」的取舍**取消了分类与召回**（对齐 ragent），
-- ⇒ 这一列没有用途了，删掉（数据是派生物，删了可重建）。
--
-- ⚠️ 保留期清理（90 天）不受影响：cs_long_term_memory 的行本身照旧按 create_time 清理。

ALTER TABLE cs_long_term_memory DROP COLUMN IF EXISTS category;
