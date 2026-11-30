package top.aole.rent.modules.finance;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import top.aole.rent.modules.analytics.dto.CashflowDtos;
import top.aole.rent.modules.analytics.service.CashflowService;
import top.aole.rent.modules.billing.domain.RentBill;
import top.aole.rent.modules.billing.mapper.RentBillMapper;
import top.aole.rent.modules.contract.domain.Contract;
import top.aole.rent.modules.contract.domain.RentSchedule;
import top.aole.rent.modules.contract.mapper.ContractMapper;
import top.aole.rent.modules.contract.mapper.RentScheduleMapper;
import top.aole.rent.modules.distribution.mapper.InvestorMapper;
import top.aole.rent.modules.finance.domain.LedgerBook;
import top.aole.rent.modules.finance.dto.VoucherDtos;
import top.aole.rent.modules.finance.mapper.LedgerBookMapper;
import top.aole.rent.modules.finance.service.TaxThresholdService;
import top.aole.rent.modules.purchase.mapper.PayableMapper;
import top.aole.rent.modules.rule.service.RuleConfigService;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * V134 财务三份报表核心回归测试：
 * 1. CashflowService 精准扣减「部分已收」租金单，不再按全额高估应收；
 * 2. TaxThresholdService 支持「连续 12 个月滚动累计 500 万红线」预警；
 */
@ExtendWith(MockitoExtension.class)
class FinancialReportsV134Test {

    @Mock private RentScheduleMapper rentScheduleMapper;
    @Mock private ContractMapper contractMapper;
    @Mock private RentBillMapper rentBillMapper;
    @Mock private PayableMapper payableMapper;
    @Mock private InvestorMapper investorMapper;
    @Mock private LedgerBookMapper ledgerBookMapper;
    @Mock private RuleConfigService ruleConfigService;

    @Test
    void cashflowDeductsPartialReceiptsFromUncollectedReceivables() {
        CashflowService cfService = new CashflowService(
                rentScheduleMapper, contractMapper, rentBillMapper, payableMapper, investorMapper);

        RentSchedule s = new RentSchedule();
        s.setId(1L);
        s.setContractId(10L);
        s.setPeriodNo(2);
        s.setDueDate(LocalDate.now().plusDays(5));
        s.setAmount(new BigDecimal("10000.00"));
        s.setRentBillId(100L);

        Contract c = new Contract();
        c.setId(10L);
        c.setNo("CT-V134-01");
        c.setStatus("生效");

        RentBill b = new RentBill();
        b.setId(100L);
        b.setAmount(new BigDecimal("10000.00"));
        b.setReceivedAmount(new BigDecimal("4000.00"));
        b.setStatus("部分已收");

        when(rentScheduleMapper.selectList(any())).thenReturn(Collections.singletonList(s));
        when(contractMapper.selectList(any())).thenReturn(Collections.singletonList(c));
        when(rentBillMapper.selectBatchIds(any())).thenReturn(Collections.singletonList(b));
        when(payableMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(investorMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(rentBillMapper.selectList(any())).thenReturn(Collections.singletonList(b));

        CashflowDtos.Cashflow cf = cfService.cashflow(6);
        // 10000 - 4000 = 6000（绝不高估成 10000！）
        assertEquals(0, new BigDecimal("6000.00").compareTo(cf.getReceivable().getTotal()));
        assertEquals(0, new BigDecimal("6000.00").compareTo(cf.getUpcoming30dInflow()));
        assertEquals(1, cf.getUpcomingItems().size());
        assertEquals("IN", cf.getUpcomingItems().get(0).getDirection());
    }

    @Test
    void taxThresholdComputesRolling12MonthRedline() {
        TaxThresholdService svc = new TaxThresholdService(ledgerBookMapper, ruleConfigService);
        when(ruleConfigService.getValue(eq("tax_revenue_threshold"), anyString(), any()))
                .thenReturn(new BigDecimal("5000000"));
        when(ruleConfigService.getValue(eq("tax_threshold_warn_ratio"), anyString(), any()))
                .thenReturn(new BigDecimal("0.80"));

        LedgerBook lb = new LedgerBook();
        lb.setPeriod(LocalDate.now().toString().substring(0, 7));
        lb.setAmount(new BigDecimal("4200000.00"));

        // taxRows, opsRows, rollingRows
        when(ledgerBookMapper.selectList(any()))
                .thenReturn(Collections.singletonList(lb))
                .thenReturn(Collections.singletonList(lb))
                .thenReturn(Collections.singletonList(lb));

        VoucherDtos.TaxThreshold th = svc.threshold(LocalDate.now().getYear());
        assertEquals("预警", th.getRolling12Level());
        assertEquals(0, new BigDecimal("4200000.00").compareTo(th.getRolling12Revenue()));
        assertEquals(0, new BigDecimal("800000.00").compareTo(th.getRolling12Remaining()));
        assertNotNull(th.getRollingFrom());
        assertNotNull(th.getRollingTo());
    }
}
