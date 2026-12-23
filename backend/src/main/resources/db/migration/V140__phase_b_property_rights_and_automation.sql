-- =====================================================================
-- V140: 节奏 B（物权风控四件套 + 项目抽屉一页办结 + 合并打款FIFO拆单预收 + 折旧一键补提）
-- 1. yc_rent_project 增加「物权风控四件套」字段：
--    ① 正式签章《设备租赁合同》原件（signed_contract_verified / signed_contract_date）
--    ② 《设备交付验收合格确认书》+ 现场铭牌实拍（delivery_nameplate_verified）
--    ③ 中登网动产融资统一登记编号及有效期（zhongdeng_reg_no / reg_date / expire_date）
--    ④ 设备财产保险单号、保额、第一受益人及到期日（insurance_policy_no / amount / beneficiary / expire_date）
-- 2. 新增每日自动巡检规则 property_rights_and_insurance_scan（物权四件套缺失 + 保单/中登网到期前30天预警）
-- =====================================================================

ALTER TABLE yc_rent_project
    ADD COLUMN signed_contract_verified TINYINT(1) NOT NULL DEFAULT 0 COMMENT '物权①:正式签章设备租赁合同原件已归档(1=是,0=否)' AFTER remark,
    ADD COLUMN signed_contract_date DATE DEFAULT NULL COMMENT '物权①:书面合同正式签章日期' AFTER signed_contract_verified,
    ADD COLUMN delivery_nameplate_verified TINYINT(1) NOT NULL DEFAULT 0 COMMENT '物权②:交付验收合格确认书+现场铭牌实拍已归档(1=是,0=否)' AFTER signed_contract_date,
    ADD COLUMN zhongdeng_reg_no VARCHAR(64) DEFAULT NULL COMMENT '物权③:中登网动产融资统一登记编号' AFTER delivery_nameplate_verified,
    ADD COLUMN zhongdeng_reg_date DATE DEFAULT NULL COMMENT '物权③:中登网登记日期' AFTER zhongdeng_reg_no,
    ADD COLUMN zhongdeng_expire_date DATE DEFAULT NULL COMMENT '物权③:中登网登记到期日' AFTER zhongdeng_reg_date,
    ADD COLUMN insurance_policy_no VARCHAR(64) DEFAULT NULL COMMENT '物权④:设备财产保险单号' AFTER zhongdeng_expire_date,
    ADD COLUMN insurance_amount DECIMAL(14,2) DEFAULT NULL COMMENT '物权④:设备财产保险保额(元)' AFTER insurance_policy_no,
    ADD COLUMN insurance_beneficiary VARCHAR(128) DEFAULT NULL COMMENT '物权④:保单第一受益人(应为广州市曜石智能科技有限公司)' AFTER insurance_amount,
    ADD COLUMN insurance_expire_date DATE DEFAULT NULL COMMENT '物权④:财产保险到期日(到期前30天自动续保提醒)' AFTER insurance_beneficiary;

INSERT IGNORE INTO yc_rent_automation_rule
    (rule_key, rule_name, category, schedule_desc, enabled, lead_days, threshold_amount, target_role, description)
VALUES
    ('property_rights_and_insurance_scan', '物权风控四件套与设备保单到期巡检', '风控预警', '每日 08:28', 1, 30, NULL, '老板',
     '每日巡检在管项目的物权四件套(签章合同/交付铭牌/中登网登记/设备财产险第一受益人)完备度，对保单与中登网到期前30天自动派单并推送企微预警');
