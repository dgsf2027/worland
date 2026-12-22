-- =====================================================================
-- V136: 依据两份正式履约《设备租赁合同》校准系统底层规则与交割字段
-- 1. 折旧与期末优先购买残值率统一对齐 5%（播种墙36期/货架60期直线折旧期末净值 = 5%买断价，零虚亏）
-- 2. 默认押金月数校准为 0（免押金，签约仍可按需手工调整）
-- 3. 补齐品类默认原厂质保年数（播种墙 1 年 / 重型货架 5 年）、违约解约损失上限 20%、甲方收款信息
-- 4. 转让/买断单补充「二手设备销售专票号/开票日/所有权转移确认书」字段
-- =====================================================================

-- 1) 残值率 / 期末优先购买比例：统一升级为 version=2 (5%)
INSERT INTO yc_rent_rule_config (rule_key, scope_key, rule_value, value_type, version, effective_from, effective_to, remark)
SELECT 'transfer_rate', '播种墙', 0.05000000, 'rate', 2, '2026-01-01', NULL,
       '正式合同口径：播种墙期满按评估原值5%公允折旧残值优先购买（YAOSHI-播种墙租赁-2026001）'
WHERE NOT EXISTS (SELECT 1 FROM yc_rent_rule_config WHERE rule_key = 'transfer_rate' AND scope_key = '播种墙' AND version = 2);

INSERT INTO yc_rent_rule_config (rule_key, scope_key, rule_value, value_type, version, effective_from, effective_to, remark)
SELECT 'transfer_rate', '货架', 0.05000000, 'rate', 2, '2026-01-01', NULL,
       '正式合同口径：重型货架期满按评估原值5%公允折旧残值优先购买（YAOSHI-货架租赁-2026001）'
WHERE NOT EXISTS (SELECT 1 FROM yc_rent_rule_config WHERE rule_key = 'transfer_rate' AND scope_key = '货架' AND version = 2);

-- 2) 默认押金月数：升级为 version=2 (0 个月·免押金)
INSERT INTO yc_rent_rule_config (rule_key, scope_key, rule_value, value_type, version, effective_from, effective_to, remark)
SELECT 'deposit_months', '', 0.00000000, 'months', 2, '2026-01-01', NULL,
       '正式合同口径：默认免收履约保证金（0元），签约时可按需手工录入'
WHERE NOT EXISTS (SELECT 1 FROM yc_rent_rule_config WHERE rule_key = 'deposit_months' AND scope_key = '' AND version = 2);

-- 3) 品类原厂免费质保年限 & 违约解约损失上限(20%) & 甲方对公收款信息
INSERT INTO yc_rent_rule_config (rule_key, scope_key, rule_value, value_type, version, effective_from, effective_to, remark)
SELECT 'warranty_years', '播种墙', 1.00000000, 'months', 1, '2026-01-01', NULL,
       '正式合同4.3条：立体智能播种墙原厂免费质保 1 年'
WHERE NOT EXISTS (SELECT 1 FROM yc_rent_rule_config WHERE rule_key = 'warranty_years' AND scope_key = '播种墙' AND version = 1);

INSERT INTO yc_rent_rule_config (rule_key, scope_key, rule_value, value_type, version, effective_from, effective_to, remark)
SELECT 'warranty_years', '货架', 5.00000000, 'months', 1, '2026-01-01', NULL,
       '正式合同4.3条：重型货架系统原厂免费质保 5 年'
WHERE NOT EXISTS (SELECT 1 FROM yc_rent_rule_config WHERE rule_key = 'warranty_years' AND scope_key = '货架' AND version = 1);

INSERT INTO yc_rent_rule_config (rule_key, scope_key, rule_value, value_type, version, effective_from, effective_to, remark)
SELECT 'termination_loss_rate', '', 0.20000000, 'rate', 1, '2026-01-01', NULL,
       '正式合同7.1条：逾期超30日解除合同收回设备时，合理闲置及拆装损失以未履行期租金20%为限'
WHERE NOT EXISTS (SELECT 1 FROM yc_rent_rule_config WHERE rule_key = 'termination_loss_rate' AND scope_key = '' AND version = 1);

INSERT INTO yc_rent_rule_config (rule_key, scope_key, rule_json, value_type, version, effective_from, effective_to, remark)
SELECT 'lessor_bank_info', '',
       '{"companyName":"广州市曜石智能科技有限公司","creditCode":"91440114MAKL8XW0X2","address":"广州市花都区炭步镇茶塘路5号一楼A区自编107房","contact":"李伟","phone":"18122757489","bankName":"中国工商银行股份有限公司广州白云新城支行","bankAccount":"3602114109100492058"}',
       'json', 1, '2026-01-01', NULL,
       '甲方（出租方）正式主体与对公收款账户信息'
WHERE NOT EXISTS (SELECT 1 FROM yc_rent_rule_config WHERE rule_key = 'lessor_bank_info' AND scope_key = '' AND version = 1);

-- 4) 更新资产标签企业主体信息为正式甲方信息
UPDATE yc_rent_inv_company
SET company_name = '广州市曜石智能科技有限公司',
    phone        = '18122757489',
    address      = '广州市花都区炭步镇茶塘路5号一楼A区自编107房',
    notice       = '广州市曜石智能科技有限公司所有 · 租赁资产请勿擅自拆卸、抵押、转租或迁移'
WHERE id = 1;

-- 5) 到期转让/买断单补充「二手设备销售专票」与《二手设备所有权转移确认书》交割字段
ALTER TABLE yc_rent_transfer_order
    ADD COLUMN invoice_no VARCHAR(64) DEFAULT NULL COMMENT '二手设备销售专票号码' AFTER remark,
    ADD COLUMN invoice_date DATE DEFAULT NULL COMMENT '二手设备销售专票开票日' AFTER invoice_no,
    ADD COLUMN invoice_type VARCHAR(32) DEFAULT '二手设备销售专票' COMMENT '买断开票类型' AFTER invoice_date,
    ADD COLUMN confirmation_signed TINYINT NOT NULL DEFAULT 0 COMMENT '是否已签署《二手设备所有权转移确认书》(0否/1是)' AFTER invoice_type;
