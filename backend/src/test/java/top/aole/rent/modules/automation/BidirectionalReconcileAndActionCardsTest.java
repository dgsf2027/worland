package top.aole.rent.modules.automation;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import top.aole.rent.common.audit.AuditLogService;
import top.aole.rent.common.auth.CurrentUser;
import top.aole.rent.common.auth.UserContext;
import top.aole.rent.modules.automation.domain.BankStatement;
import top.aole.rent.modules.automation.dto.AutomationDtos;
import top.aole.rent.modules.automation.mapper.BankStatementMapper;
import top.aole.rent.modules.automation.service.BankReconcileService;
import top.aole.rent.modules.billing.domain.RentBill;
import top.aole.rent.modules.billing.mapper.OverdueCaseMapper;
import top.aole.rent.modules.billing.mapper.RentBillMapper;
import top.aole.rent.modules.billing.service.RentBillService;
import top.aole.rent.modules.contract.mapper.ContractMapper;
import top.aole.rent.modules.contract.mapper.RentScheduleMapper;
import top.aole.rent.modules.customer.mapper.CustomerMapper;
import top.aole.rent.modules.expense.domain.OperatingExpense;
import top.aole.rent.modules.expense.dto.ExpenseDtos;
import top.aole.rent.modules.expense.mapper.OperatingExpenseMapper;
import top.aole.rent.modules.expense.service.OperatingExpenseService;
import top.aole.rent.modules.inventory.dto.InvDtos;
import top.aole.rent.modules.inventory.service.InvService;
import top.aole.rent.modules.pcontract.domain.PurchaseContract;
import top.aole.rent.modules.pcontract.domain.PurchaseContractTerm;
import top.aole.rent.modules.pcontract.domain.SupplierPayment;
import top.aole.rent.modules.pcontract.mapper.PurchaseContractMapper;
import top.aole.rent.modules.pcontract.mapper.PurchaseContractTermMapper;
import top.aole.rent.modules.pcontract.mapper.PurchaseInvoiceMapper;
import top.aole.rent.modules.pcontract.mapper.SupplierPaymentAllocMapper;
import top.aole.rent.modules.pcontract.mapper.SupplierPaymentMapper;
import top.aole.rent.modules.pcontract.service.PurchaseContractService;
import top.aole.rent.modules.project.mapper.ProjectMapper;
import top.aole.rent.modules.purchase.mapper.PayableMapper;
import top.aole.rent.modules.purchase.mapper.PurchaseInMapper;
import top.aole.rent.modules.rule.mapper.RuleConfigMapper;
import top.aole.rent.modules.supplier.domain.Supplier;
import top.aole.rent.modules.supplier.mapper.SupplierMapper;
import top.aole.rent.modules.task.mapper.TaskMapper;
import top.aole.rent.modules.workbench.dto.WorkbenchWaterlineDtos;
import top.aole.rent.modules.workbench.service.WorkbenchCashWaterlineService;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * P1 核心能力单元测试：
 * 1. 银行支出流水（OUT）自动匹配采购合同 40/30/30 待付节点并一键核销过账；
 * 2. 银行支出流水（OUT）自动匹配草稿态公司实付运营费并自动确认入账；
 * 3. 手工改绑支出目标（SUPPLIER_TERM）；
 * 4. 经营驾驶舱今日一站式行动卡汇总（含 LP 角色严格成本脱敏）。
 */
@ExtendWith(MockitoExtension.class)
class BidirectionalReconcileAndActionCardsTest {

    @Mock private BankStatementMapper bankStatementMapper;
    @Mock private RentBillMapper rentBillMapper;
    @Mock private ContractMapper contractMapper;
    @Mock private CustomerMapper customerMapper;
    @Mock private RentBillService rentBillService;
    @Mock private AuditLogService auditLogService;
    @Mock private PurchaseContractMapper pcMapper;
    @Mock private PurchaseContractTermMapper pcTermMapper;
    @Mock private SupplierPaymentMapper supplierPaymentMapper;
    @Mock private SupplierPaymentAllocMapper supplierPaymentAllocMapper;
    @Mock private PurchaseInvoiceMapper purchaseInvoiceMapper;
    @Mock private SupplierMapper supplierMapper;
    @Mock private PurchaseContractService purchaseContractService;
    @Mock private OperatingExpenseMapper operatingExpenseMapper;
    @Mock private OperatingExpenseService operatingExpenseService;

