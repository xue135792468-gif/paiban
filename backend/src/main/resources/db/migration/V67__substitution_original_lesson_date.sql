-- 不可变的原始授课实例日期（连续代课、连续调课及先调再代均继承该日期）。
-- 旧格式历史行（lesson_date 为空）保持 NULL；有歧义的多跳历史行不做猜测，由上线前预检 SQL 核查。
ALTER TABLE substitution ADD COLUMN original_lesson_date DATE NULL;

-- 仅对 100% 无歧义的历史新格式行回填：
-- 1) 未移位代课（new_period_id 为空）：原始授课日即 lesson_date；
UPDATE substitution
SET original_lesson_date = lesson_date
WHERE lesson_date IS NOT NULL
  AND type = 'COVER'
  AND new_period_id IS NULL;

-- 2) 首跳调课（同条目不存在已作废行落在其 lesson_date 上）：原始授课日即 lesson_date。
UPDATE substitution s
SET original_lesson_date = s.lesson_date
WHERE s.lesson_date IS NOT NULL
  AND s.type = 'SWAP'
  AND NOT EXISTS (
    SELECT 1 FROM substitution prev
    WHERE prev.entry_id = s.entry_id
      AND prev.id <> s.id
      AND prev.status = 'CANCELLED'
      AND (prev.target_lesson_date = s.lesson_date
           OR (prev.target_lesson_date IS NULL AND prev.lesson_date = s.lesson_date))
  );
