package top.aole.rent.modules.expense;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import top.aole.rent.common.audit.AuditLogService;
import top.aole.rent.common.auth.CurrentUser;
import top.aole.rent.common.auth.UserContext;
import top.aole.rent.common.exception.BizException;
import top.aole.rent.modules.expense.domain.ExpenseTemplate;
import top.aole.rent.modules.expense.domain.OperatingExpense;
import top.aole.rent.modules.expense.domain.RelatedSettlement;
import top.aole.rent.modules.expense.dto.ExpenseDtos;
import top.aole.rent.modules.expense.mapper.ExpenseTemplateMapper;
import top.aole.rent.modules.expense.mapper.OperatingExpenseMapper;
import top.aole.rent.modules.expense.mapper.RelatedSettlementMapper;
import top.aole.rent.modules.expense.service.OperatingExpenseService;
import top.aole.rent.modules.finance.service.VoucherService;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * V133 运营服务费、人员报销与关联公司分摊核心单元测试：
 * 1. 双账隔离：关联分摊（无票无合同）仅过账 ops 经营账（借6602.xx / 贷2241），taxVoucherId 恒为 null；
 * 2. 本司对公实付同步过账 ops + tax 双账并直接结清；
 * 3. 关联往来 2241 清账/股东分红抵扣 FIFO 冲减与超额拦截；
 * 4. 月度分摊模板幂等生草稿 + 水位线开关隔离（默认不扣真实现金水位）。
 */
@ExtendWith(MockitoExtension.class)
class OperatingExpenseAndLedgerTest {

    @Mock private OperatingExpenseMapper expenseMapper;
    @Mock private ExpenseTemplateMapper templateMapper;
    @Mock private RelatedSettlementMapper settlementMapper;
    @Mock private VoucherService voucherService;
    @Mock private AuditLogService auditLogService;

    private OperatingExpenseService service;

