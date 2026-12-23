package top.aole.rent.modules.pcontract;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import top.aole.rent.common.audit.AuditLogService;
import top.aole.rent.common.auth.CurrentUser;
import top.aole.rent.common.auth.UserContext;
import top.aole.rent.common.exception.BizException;
import top.aole.rent.modules.asset.service.AssetService;
import top.aole.rent.modules.billing.domain.RentBill;
import top.aole.rent.modules.billing.dto.BillDtos;
import top.aole.rent.modules.billing.mapper.AccountingPeriodMapper;
import top.aole.rent.modules.billing.mapper.OverdueCaseMapper;
import top.aole.rent.modules.billing.mapper.RentBillMapper;
import top.aole.rent.modules.billing.mapper.RepossessOrderMapper;
import top.aole.rent.modules.billing.service.OverdueService;
import top.aole.rent.modules.billing.service.RentBillService;
import top.aole.rent.modules.contract.domain.Contract;
import top.aole.rent.modules.contract.mapper.ContractAssetMapper;
import top.aole.rent.modules.contract.mapper.ContractMapper;
import top.aole.rent.modules.contract.mapper.RentScheduleMapper;
import top.aole.rent.modules.customer.mapper.CustomerMapper;
import top.aole.rent.modules.finance.service.VoucherService;
import top.aole.rent.modules.payproof.service.PayProofService;
import top.aole.rent.modules.pcontract.domain.PurchaseContract;
import top.aole.rent.modules.pcontract.domain.PurchaseContractTerm;
import top.aole.rent.modules.pcontract.dto.PcDtos;
import top.aole.rent.modules.pcontract.mapper.PurchaseContractMapper;
import top.aole.rent.modules.pcontract.mapper.PurchaseContractTermMapper;
import top.aole.rent.modules.pcontract.mapper.PurchaseInvoiceMapper;
import top.aole.rent.modules.pcontract.mapper.SupplierPaymentAllocMapper;
import top.aole.rent.modules.pcontract.mapper.SupplierPaymentMapper;
import top.aole.rent.modules.pcontract.mapper.SupplierPaymentPayableMapper;
import top.aole.rent.modules.pcontract.service.PurchaseContractService;
import top.aole.rent.modules.purchase.mapper.PayableMapper;
import top.aole.rent.modules.purchase.mapper.PurchaseInMapper;
import top.aole.rent.modules.rule.service.RuleConfigService;
import top.aole.rent.modules.supplier.mapper.SupplierMapper;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 节奏 A（V139）核心流程瘦身与财务闭环单元测试：
 * 1) 采购合同验收合格自动生成固定资产/应付凭证并防重复过账；
 * 2) 采购付款节点在线拆分/编辑与已付保护；
 * 3) 采购付款与收租核销支持「回单图 / 银行流水号 二选一」+ 收租同窗登记 3% 销项专票；
 * 4) 已投产待签章合同自动豁免逾期标红与自动开案。
 */
class PhaseAWorkflowStreamlineV139Test {

    @BeforeEach
    void setUser() {
        UserContext.set(new CurrentUser(1001L, "老板", "老板", null));
    }

    @AfterEach
    void clearUser() {
        UserContext.clear();
    }

    private PurchaseContractService buildPcService(
            PurchaseContractMapper contractMapper,
            PurchaseContractTermMapper termMapper,
            SupplierPaymentMapper paymentMapper,
            SupplierPaymentAllocMapper allocMapper,
            VoucherService voucherService,
            PayProofService payProofService) {
        return new PurchaseContractService(
                contractMapper,
                termMapper,
                paymentMapper,
                allocMapper,
                mock(PurchaseInvoiceMapper.class),
                mock(SupplierMapper.class),
                payProofService,
                voucherService,
                mock(AuditLogService.class),
                mock(PurchaseInMapper.class),
                mock(PayableMapper.class),
                mock(SupplierPaymentPayableMapper.class),
                mock(ContractMapper.class),
                mock(CustomerMapper.class));
    }