    @Mock private RuleConfigMapper ruleConfigMapper;
    @Mock private RentScheduleMapper scheduleMapper;
    @Mock private PurchaseInMapper purchaseInMapper;
    @Mock private PayableMapper payableMapper;
    @Mock private TaskMapper taskMapper;
    @Mock private OverdueCaseMapper overdueCaseMapper;
    @Mock private ProjectMapper projectMapper;
    @Mock private InvService invService;

    private BankReconcileService reconcileService;
    private WorkbenchCashWaterlineService waterlineService;

    @BeforeEach
    void setUp() {
        reconcileService = new BankReconcileService(
                bankStatementMapper, rentBillMapper, contractMapper,
                customerMapper, rentBillService, auditLogService);
        ReflectionTestUtils.setField(reconcileService, "pcMapper", pcMapper);
        ReflectionTestUtils.setField(reconcileService, "pcTermMapper", pcTermMapper);
        ReflectionTestUtils.setField(reconcileService, "supplierPaymentMapper", supplierPaymentMapper);
        ReflectionTestUtils.setField(reconcileService, "supplierPaymentAllocMapper", supplierPaymentAllocMapper);
        ReflectionTestUtils.setField(reconcileService, "supplierMapper", supplierMapper);
        ReflectionTestUtils.setField(reconcileService, "purchaseContractService", purchaseContractService);
        ReflectionTestUtils.setField(reconcileService, "operatingExpenseMapper", operatingExpenseMapper);
        ReflectionTestUtils.setField(reconcileService, "operatingExpenseService", operatingExpenseService);

        waterlineService = new WorkbenchCashWaterlineService(
                ruleConfigMapper, contractMapper, scheduleMapper, rentBillMapper,
                pcMapper, pcTermMapper, supplierPaymentMapper, purchaseInMapper,
                payableMapper, taskMapper, overdueCaseMapper, auditLogService);
        ReflectionTestUtils.setField(waterlineService, "operatingExpenseService", operatingExpenseService);
        ReflectionTestUtils.setField(waterlineService, "bankStatementMapper", bankStatementMapper);
        ReflectionTestUtils.setField(waterlineService, "purchaseInvoiceMapper", purchaseInvoiceMapper);
        ReflectionTestUtils.setField(waterlineService, "supplierPaymentAllocMapper", supplierPaymentAllocMapper);
        ReflectionTestUtils.setField(waterlineService, "projectMapper", projectMapper);
        ReflectionTestUtils.setField(waterlineService, "invService", invService);

        UserContext.set(new CurrentUser(1L, "财务小李", "财务", 1L));
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void outboundStatement_matchesSupplierTermAndReconciles() {
        when(rentBillMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(contractMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(customerMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(operatingExpenseMapper.selectList(any())).thenReturn(Collections.emptyList());

        PurchaseContract pc = new PurchaseContract();
        pc.setId(20L);
        pc.setContractNo("PC-2026-008");
        pc.setSupplierId(6L);
        pc.setStatus("执行中");
        when(pcMapper.selectList(any())).thenReturn(Collections.singletonList(pc));

        Supplier sup = new Supplier();
        sup.setId(6L);
        sup.setName("广州金铁牛货架有限公司");
        when(supplierMapper.selectList(any())).thenReturn(Collections.singletonList(sup));
        when(supplierPaymentMapper.selectList(any())).thenReturn(Collections.emptyList());

        PurchaseContractTerm term = new PurchaseContractTerm();
        term.setId(201L);
        term.setPcId(20L);
        term.setStageName("首笔验收款");
        term.setAmount(new BigDecimal("120000.00"));
        when(pcTermMapper.selectList(any())).thenReturn(Collections.singletonList(term));
        when(bankStatementMapper.selectCount(any())).thenReturn(0L);

        AutomationDtos.ManualStatementInput in = new AutomationDtos.ManualStatementInput();
        in.setTxDate(LocalDate.of(2026, 12, 8));
        in.setCounterpartyName("广州金铁牛货架有限公司");
        in.setAmount(new BigDecimal("120000.00"));
        in.setDirection("OUT");
        in.setBankSerial("PAY-20261208-01");
        in.setMemo("支付货架款 PC-2026-008");

        AutomationDtos.ImportResult ir = reconcileService.ingestAndMatch(Collections.singletonList(in));
        assertEquals(1, ir.getImportedRows());
        assertEquals(1, ir.getMatchedRows());

        ArgumentCaptor<BankStatement> cap = ArgumentCaptor.forClass(BankStatement.class);
        verify(bankStatementMapper).insert(cap.capture());
        BankStatement saved = cap.getValue();
        assertEquals("已匹配", saved.getMatchStatus());
        assertEquals("SUPPLIER_TERM", saved.getMatchType());
        assertEquals(201L, saved.getMatchedBizId());
        assertEquals(99, saved.getConfidence());

        // 批量核销支出流水 → 调 payFromBankStatement
        saved.setId(901L);
        when(bankStatementMapper.selectById(901L)).thenReturn(saved);
        when(pcTermMapper.selectById(201L)).thenReturn(term);
        AutomationDtos.ReconcileResult rr = reconcileService.confirmBatch(Collections.singletonList(901L));

        assertEquals(1, rr.getSucceeded());
        assertEquals(0, rr.getFailed());
        assertEquals("已核销", saved.getMatchStatus());
        verify(purchaseContractService).payFromBankStatement(
                eq(20L), eq(201L), eq(new BigDecimal("120000.00")),
                eq(LocalDate.of(2026, 12, 8)), eq("PAY-20261208-01"), anyString());
    }

    @Test
    void outboundStatement_matchesDraftOperatingExpenseAndPosts() {
        when(rentBillMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(contractMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(customerMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(pcMapper.selectList(any())).thenReturn(Collections.emptyList());

        OperatingExpense ex = new OperatingExpense();
        ex.setId(305L);
        ex.setExpenseNo("OE-202612-001");
        ex.setCategory("律师费");
        ex.setBearMode("COMPANY_PAID");
        ex.setSourceParty("广东明理律师事务所");
        ex.setPeriod("2026-12");
        ex.setAmount(new BigDecimal("5000.00"));
        ex.setStatus("草稿");
        when(operatingExpenseMapper.selectList(any())).thenReturn(Collections.singletonList(ex));
        when(bankStatementMapper.selectCount(any())).thenReturn(0L);

        AutomationDtos.ManualStatementInput in = new AutomationDtos.ManualStatementInput();
        in.setTxDate(LocalDate.of(2026, 12, 8));
        in.setCounterpartyName("广东明理律师事务所");
        in.setAmount(new BigDecimal("5000.00"));
        in.setDirection("OUT");
        in.setBankSerial("EXP-20261208-01");
        in.setMemo("常年法务顾问费");

        AutomationDtos.ImportResult ir = reconcileService.ingestAndMatch(Collections.singletonList(in));
        assertEquals(1, ir.getMatchedRows());

        ArgumentCaptor<BankStatement> cap = ArgumentCaptor.forClass(BankStatement.class);
        verify(bankStatementMapper).insert(cap.capture());
        BankStatement saved = cap.getValue();
        assertEquals("OPERATING_EXPENSE", saved.getMatchType());
        assertEquals(305L, saved.getMatchedBizId());
        assertEquals(92, saved.getConfidence());

        saved.setId(902L);
        when(bankStatementMapper.selectById(902L)).thenReturn(saved);
        AutomationDtos.ReconcileResult rr = reconcileService.confirmBatch(Collections.singletonList(902L));

        assertEquals(1, rr.getSucceeded());
        assertEquals("已核销", saved.getMatchStatus());
        verify(operatingExpenseService).confirmPost(eq(305L), any(ExpenseDtos.ConfirmRequest.class));
    }

    @Test
    void workbenchActionCards_aggregatesForFinanceAndMasksCostForLp() {
        BankStatement sIn = new BankStatement();
        sIn.setDirection("IN");
        sIn.setMatchStatus("已匹配");
        BankStatement sOut = new BankStatement();
        sOut.setDirection("OUT");
        sOut.setMatchStatus("待确认");
        when(bankStatementMapper.selectList(any())).thenReturn(Arrays.asList(sIn, sOut));

        RentBill invBill = new RentBill();
        invBill.setAmount(new BigDecimal("8000.00"));
        invBill.setReceivedAmount(new BigDecimal("8000.00"));
        invBill.setInvoiceStatus("待开票");
        invBill.setInvoiceDueDate(LocalDate.now().minusDays(2));
        when(rentBillMapper.selectList(any())).thenReturn(Collections.singletonList(invBill));

        PurchaseContract pc = new PurchaseContract();
        pc.setId(1L);
        pc.setStatus("执行中");
        when(pcMapper.selectList(any())).thenReturn(Collections.singletonList(pc));
        SupplierPayment sp = new SupplierPayment();
        sp.setId(11L);
        sp.setPcId(1L);
        sp.setAmount(new BigDecimal("50000.00"));
        sp.setStatus("有效");
        when(supplierPaymentMapper.selectList(any())).thenReturn(Collections.singletonList(sp));
        when(supplierPaymentAllocMapper.selectList(any())).thenReturn(Collections.emptyList());

        PurchaseContractTerm t = new PurchaseContractTerm();
        t.setId(101L);
        t.setPcId(1L);
        t.setAmount(new BigDecimal("30000.00"));
        t.setDueDate(LocalDate.now().plusDays(3));
        when(pcTermMapper.selectList(any())).thenReturn(Collections.singletonList(t));
        when(purchaseInvoiceMapper.selectList(any())).thenReturn(Collections.emptyList());

        ExpenseDtos.SummaryResp exp = new ExpenseDtos.SummaryResp();
        exp.setDraftCount(2);
        exp.setPeriodTotal(new BigDecimal("12000.00"));
        exp.setRelatedPartyBalanceTotal(new BigDecimal("60000.00"));
        when(operatingExpenseService.summary(anyString())).thenReturn(exp);

        when(projectMapper.selectCount(any())).thenReturn(1L);
        InvDtos.Overview invOv = new InvDtos.Overview();
        invOv.setReminders(Collections.singletonList(new InvDtos.Reminder()));
        when(invService.overview()).thenReturn(invOv);

        // 财务视角：完整 5 卡数据
        UserContext.set(new CurrentUser(1L, "财务", "财务", 1L));
        WorkbenchWaterlineDtos.ActionCards fin = waterlineService.actionCards();
        assertEquals(2, fin.getPendingBankTotal());
        assertEquals(1, fin.getPendingBankIn());
        assertEquals(1, fin.getPendingBankOut());
        assertEquals(1, fin.getPendingInvoiceCount());
        assertEquals(1, fin.getOverdueInvoiceCount());
        assertEquals(1, fin.getUpcomingPayableCount());
        assertEquals(new BigDecimal("30000.00"), fin.getUpcomingPayableAmount());
        assertEquals(new BigDecimal("50000.00"), fin.getPaidNotInvoicedAmount());
        assertEquals(2, fin.getExpenseDraftCount());
        assertEquals(1, fin.getProjectsNeedingPc());
        assertEquals(1, fin.getAssetAlertCount());

        // LP 视角：严禁返回银行流水/采购成本/运营费用数据
        UserContext.set(new CurrentUser(9L, "投资人", "LP", 1L));
        WorkbenchWaterlineDtos.ActionCards lp = waterlineService.actionCards();
        assertEquals(0, lp.getPendingBankTotal());
        assertEquals(0, lp.getUpcomingPayableCount());
        assertEquals(BigDecimal.ZERO, lp.getPaidNotInvoicedAmount());
        assertEquals(0, lp.getExpenseDraftCount());
    }
}
