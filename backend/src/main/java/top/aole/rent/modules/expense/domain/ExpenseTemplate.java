package top.aole.rent.modules.expense.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@TableName("yc_rent_expense_template")
public class ExpenseTemplate {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String name;
    private String category;
    private String bearMode;
    private String sourceParty;
    private BigDecimal defaultAmount;
    private String allocBasis;
    private Integer dayOfMonth;
    private Integer includeInWaterline;
    private Integer enabled;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
    private Integer isDeleted;
}
