-- V134: 资产板块全生命周期自动化规则（长租工程套装 + 库房短租物资统一巡检 & 月度自动折旧）

INSERT IGNORE INTO yc_rent_automation_rule
    (rule_key, rule_name, category, schedule_desc, enabled, lead_days, threshold_amount, target_role, description)
VALUES
    ('monthly_auto_depreciation', '资产月度自动折旧与账面净值通报', '定时扫描', '每月1日 06:00', 1, 0, NULL, '财务',
     '每月1日自动按直线法计提在役租赁设备经营账折旧、更新资产净值并生成折旧凭证，随后向企微推送月度折旧与净值汇总'),
    ('asset_health_and_inv_scan', '长租资产与库房短租每日健康巡检', '定时扫描', '每天 08:22', 1, 30, 30.00, '业务',
     '统一巡检：①长租设备闲置超阈值天数预警 ②长租合同临期(留购/续租/收回)预警 ③库房短租合同到期/即将归还/逾期未还/待维修全量扫描，并自动派发待办与推送企微');
