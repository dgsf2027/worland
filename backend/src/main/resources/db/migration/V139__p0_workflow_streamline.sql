-- =====================================================================
-- V139: 节奏 A（P0 流程砍冗余 + 财务平账 + 已投产待签章状态）
-- 1. 采购合同补充 asset_voucher_id（验收自动生成 借1601固定资产 / 贷2202应付账款 凭证，防重复过账）
-- 2. 租赁合同补充 pending_sign（已投产待签章：正常挂应收与提折旧，暂缓逾期违约告警与罚息）
-- 3. 将当前已投产但书面合同尚未签章的云山快仓两份正式合同标为 pending_sign=1，未收账单置为待收
-- =====================================================================

ALTER TABLE yc_rent_purchase_contract
    ADD COLUMN asset_voucher_id BIGINT DEFAULT NULL COMMENT '验收固定资产入账凭证ID(借1601/贷2202)' AFTER audit_pass_date;

ALTER TABLE yc_rent_contract
    ADD COLUMN pending_sign TINYINT(1) NOT NULL DEFAULT 0 COMMENT '已投产待签章(1=暂缓逾期违约告警与罚息,0=正常履约)' AFTER status;

-- 同步云山快仓两份实际已投产、书面合同待签章的现状（不改动任何已实收单据）
UPDATE yc_rent_contract
SET pending_sign = 1
WHERE is_deleted = 0
  AND no IN ('YAOSHI-货架租赁-2026001', 'YAOSHI-播种墙租赁-2026001');

UPDATE yc_rent_rent_bill
SET status = '待收',
    remark = '实际已投产，待书面合同签章后补缴，暂免罚息'
WHERE is_deleted = 0
  AND status = '逾期'
  AND received_amount = 0
  AND contract_id IN (
      SELECT id FROM yc_rent_contract
      WHERE is_deleted = 0 AND pending_sign = 1
  );
