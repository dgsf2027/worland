package top.aole.rent.modules.workbench.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * 工作台资金水位线预测 & 数据体检清理 DTO（Phase 3）。
 */
public final class WorkbenchWaterlineDtos {

    private WorkbenchWaterlineDtos() {
    }

    @Data
    public static class CashBalanceRequest {
        /** 当前银行可用余额（元，>=0） */
        private BigDecimal balance;
        private String remark;
    }

    @Data
    public static class WaterlinePoint {
        private String month;
        private BigDecimal plannedInflow;
        private BigDecimal plannedOutflow;
        private BigDecimal netFlow;
        private BigDecimal endingBalance;
        /** 若期末余额 < 0，则为当月资金缺口正值；否则 0 */
        private BigDecimal shortfall;
    }

    @Data
    public static class CashWaterline {
        private boolean costVisible;
        private LocalDate asOf;
        private int months;
        /** 系统已保存的银行可用余额 */
        private BigDecimal savedCashBalance;
        /** 本次测算使用的期初可用余额（支持前端临时试算覆盖） */
        private BigDecimal openingCashBalance;
        /** 历史已逾期但尚未收回的租金（单独提示，不混入未来月） */
        private BigDecimal overdueReceivable;
        /** 已逾期但尚未支付的供应商应付（会直接扣减首月可用资金） */
        private BigDecimal overduePayable;
        /** 未来 30 天内到期应付笔数与金额 */
        private int duePayable30dCount;
        private BigDecimal duePayable30dAmount;
        /** 窗口内累计计划收款 / 付款 / 净流 */
        private BigDecimal totalInflow;
        private BigDecimal totalOutflow;
        private BigDecimal totalNetFlow;
        /** 窗口内最低可用余额及其月份 */
        private BigDecimal minBalance;
        private String minBalanceMonth;
        /** 首次资金见底（余额 < 0）的月份；无缺口为 null */
        private String firstShortfallMonth;
        /** 最大资金缺口（需补充流动资金额，>=0） */
        private BigDecimal maxShortfall;
        private List<WaterlinePoint> points = new ArrayList<>();
    }

    @Data
    public static class HealthItem {
        private String key;
        private String label;
        private int count;
        /** ok / warn / critical */
        private String level;
        private String suggestion;
        private String link;
    }

    @Data
    public static class DataHealth {
        private int staleTaskCount;
        private int realOverdueBillCount;
        private BigDecimal realOverdueBillAmount;
        private int pendingInvoiceCount;
        private int overdueInvoiceCount;
        private int unlinkedPurchaseContractCount;
        private int unlinkedPurchaseInCount;
        private boolean healthy;
        private List<HealthItem> items = new ArrayList<>();
    }

    @Data
    public static class CleanupResult {
        private int cleanedCount;
        private List<String> details = new ArrayList<>();
    }

    /** 今日一站式工作台行动卡（财务与经营每日 5 张高频直达卡 · P1） */
    @Data
    public static class ActionCards {
        /** 1. 待核销银行流水 */
        private int pendingBankTotal;
        private int pendingBankIn;
        private int pendingBankOut;
        /** 2. 待开 3% 销项发票 */
        private int pendingInvoiceCount;
        private int overdueInvoiceCount;
        private BigDecimal pendingInvoiceAmount = BigDecimal.ZERO;
        /** 3. 近 7 天到期采购应付 & 已付未收 13% 进项票缺口 */
        private int upcomingPayableCount;
        private BigDecimal upcomingPayableAmount = BigDecimal.ZERO;
        private BigDecimal paidNotInvoicedAmount = BigDecimal.ZERO;
        /** 4. 当月运营费与关联分摊 */
        private int expenseDraftCount;
        private BigDecimal expensePeriodTotal = BigDecimal.ZERO;
        private BigDecimal relatedPartyBalance = BigDecimal.ZERO;
        /** 5. 待配采购合同项目 & 长短租资产提醒 */
        private int projectsNeedingPc;
        private int assetAlertCount;
    }

    /** 自测演练数据清场预览（严格只扫描【自测演练】/DEMO 隔离数据，绝不触碰真实档案 · P3） */
    @Data
    public static class DemoCleanupPreview {
        private int totalCount;
        private int customerCount;
        private int supplierCount;
        private int contractCount;
        private int purchaseContractCount;
        private int projectCount;
        private int assetCount;
        private int rentBillCount;
        private int bankStatementCount;
        private int voucherCount;
        private List<String> sampleItems = new ArrayList<>();
        private String safetyNote;
    }

    @Data
    public static class DemoCleanupExecuteRequest {
        private String confirmText;
    }

    @Data
    public static class DemoCleanupResult {
        private int totalCleaned;
        private List<String> details = new ArrayList<>();
    }
}
