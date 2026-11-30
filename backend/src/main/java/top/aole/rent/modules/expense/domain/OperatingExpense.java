package top.aole.rent.modules.expense.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

@Data
@TableName("yc_rent_operating_expense")
public class OperatingExpense {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String expenseNo;
    private String category;
    private String accountCode;
    /** RELATED_ALLOC=关联公司分摊(无票仅入经营账) / COMPANY_PAID=本司对公实付(双账) */
    private String bearMode;
    private String sourceParty;
    private String period;
    private LocalDate bizDate;
    private BigDecimal amount;
    private BigDecimal settledAmount;
    private Long projectId;
    private Integer hasInvoice;
    private String invoiceNo;
    private String allocBasis;
    private Long proofFileId;
    /** 草稿 / 已入账 / 已结清 / 已作废 */
    private String status;
    private Long opsVoucherId;
    private Long taxVoucherId;
    private Long templateId;
    private String operatorName;
    private String remark;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
    private Integer isDeleted;
}
