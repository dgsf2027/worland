package top.aole.rent.modules.expense.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

public class ExpenseDtos {

    @Data
    public static class SaveRequest {
        private Long id;
        private String category;
        private String bearMode;
        private String sourceParty;
        private String period;
        private LocalDate bizDate;
        private BigDecimal amount;
        private Long projectId;
        private Boolean hasInvoice;
        private String invoiceNo;
        private String allocBasis;
        private Long proofFileId;
        private String remark;
        /** 是否保存时立即确认入账（免二次点击） */
        private Boolean confirmNow;
    }

    @Data
    public static class ConfirmRequest {
        private BigDecimal amount;
        private LocalDate bizDate;
        private String allocBasis;
        private String remark;
    }

    @Data
    public static class VoidRequest {
        private String reason;
    }

    @Data
    public static class TemplateSaveRequest {
        private Long id;
        private String name;
        private String category;
        private String bearMode;
        private String sourceParty;
        private BigDecimal defaultAmount;
        private String allocBasis;
        private Integer dayOfMonth;
        private Boolean includeInWaterline;
        private Boolean enabled;
    }

    @Data
    public static class SettlementRequest {
        private String sourceParty;
        private LocalDate settleDate;
        private BigDecimal amount;
        private String settleMethod;
        private String remark;
    }

    @Data
    public static class CategoryTotal {
        private String category;
        private String accountCode;
        private BigDecimal totalAmount = BigDecimal.ZERO;
        private BigDecimal relatedAllocAmount = BigDecimal.ZERO;
        private BigDecimal companyPaidAmount = BigDecimal.ZERO;
        private int count;
    }

    @Data
    public static class RelatedPartyBalance {
        private String sourceParty;
        private BigDecimal totalAllocated = BigDecimal.ZERO;
        private BigDecimal totalSettled = BigDecimal.ZERO;
        private BigDecimal balance = BigDecimal.ZERO;
        private int openItemCount;
    }

    @Data
    public static class SummaryResp {
        private String period;
        /** 本期已入账经营费用合计（ops 账口径） */
        private BigDecimal periodTotal = BigDecimal.ZERO;
        /** 其中：关联公司分摊（无票无合同·仅入 ops 经营账） */
        private BigDecimal periodRelatedAlloc = BigDecimal.ZERO;
        /** 其中：本司对公实付（入 ops + tax 双账） */
        private BigDecimal periodCompanyPaid = BigDecimal.ZERO;
        /** 本期税会差异（ops 经营账多扣的关联分摊额，未进 tax 报税账） */
        private BigDecimal periodBookTaxDiff = BigDecimal.ZERO;
        /** 本期草稿待核对笔数与金额 */
        private int draftCount;
        private BigDecimal draftAmount = BigDecimal.ZERO;
        /** 全历史累计应付关联公司分摊往来余额（2241） */
        private BigDecimal relatedPartyBalanceTotal = BigDecimal.ZERO;
        private List<CategoryTotal> byCategory = new ArrayList<>();
        private List<RelatedPartyBalance> relatedBalances = new ArrayList<>();
    }

    @Data
    public static class GenerateDraftsResult {
        private String period;
        private int createdCount;
        private int skippedCount;
        private List<String> createdNos = new ArrayList<>();
    }
}
