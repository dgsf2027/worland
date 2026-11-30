package top.aole.rent.modules.expense.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

@Data
@TableName("yc_rent_related_settlement")
public class RelatedSettlement {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String settlementNo;
    private String sourceParty;
    private LocalDate settleDate;
    private BigDecimal amount;
    private String settleMethod;
    private Long opsVoucherId;
    private String operatorName;
    private String remark;
    private LocalDateTime createTime;
    private Integer isDeleted;
}