    @BeforeEach
    void setUp() {
        service = new OperatingExpenseService(expenseMapper, templateMapper, settlementMapper, voucherService, auditLogService);
        UserContext.set(new CurrentUser(1L, "李伟", "老板", 1L));
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void relatedAllocPostsOpsOnlyWithoutTaxVoucherAndTracksBookTaxDiff() {
        doAnswer(inv -> {
            OperatingExpense e = inv.getArgument(0);
            e.setId(101L);
            return 1;
        }).when(expenseMapper).insert(any(OperatingExpense.class));
        when(expenseMapper.selectCount(any())).thenReturn(0L);

        OperatingExpense stored = new OperatingExpense();
        stored.setId(101L);
        stored.setExpenseNo("FY-202611-0001");
        stored.setCategory("财务代理记账费");
        stored.setAccountCode("6602.01");
        stored.setBearMode("RELATED_ALLOC");
        stored.setSourceParty("老板关联公司");
        stored.setPeriod("2026-11");
        stored.setBizDate(LocalDate.of(2026, 11, 30));
        stored.setAmount(new BigDecimal("3000.00"));
        stored.setSettledAmount(BigDecimal.ZERO);
        stored.setStatus("草稿");
        stored.setIsDeleted(0);
        when(expenseMapper.selectById(101L)).thenReturn(stored);
        when(voucherService.postOperatingExpense(eq(101L), eq("RELATED_ALLOC"), eq("6602.01"),
                anyString(), eq(new BigDecimal("3000.00")), any(), anyString()))
                .thenReturn(new Long[]{501L, null});

        ExpenseDtos.SaveRequest req = new ExpenseDtos.SaveRequest();
        req.setCategory("财务代理记账费");
        req.setBearMode("RELATED_ALLOC");
        req.setSourceParty("老板关联公司");
        req.setBizDate(LocalDate.of(2026, 11, 30));
        req.setAmount(new BigDecimal("3000.00"));
        req.setAllocBasis("无票无合同·按月分摊集团代理记账费");
        req.setConfirmNow(true);

        OperatingExpense posted = service.save(req);
        assertEquals("已入账", posted.getStatus());
        assertEquals(501L, posted.getOpsVoucherId());
        assertNull(posted.getTaxVoucherId()); // 税务账严格隔离！

        // 汇总验证：经营费用=3000，税会差异=3000，2241 关联往来余额=3000
        when(expenseMapper.selectList(any())).thenReturn(Collections.singletonList(posted));
        ExpenseDtos.SummaryResp sum = service.summary("2026-11");
        assertEquals(0, new BigDecimal("3000.00").compareTo(sum.getPeriodTotal()));
        assertEquals(0, new BigDecimal("3000.00").compareTo(sum.getPeriodRelatedAlloc()));
        assertEquals(0, BigDecimal.ZERO.compareTo(sum.getPeriodCompanyPaid()));
        assertEquals(0, new BigDecimal("3000.00").compareTo(sum.getPeriodBookTaxDiff()));
        assertEquals(0, new BigDecimal("3000.00").compareTo(sum.getRelatedPartyBalanceTotal()));
    }

    @Test
    void relatedPartySettlementFifoAndOverSettleGuard() {
        OperatingExpense e1 = new OperatingExpense();
        e1.setId(1L);
        e1.setBearMode("RELATED_ALLOC");
        e1.setSourceParty("老板关联公司");
        e1.setAmount(new BigDecimal("3000.00"));
        e1.setSettledAmount(BigDecimal.ZERO);
        e1.setStatus("已入账");
        e1.setIsDeleted(0);

        OperatingExpense e2 = new OperatingExpense();
        e2.setId(2L);
        e2.setBearMode("RELATED_ALLOC");
        e2.setSourceParty("老板关联公司");
        e2.setAmount(new BigDecimal("5000.00"));
        e2.setSettledAmount(BigDecimal.ZERO);
        e2.setStatus("已入账");
        e2.setIsDeleted(0);

        when(expenseMapper.selectList(any())).thenReturn(Arrays.asList(e1, e2));

        // 超额清账应被拦截（总余额 8000，尝试清 9000）
        ExpenseDtos.SettlementRequest overReq = new ExpenseDtos.SettlementRequest();
        overReq.setSourceParty("老板关联公司");
        overReq.setAmount(new BigDecimal("9000.00"));
        assertThrows(BizException.class, () -> service.settleRelatedParty(overReq));

        // 正常股东分红抵扣 4500：e1(3000) 全结清，e2(5000) 结 1500 仍留已入账
        when(settlementMapper.selectCount(any())).thenReturn(0L);
        doAnswer(inv -> {
            RelatedSettlement s = inv.getArgument(0);
            s.setId(88L);
            return 1;
        }).when(settlementMapper).insert(any(RelatedSettlement.class));
        when(voucherService.postRelatedPartySettlement(eq(88L), eq("股东分红抵扣"),
                eq(new BigDecimal("4500.00")), any(), anyString())).thenReturn(901L);

        ExpenseDtos.SettlementRequest okReq = new ExpenseDtos.SettlementRequest();
        okReq.setSourceParty("老板关联公司");
        okReq.setSettleDate(LocalDate.of(2026, 11, 30));
        okReq.setAmount(new BigDecimal("4500.00"));
        okReq.setSettleMethod("股东分红抵扣");

        RelatedSettlement st = service.settleRelatedParty(okReq);
        assertEquals(901L, st.getOpsVoucherId());
        assertEquals("已结清", e1.getStatus());
        assertEquals(0, new BigDecimal("3000.00").compareTo(e1.getSettledAmount()));
        assertEquals("已入账", e2.getStatus());
        assertEquals(0, new BigDecimal("1500.00").compareTo(e2.getSettledAmount()));
    }

    @Test
    void monthlyDraftGenerationIsIdempotentAndWaterlineRespectsFlag() {
        ExpenseTemplate t1 = new ExpenseTemplate();
        t1.setId(1L);
        t1.setCategory("财务代理记账费");
        t1.setBearMode("RELATED_ALLOC");
        t1.setSourceParty("老板关联公司");
        t1.setDefaultAmount(new BigDecimal("2000.00"));
        t1.setDayOfMonth(25);
        t1.setIncludeInWaterline(0);
        t1.setEnabled(1);

        ExpenseTemplate t2 = new ExpenseTemplate();
        t2.setId(2L);
        t2.setCategory("IT技术咨询费");
        t2.setBearMode("COMPANY_PAID");
        t2.setSourceParty("本司对公支付");
        t2.setDefaultAmount(new BigDecimal("5000.00"));
        t2.setDayOfMonth(25);
        t2.setIncludeInWaterline(1);
        t2.setEnabled(1);

        when(templateMapper.selectList(any())).thenReturn(Arrays.asList(t1, t2));
        // 模拟 t1 已存在，t2 尚未生成
        when(expenseMapper.selectCount(any())).thenReturn(1L, 0L, 0L);

        ExpenseDtos.GenerateDraftsResult gen = service.generateMonthlyDrafts("2026-11");
        assertEquals(1, gen.getCreatedCount());
        assertEquals(1, gen.getSkippedCount());

        // 水位线仅计入 includeInWaterline=1 的模板（这里模拟查库只返回 t2）
        when(templateMapper.selectList(any())).thenReturn(Collections.singletonList(t2));
        assertEquals(0, new BigDecimal("5000.00").compareTo(service.monthlyWaterlineOutflow()));
    }

    @Test
    void spreadAcrossMonthsBalancesRemainderAndAlignsPeriodStrictly() {
        // 10000 元跨 3 个月（2026-01~2026-03）：3333.33 + 3333.33 + 3333.34 = 10000.00
        when(expenseMapper.selectCount(any())).thenReturn(0L);
        java.util.List<OperatingExpense> inserted = new java.util.ArrayList<>();
        doAnswer(inv -> {
            OperatingExpense e = inv.getArgument(0);
            e.setId((long) (inserted.size() + 1));
            inserted.add(e);
            return 1;
        }).when(expenseMapper).insert(any(OperatingExpense.class));

        ExpenseDtos.SpreadRequest req = new ExpenseDtos.SpreadRequest();
        req.setCategory("律师费");
        req.setBearMode("RELATED_ALLOC");
        req.setSourceParty("老板关联公司");
        req.setStartPeriod("2026-01");
        req.setEndPeriod("2026-03");
        req.setTotalAmount(new BigDecimal("10000.00"));
        req.setConfirmNow(false);

        ExpenseDtos.BatchCreateResult res = service.spreadAcrossMonths(req);
        assertEquals(3, res.getCreatedCount());
        assertEquals(0, new BigDecimal("10000.00").compareTo(res.getTotalAmount()));
        assertEquals("2026-01", inserted.get(0).getPeriod());
        assertEquals(LocalDate.of(2026, 1, 31), inserted.get(0).getBizDate());
        assertEquals(0, new BigDecimal("3333.33").compareTo(inserted.get(0).getAmount()));
        assertEquals("2026-03", inserted.get(2).getPeriod());
        assertEquals(0, new BigDecimal("3333.34").compareTo(inserted.get(2).getAmount()));

        // 验证补录历史月份 2026-09 即使传入 2026-11-30，也自动对齐至 2026-09-30 不串月
        assertEquals(LocalDate.of(2026, 9, 30),
                OperatingExpenseService.alignDateToPeriod(LocalDate.of(2026, 11, 30), "2026-09"));

        // 年度矩阵聚合验证
        inserted.get(0).setStatus("已入账");
        inserted.get(1).setStatus("草稿");
        when(expenseMapper.selectList(any())).thenReturn(Arrays.asList(inserted.get(0), inserted.get(1)));
        ExpenseDtos.AnnualMatrixResp mat = service.annualMatrix(2026, null);
        assertEquals(0, new BigDecimal("3333.33").compareTo(mat.getGrandTotal()));
        assertEquals(0, new BigDecimal("3333.33").compareTo(mat.getMonthTotals().get(0).getPostedAmount()));
        assertEquals(1, mat.getMonthTotals().get(1).getDraftCount());
        assertEquals(1, mat.getRelatedByMonth().size());
        assertEquals("2026-01", mat.getRelatedByMonth().get(0).getPeriod());
    }

    @Test
    void overwriteExistingReversesOldDuplicateAndOneClickDeleteWorksOnPosted() {
        OperatingExpense oldDup = new OperatingExpense();
        oldDup.setId(50L);
        oldDup.setExpenseNo("FY-202611-0001");
        oldDup.setPeriod("2026-11");
        oldDup.setCategory("财务代理记账费");
        oldDup.setBearMode("RELATED_ALLOC");
        oldDup.setAmount(new BigDecimal("4000.00"));
        oldDup.setSettledAmount(BigDecimal.ZERO);
        oldDup.setStatus("已入账");
        oldDup.setIsDeleted(0);

        // 验证一键删除已入账单据自动红冲凭证并软删
        when(expenseMapper.selectById(50L)).thenReturn(oldDup);
        service.deleteDraft(50L);
        verify(voucherService).reverseBySource(eq("operating_expense"), eq(50L), anyString());
        assertEquals(1, oldDup.getIsDeleted());
        assertEquals("已作废", oldDup.getStatus());

        // 验证一键去重：同月同分类 3 笔保留最新 1 笔，删掉其余 2 笔
        OperatingExpense d1 = new OperatingExpense();
        d1.setId(10L); d1.setExpenseNo("FY-1"); d1.setPeriod("2026-11"); d1.setCategory("IT技术咨询费");
        d1.setBearMode("RELATED_ALLOC"); d1.setAmount(new BigDecimal("4000")); d1.setSettledAmount(BigDecimal.ZERO);
        d1.setStatus("已入账"); d1.setIsDeleted(0);
        OperatingExpense d2 = new OperatingExpense();
        d2.setId(11L); d2.setExpenseNo("FY-2"); d2.setPeriod("2026-11"); d2.setCategory("IT技术咨询费");
        d2.setBearMode("RELATED_ALLOC"); d2.setAmount(new BigDecimal("4000")); d2.setSettledAmount(BigDecimal.ZERO);
        d2.setStatus("已入账"); d2.setIsDeleted(0);
        OperatingExpense d3 = new OperatingExpense();
        d3.setId(12L); d3.setExpenseNo("FY-3"); d3.setPeriod("2026-11"); d3.setCategory("IT技术咨询费");
        d3.setBearMode("RELATED_ALLOC"); d3.setAmount(new BigDecimal("4000")); d3.setSettledAmount(BigDecimal.ZERO);
        d3.setStatus("已入账"); d3.setIsDeleted(0);

        when(expenseMapper.selectList(any())).thenReturn(Arrays.asList(d3, d2, d1));
        when(expenseMapper.selectById(11L)).thenReturn(d2);
        when(expenseMapper.selectById(10L)).thenReturn(d1);

        ExpenseDtos.DedupeResult dr = service.dedupeDuplicates(2026);
        assertEquals(1, dr.getGroupsMerged());
        assertEquals(2, dr.getRemovedCount());
        assertEquals(0, new BigDecimal("8000.00").compareTo(dr.getRemovedAmount()));
        assertEquals(0, d3.getIsDeleted());
        assertEquals(1, d2.getIsDeleted());
        assertEquals(1, d1.getIsDeleted());
    }
}
