package top.aole.rent.modules.analytics.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * 现金流驾驶舱 / 账期兑付缺口 / 回报四源 DTO 汇总(M3 Wave B · M3-05/06/09)。
 */
public class CashflowDtos {

    // ---------- M3-05 现金流驾驶舱 ----------

    @Data
    public static class Cashflow {
        private LocalDate asOf;
        /** 应收(rent_schedule 未收，已扣除部分收款)按到期分层 */
        private Bucket receivable;
        /** 应付(合并采购合同40/30/30月结未付节点 + 独立采购单待付)按到期分层 */
        private Bucket payable;
        /** 净现金流预测曲线(未来 N 月，含真实期初银行余额推演) */
        private List<MonthFlow> forecast;
        /** 兼容保留字段 */
        private Leverage leverage;
        /** 净头寸 = 应收合计 − 应付合计(粗口径) */
        private BigDecimal netPosition;
        // ---- V134 实战资金调度字段 ----
        /** 当前已校准银行可用余额 */
        private BigDecimal openingCashBalance = BigDecimal.ZERO;
        /** 未来 N 月预测最低银行余额 */
        private BigDecimal minForecastBalance = BigDecimal.ZERO;
        /** 预测最低余额所在月份 */
        private String minForecastMonth;
        /** 未来 30 天（含逾期）应回租金 */
        private BigDecimal upcoming30dInflow = BigDecimal.ZERO;
        /** 未来 30 天（含逾期）应付供应商货款 */
        private BigDecimal upcoming30dOutflow = BigDecimal.ZERO;
        /** 采购合同总本金 */
        private BigDecimal totalPurchasePrincipal = BigDecimal.ZERO;
        /** 累计已实收租金 */
        private BigDecimal totalRentCollected = BigDecimal.ZERO;
        /** 整体回本进度(%) */
        private BigDecimal principalRecoveryPct = BigDecimal.ZERO;
        /** 关联公司分摊往来余额（2241·用于分红抵扣参考） */
        private BigDecimal relatedPartyPayable = BigDecimal.ZERO;
        /** 未来 30 天（含已逾期）逐笔收付排款明细 */
        private List<ScheduleItem> upcomingItems = new java.util.ArrayList<>();
    }

    /** 未来 30 天（含逾期）出纳逐笔收付排款项（V134）。 */
    @Data
    public static class ScheduleItem {
        private String direction;       // IN=收租 / OUT=付采购款
        private LocalDate dueDate;
        private long daysToDue;
        private String counterparty;    // 客户名或供应商名
        private String docNo;           // 合同号
        private String stage;           // 期次或月结节点
        private BigDecimal amount;
        private boolean overdue;
    }

    /** 到期分层(1年内 / 1年以上 / 合计)。 */
    @Data
    public static class Bucket {
        private BigDecimal within1Year;
        private BigDecimal beyond1Year;
        private BigDecimal total;
        private int count;
    }

    @Data
    public static class MonthFlow {
        private String period;        // YYYY-MM
        private BigDecimal inflow;     // 当月预计收款(应收到期)
        private BigDecimal outflow;    // 当月预计付款(应付到期)
        private BigDecimal net;        // inflow − outflow
        private BigDecimal cumulative; // 累计净额
        private BigDecimal endingBalance; // 叠加真实期初银行余额后的月末可用余额
    }

    /** 三层杠杆资金占用(§8.4 资金结构·区别于回报四源利润)。 */
    @Data
    public static class Leverage {
        private BigDecimal ownCapital;      // 层级①自有资金(实缴出资合计)
        private BigDecimal supplierCredit;  // 层级②供应商账期(待付 payable·无息)
        private BigDecimal financing;        // 层级③融资(未启用=0)
        private BigDecimal total;
        private String note;
    }

    // ---------- M3-06 账期兑付缺口预警(P0-H) ----------

    @Data
    public static class CoverageGapReport {
        private LocalDate asOf;
        private int tMinusDays;              // 提前预警天数
        private BigDecimal usableReserve;    // 可动用留存(=累计留存 − 留存下限)
        private boolean hasRedAlert;         // 是否存在红灯缺口
        private int redCount;
        private List<GapItem> items;
    }

    @Data
    public static class GapItem {
        private Long payableId;
        private Long purchaseInId;
        private String counterparty;        // 供应商名称
        private String contractNo;          // 采购合同号
        private String stage;               // 首付/验收/尾款/月结节点
        private LocalDate dueDate;
        private long daysToDue;
        private BigDecimal payableAmount;    // 本笔应付到期
        private BigDecimal cumInflow;        // 到期日前累计可用回款
        private BigDecimal cumOutflow;       // 到期日前累计应付(含本笔)
        private BigDecimal projectedCash;    // 可动留存 + 累计回款 − 累计应付
        private BigDecimal gap;              // <0 = 缺口(projectedCash 为负值)
        private boolean red;                // projectedCash < 0 → 红灯
        private String arbiter;             // 裁决人
        private List<String> fundingSources;// 补款来源建议
    }

    // ---------- M3-09 回报四源 ----------

    @Data
    public static class ReturnAttribution {
        private String customerType;        // 目标客户类型(目标 IRR 来源)
        private BigDecimal totalIrr;         // 总税后 IRR
        private List<AttributionSource> sources;
        private BigDecimal sumCheck;         // 四源之和(勾稽=totalIrr)
        private boolean reconciled;          // sumCheck == totalIrr
        private String note;
    }

    @Data
    public static class AttributionSource {
        private String key;                 // procurementSpread/timeValue/valuePricing/residual
        private String label;               // 集采差价/资金时间价值/价值定价/残值回收
        private BigDecimal weight;           // 权重(∑=1)
        private BigDecimal irrContribution;  // 该源贡献 IRR = totalIrr × weight
        private String source;              // 数据来源溯源
    }
}