    @Test
    void purchaseAcceptance_autoPostsFixedAssetAndPayableVoucherIdempotently() {
        PurchaseContractMapper contractMapper = mock(PurchaseContractMapper.class);
        PurchaseContractTermMapper termMapper = mock(PurchaseContractTermMapper.class);
        VoucherService voucherService = mock(VoucherService.class);
        PurchaseContractService svc = buildPcService(
                contractMapper, termMapper, mock(SupplierPaymentMapper.class),
                mock(SupplierPaymentAllocMapper.class), voucherService, mock(PayProofService.class));

        PurchaseContract pc = new PurchaseContract();
        pc.setId(4L);
        pc.setContractNo("PC-MYDL-20260907-01");
        pc.setTotalAmount(new BigDecimal("222662.47"));
        pc.setStatus("执行中");
        when(contractMapper.selectById(4L)).thenReturn(pc);
        when(termMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(voucherService.postPurchaseContractAcceptance(eq(4L), eq(new BigDecimal("222662.47")), eq(LocalDate.of(2026, 9, 28)), anyString()))
                .thenReturn(901L);

        PcDtos.AcceptanceRequest req = new PcDtos.AcceptanceRequest();
        req.setAcceptanceDate(LocalDate.of(2026, 9, 28));
        svc.recordAcceptance(4L, req);

        assertEquals(Long.valueOf(901L), pc.getAssetVoucherId());
        verify(voucherService, times(1)).postPurchaseContractAcceptance(eq(4L), any(), any(), anyString());

        // 再次保存验收信息，已有 assetVoucherId 时绝不重复过账
        svc.recordAcceptance(4L, req);
        verify(voucherService, times(1)).postPurchaseContractAcceptance(eq(4L), any(), any(), anyString());
    }

    @Test
    void purchasePay_acceptsBankSerialWithoutProofImage_andRejectsWhenBothMissing() {
        PurchaseContractMapper contractMapper = mock(PurchaseContractMapper.class);
        PurchaseContractTermMapper termMapper = mock(PurchaseContractTermMapper.class);
        SupplierPaymentMapper paymentMapper = mock(SupplierPaymentMapper.class);
        SupplierPaymentAllocMapper allocMapper = mock(SupplierPaymentAllocMapper.class);
        VoucherService voucherService = mock(VoucherService.class);
        PayProofService payProofService = mock(PayProofService.class);
        PurchaseContractService svc = buildPcService(
                contractMapper, termMapper, paymentMapper, allocMapper, voucherService, payProofService);

        PurchaseContract pc = new PurchaseContract();
        pc.setId(4L);
        pc.setContractNo("PC-MYDL-20260907-01");
        pc.setSupplierId(7L);
        pc.setTotalAmount(new BigDecimal("222662.47"));
        pc.setStatus("执行中");
        when(contractMapper.selectById(4L)).thenReturn(pc);

        PurchaseContractTerm term = new PurchaseContractTerm();
        term.setId(41L);
        term.setPcId(4L);
        term.setStageName("全款");
        term.setAmount(new BigDecimal("222662.47"));
        when(termMapper.selectList(any())).thenReturn(Collections.singletonList(term));
        when(paymentMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(paymentMapper.selectCount(any())).thenReturn(0L);
        when(voucherService.postSupplierPayment(any(), any(), any(), any())).thenReturn(902L);

        // 1) 回单图与流水号全空 → 拒绝
        PcDtos.PaymentRequest emptyReq = new PcDtos.PaymentRequest();
        emptyReq.setAmount(new BigDecimal("100000.00"));
        emptyReq.setPaidDate(LocalDate.of(2026, 12, 23));
        assertThrows(BizException.class, () -> svc.pay(4L, emptyReq));

        // 2) 仅填银行流水号（无回单图）→ 放行且不强绑回单
        PcDtos.PaymentRequest serialReq = new PcDtos.PaymentRequest();
        serialReq.setAmount(new BigDecimal("100000.00"));
        serialReq.setPaidDate(LocalDate.of(2026, 12, 23));
        serialReq.setBankSerial("ICBC-20261223-001");
        svc.pay(4L, serialReq);

        verify(payProofService, never()).bind(any(), any(), any(), any());
        verify(voucherService).postSupplierPayment(any(), eq(new BigDecimal("100000.00")), eq(LocalDate.of(2026, 12, 23)), anyString());
    }

    @Test
    void purchaseUpdateTerms_splitsUnpaidFullTermInto30And70() {
        PurchaseContractMapper contractMapper = mock(PurchaseContractMapper.class);
        PurchaseContractTermMapper termMapper = mock(PurchaseContractTermMapper.class);
        SupplierPaymentMapper paymentMapper = mock(SupplierPaymentMapper.class);
        SupplierPaymentAllocMapper allocMapper = mock(SupplierPaymentAllocMapper.class);
        PurchaseContractService svc = buildPcService(
                contractMapper, termMapper, paymentMapper, allocMapper, mock(VoucherService.class), mock(PayProofService.class));

        PurchaseContract pc = new PurchaseContract();
        pc.setId(4L);
        pc.setContractNo("PC-MYDL-20260907-01");
        pc.setSupplierId(7L);
        pc.setTotalAmount(new BigDecimal("222662.47"));
        pc.setTaxRate(new BigDecimal("0.13"));
        pc.setStatus("执行中");
        when(contractMapper.selectById(4L)).thenReturn(pc);

        PurchaseContractTerm oldTerm = new PurchaseContractTerm();
        oldTerm.setId(41L);
        oldTerm.setPcId(4L);
        oldTerm.setStageName("设备采购全款");
        oldTerm.setAmount(new BigDecimal("222662.47"));
        when(termMapper.selectList(any())).thenReturn(Collections.singletonList(oldTerm));
        when(paymentMapper.selectList(any())).thenReturn(Collections.emptyList());

        PcDtos.TermInput t1 = new PcDtos.TermInput();
        t1.setStageName("预付款30%");
        t1.setAmount(new BigDecimal("66798.74"));
        PcDtos.TermInput t2 = new PcDtos.TermInput();
        t2.setStageName("验收尾款70%");
        t2.setAmount(new BigDecimal("155863.73"));

        svc.updateTerms(4L, Arrays.asList(t1, t2));

        verify(termMapper).deleteById(41L);
        verify(termMapper, times(2)).insert(any(PurchaseContractTerm.class));
    }

    @Test
    void rentMatch_acceptsBankSerialAndInlineOutputInvoiceInOneCall() {
        RentBillMapper billMapper = mock(RentBillMapper.class);
        ContractMapper contractMapper = mock(ContractMapper.class);
        AccountingPeriodMapper periodMapper = mock(AccountingPeriodMapper.class);
        OverdueCaseMapper overdueCaseMapper = mock(OverdueCaseMapper.class);
        VoucherService voucherService = mock(VoucherService.class);
        PayProofService payProofService = mock(PayProofService.class);

        RentBillService svc = new RentBillService(
                billMapper, mock(RentScheduleMapper.class), contractMapper, mock(CustomerMapper.class),
                periodMapper, overdueCaseMapper, mock(RuleConfigService.class), mock(AuditLogService.class),
                voucherService, payProofService);

        RentBill bill = new RentBill();
        bill.setId(101L);
        bill.setBillNo("RB-YAOSHI-播种墙租赁-2026001-P01");
        bill.setContractId(8L);
        bill.setPeriodNo(1);
        bill.setAmount(new BigDecimal("9251.23"));
        bill.setReceivedAmount(BigDecimal.ZERO);
        bill.setStatus("待收");
        bill.setBillKind("正常");
        bill.setIsDeleted(0);
        when(billMapper.selectById(101L)).thenReturn(bill);
        when(periodMapper.selectOne(any())).thenReturn(null);
        when(overdueCaseMapper.selectOne(any())).thenReturn(null);
        when(voucherService.postRentIncome(eq(101L), eq(new BigDecimal("9251.23")), any(), any(), eq(1))).thenReturn(701L);

        Contract c = new Contract();
        c.setId(8L);
        c.setNo("YAOSHI-播种墙租赁-2026001");
        c.setInvoiceTaxRate(new BigDecimal("0.0300"));
        when(contractMapper.selectById(8L)).thenReturn(c);

        BillDtos.MatchRequest req = new BillDtos.MatchRequest();
        req.setReceivedAmount(new BigDecimal("9251.23"));
        req.setBankSerial("ICBC-IN-20261223-88");
        req.setInvoiceNo("2644200000999888");
        req.setInvoiceDate(LocalDate.of(2026, 12, 23));

        BillDtos.BillItem res = svc.match(101L, req);

        assertEquals("已核销", res.getStatus());
        assertEquals("已开票", res.getInvoiceStatus());
        assertEquals("2644200000999888", res.getInvoiceNo());
        verify(payProofService, never()).bind(any(), any(), any(), any());
    }

    @Test
    void overdueScan_skipsPendingSignContracts() {
        RentBillMapper billMapper = mock(RentBillMapper.class);
        ContractMapper contractMapper = mock(ContractMapper.class);
        OverdueCaseMapper caseMapper = mock(OverdueCaseMapper.class);
        RuleConfigService rules = mock(RuleConfigService.class);
        when(rules.getValue(eq("overdue_grace_days"), anyString(), any())).thenReturn(BigDecimal.ZERO);

        OverdueService svc = new OverdueService(
                caseMapper, billMapper, mock(RepossessOrderMapper.class), contractMapper,
                mock(ContractAssetMapper.class), mock(CustomerMapper.class),
                mock(AssetService.class), mock(RentBillService.class), rules, mock(AuditLogService.class));

        RentBill b = new RentBill();
        b.setId(16L);
        b.setBillNo("RB-YAOSHI-货架租赁-2026001-P01");
        b.setContractId(6L);
        b.setDueDate(LocalDate.now().minusDays(38));
        b.setStatus("待收");
        b.setBillKind("正常");
        when(billMapper.selectList(any())).thenReturn(Collections.singletonList(b));

        Contract ct = new Contract();
        ct.setId(6L);
        ct.setPendingSign(1);
        when(contractMapper.selectById(6L)).thenReturn(ct);

        BillDtos.OverdueScanResult result = svc.runOverdueScan();
        assertEquals(0, result.getMarked());
        assertEquals(0, result.getOpened());
        verify(caseMapper, never()).insert(any());
    }
}
