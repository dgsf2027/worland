-- =========================================================================
-- V133: 运营服务费、人员报销与关联公司分摊台账（双账隔离 + 免票免合同 + 关联往来）
-- =========================================================================

CREATE TABLE IF NOT EXISTS yc_rent_operating_expense (
    id              BIGINT AUTO_INCREMENT PRIMARY KEY,
    expense_no      VARCHAR(48)    NOT NULL COMMENT '费用单号(如 FY-202611-0001)',
    category        VARCHAR(32)    NOT NULL COMMENT '财务代理记账费/IT技术咨询费/律师费/人员报销/其他运营费',
    account_code    VARCHAR(16)    NOT NULL COMMENT '会计科目编码 6602.01~6602.99',
    bear_mode       VARCHAR(24)    NOT NULL DEFAULT 'RELATED_ALLOC' COMMENT 'RELATED_ALLOC=关联公司分摊(无票免税账)/COMPANY_PAID=本司对公实付(双账)',
    source_party    VARCHAR(128)   NOT NULL DEFAULT '老板关联公司' COMMENT '分摊来源关联公司/收款方/报销人',
    period          VARCHAR(16)    NOT NULL COMMENT '归属账期 YYYY-MM',
    biz_date        DATE           NOT NULL COMMENT '发生/入账日期',
    amount          DECIMAL(18,2)  NOT NULL COMMENT '费用金额',
    settled_amount  DECIMAL(18,2)  NOT NULL DEFAULT 0.00 COMMENT '已清账/抵扣/实付金额',
    project_id      BIGINT         NULL COMMENT '可选关联租赁项目ID(NULL=公司公共运营费)',
    has_invoice     TINYINT        NOT NULL DEFAULT 0 COMMENT '是否有发票(关联分摊默认0且免检)',
    invoice_no      VARCHAR(64)    NULL COMMENT '发票号(选填)',
    alloc_basis     VARCHAR(255)   NULL COMMENT '分摊依据或报销事由说明',
    proof_file_id   BIGINT         NULL COMMENT '可选确认截图/附件ID',
    status          VARCHAR(16)    NOT NULL DEFAULT '草稿' COMMENT '草稿/已入账/已结清/已作废',
    ops_voucher_id  BIGINT         NULL COMMENT '经营账(ops)凭证ID',
    tax_voucher_id  BIGINT         NULL COMMENT '税务账(tax)凭证ID(关联分摊恒为NULL)',
    template_id     BIGINT         NULL COMMENT '来源月度分摊模板ID',
    operator_name   VARCHAR(64)    NULL COMMENT '经办人',
    remark          VARCHAR(512)   NULL COMMENT '备注',
    create_time     DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time     DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    is_deleted      TINYINT        NOT NULL DEFAULT 0,
    UNIQUE KEY uk_op_expense_no (expense_no),
    INDEX idx_op_expense_period_status (period, status),
    INDEX idx_op_expense_mode_party (bear_mode, source_party)
) COMMENT='运营服务费、人员报销与关联公司分摊单(V133)';

CREATE TABLE IF NOT EXISTS yc_rent_expense_template (
    id                    BIGINT AUTO_INCREMENT PRIMARY KEY,
    name                  VARCHAR(64)   NOT NULL COMMENT '模板名称',
    category              VARCHAR(32)   NOT NULL COMMENT '费用分类',
    bear_mode             VARCHAR(24)   NOT NULL DEFAULT 'RELATED_ALLOC' COMMENT 'RELATED_ALLOC/COMPANY_PAID',
    source_party          VARCHAR(128)  NOT NULL DEFAULT '老板关联公司' COMMENT '默认分摊关联公司',
    default_amount        DECIMAL(18,2) NOT NULL DEFAULT 0.00 COMMENT '月度默认分摊参考额',
    alloc_basis           VARCHAR(255)  NULL COMMENT '默认分摊依据说明',
    day_of_month          INT           NOT NULL DEFAULT 25 COMMENT '每月自动出草稿日',
    include_in_waterline  TINYINT       NOT NULL DEFAULT 0 COMMENT '是否计入未来资金水位线流出预测(挂账分摊默认0)',
    enabled               TINYINT       NOT NULL DEFAULT 1 COMMENT '是否启用',
    create_time           DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time           DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    is_deleted            TINYINT       NOT NULL DEFAULT 0
) COMMENT='月度运营费用与关联分摊预设模板(V133)';

CREATE TABLE IF NOT EXISTS yc_rent_related_settlement (
    id              BIGINT AUTO_INCREMENT PRIMARY KEY,
    settlement_no   VARCHAR(48)   NOT NULL COMMENT '清账单号(如 JS-202611-0001)',
    source_party    VARCHAR(128)  NOT NULL COMMENT '关联公司名称',
    settle_date     DATE          NOT NULL COMMENT '清账/抵扣日期',
    amount          DECIMAL(18,2) NOT NULL COMMENT '本次清账/抵扣金额',
    settle_method   VARCHAR(32)   NOT NULL DEFAULT '股东分红抵扣' COMMENT '对公划转/股东分红抵扣/内部往来冲抵',
    ops_voucher_id  BIGINT        NULL COMMENT '经营账(ops)冲平凭证ID',
    operator_name   VARCHAR(64)   NULL COMMENT '经办人',
    remark          VARCHAR(512)  NULL COMMENT '备注',
    create_time     DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
    is_deleted      TINYINT       NOT NULL DEFAULT 0,
    UNIQUE KEY uk_related_settlement_no (settlement_no),
    INDEX idx_related_settlement_party (source_party, settle_date)
) COMMENT='关联公司分摊往来清账与抵扣记录(V133)';

-- 预置 4 类曜石项目公司月度关联分摊模板（默认免票免合同、仅入经营账、暂不扣资金水位）
INSERT INTO yc_rent_expense_template
    (name, category, bear_mode, source_party, default_amount, alloc_basis, day_of_month, include_in_waterline, enabled)
VALUES
    ('财务代理记账费（关联分摊）', '财务代理记账费', 'RELATED_ALLOC', '老板关联公司', 0.00, '由关联公司统一代付财务代理记账费，月末按项目公司口径分摊入经营账', 25, 0, 1),
    ('IT 技术咨询费（关联分摊）', 'IT技术咨询费', 'RELATED_ALLOC', '老板关联公司', 0.00, '由关联公司统一承担 IT 系统/咨询成本，按约定分摊入经营账', 25, 0, 1),
    ('律师与法务费（关联分摊）', '律师费', 'RELATED_ALLOC', '老板关联公司', 0.00, '由关联公司统一承担常年法律顾问/法务审核费，按约定分摊入经营账', 25, 0, 1),
    ('人员差旅与报销（关联分摊）', '人员报销', 'RELATED_ALLOC', '老板关联公司', 0.00, '由关联公司代垫人员差旅、交通与日常报销，月末汇总分摊入经营账', 25, 0, 1);

-- 新增第 11 条自动化规则：月度关联分摊草稿自动生成与核对提醒
INSERT IGNORE INTO yc_rent_automation_rule
    (rule_key, rule_name, category, schedule_desc, enabled, lead_days, threshold_amount, target_role, description)
VALUES
    ('monthly_expense_alloc_draft', '月度关联分摊与运营费自动生单', '定时扫描', '每月25日 09:05', 1, 0, NULL, '财务',
     '按预设模板自动生成当月财务代理/IT/律师/人员报销分摊草稿并推送企微核对（免票免合同、仅入经营账不染税账）');
