-- =====================================================================
-- V138: 清理因 MyBatis-Plus 全局 logic-delete-field 导致 dedupe/覆盖未能落库的
--       2026-08 / 2026-10 / 2026-12 残留重复草稿（绝不触碰任何已入账/已结清正式费用）
-- =====================================================================

UPDATE yc_rent_operating_expense
SET is_deleted = 1
WHERE is_deleted = 0
  AND status = '草稿'
  AND period IN (
      SELECT p FROM (
          SELECT DISTINCT period AS p
          FROM yc_rent_operating_expense
          WHERE is_deleted = 0
            AND status IN ('已入账', '已结清')
      ) posted_periods
  );
