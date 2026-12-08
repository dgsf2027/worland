-- V135: P2 月结自动汇报闭环（每月2日自动推月报简报 + 每月5日自动推分红确认提醒）

INSERT IGNORE INTO yc_rent_automation_rule
    (rule_key, rule_name, category, schedule_desc, enabled, lead_days, threshold_amount, target_role, description)
VALUES
    ('monthly_report_auto_push', '月度经营报表自动汇总与企微简报', '推送简报', '每月2日 09:00', 1, 0, NULL, '老板',
     '每月2日自动汇总上月营收回款、经营净利润、税会差异与期末家底，生成简报并附直达链接推送至企微'),
    ('monthly_distribution_auto_push', '月度分红测算与 GP/LP 确认提醒', '推送简报', '每月5日 09:15', 1, 0, NULL, '老板',
     '每月5日自动检查上月可分配利润、管理费及50%现金/50%滚存分红方案，附直达链接推送至企微确认');
