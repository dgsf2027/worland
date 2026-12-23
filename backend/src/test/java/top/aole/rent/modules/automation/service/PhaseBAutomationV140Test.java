package top.aole.rent.modules.automation.service;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import top.aole.rent.common.audit.AuditLogService;
import top.aole.rent.common.auth.CurrentUser;
import top.aole.rent.common.auth.UserContext;
import top.aole.rent.modules.asset.domain.Asset;
import top.aole.rent.modules.asset.domain.AssetDepreciationLine;
import top.aole.rent.modules.asset.domain.AssetEvent;
import top.aole.rent.modules.asset.mapper.AssetDepreciationLineMapper;
import top.aole.rent.modules.asset.mapper.AssetEventMapper;
import top.aole.rent.modules.asset.mapper.AssetMapper;
import top.aole.rent.modules.automation.domain.BankStatement;
import top.aole.rent.modules.automation.mapper.BankStatementMapper;
import top.aole.rent.modules.automation.service.BankReconcileService;
import top.aole.rent.modules.billing.domain.RentBill;
import top.aole.rent.modules.billing.dto.BillDtos;
import top.aole.rent.modules.billing.mapper.AccountingPeriodMapper;
import top.aole.rent.modules.billing.mapper.OverdueCaseMapper;
import top.aole.rent.modules.billing.mapper.RentBillMapper;
import top.aole.rent.modules.billing.service.RentBillService;
import top.aole.rent.modules.contract.domain.Contract;
import top.aole.rent.modules.contract.domain.RentSchedule;
import top.aole.rent.modules.contract.mapper.ContractMapper;
import top.aole.rent.modules.contract.mapper.RentScheduleMapper;
import top.aole.rent.modules.customer.domain.Customer;
import top.aole.rent.modules.customer.mapper.CustomerMapper;
import top.aole.rent.modules.finance.dto.VoucherDtos;
import top.aole.rent.modules.finance.service.DepreciationService;
import top.aole.rent.modules.finance.service.VoucherService;
import top.aole.rent.modules.payproof.service.PayProofService;
import top.aole.rent.modules.project.domain.Project;
import top.aole.rent.modules.project.dto.ProjectDtos;
import top.aole.rent.modules.project.service.ProjectService;
import top.aole.rent.modules.rule.service.RuleConfigService;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 节奏 B（V140）核心能力单元测试：
 * 1) 物权风控四件套评估（0/4 → 4/4 + 待签章/30天保单到期/第一受益人预警）；
 * 2) 同客户多合同合并打款 FIFO 自动拆单 + 穿透预收未生单期次一键核销；
 * 3) 银行流水对账自动识别同客户多合同合并打款（CUSTOMER_FIFO 94% 精确命中）；
 * 4) 月度折旧历史漏提一键补提（按资产投放月份逐月补齐 + 二次触发严格幂等）。
 */
class PhaseBAutomationV140Test {

    @BeforeEach
    void setUser() {
        UserContext.set(new CurrentUser(1001L, "李伟", "老板", 1L));
    }

    @AfterEach
    void clearUser() {
        UserContext.clear();
    }

    @Test
    void propertyRightsEvaluation_scoresAndWarnsAccurately() {
        LocalDate today = LocalDate.now();
        Project p = new Project();
        p.setId(1L);
        p.setProjectNo("PRJ-YAOSHI-播种墙租赁-2026001");
        p.setName("云山快仓 · 立体播种墙项目");

        Contract rc = new Contract();
        rc.setId(8L);
        rc.setPendingSign(1);

        // 初始 0/4，且识别出合同待签章提示
        List<ProjectDtos.RightsItem> empty = ProjectService.evaluatePropertyRights(p, rc);
        assertEquals(4, empty.size());
        assertEquals(0L, empty.stream().filter(ProjectDtos.RightsItem::isDone).count());
        assertNotNull(empty.get(0).getWarning());
        assertTrue(empty.get(0).getWarning().contains("待签章"));

        // 补齐 4 项但保单将在 15 天后到期
        p.setSignedContractVerified(1);
        p.setSignedContractDate(today);
        p.setDeliveryNameplateVerified(1);
        p.setZhongdengRegNo("ZD-2026-000188");
        p.setZhongdengRegDate(today.minusDays(10));
        p.setZhongdengExpireDate(today.plusYears(3));
        p.setInsurancePolicyNo("PICC-2026-889900");
        p.setInsuranceAmount(new BigDecimal("260000.00"));
        p.setInsuranceBeneficiary("广州市曜石智能科技有限公司");
        p.setInsuranceExpireDate(today.plusDays(15));

        List<ProjectDtos.RightsItem> full = ProjectService.evaluatePropertyRights(p, rc);
        assertEquals(4L, full.stream().filter(ProjectDtos.RightsItem::isDone).count());
        assertNull(full.get(2).getWarning());
        assertNotNull(full.get(3).getWarning());
        assertTrue(full.get(3).getWarning().contains("30 天内到期"));

        // 若保单已过期，则第 4 项降为未完成（3/4）
        p.setInsuranceExpireDate(today.minusDays(1));
        List<ProjectDtos.RightsItem> expired = ProjectService.evaluatePropertyRights(p, rc);
        assertEquals(3L, expired.stream().filter(ProjectDtos.RightsItem::isDone).count());
        assertFalse(expired.get(3).isDone());
    }

    @Test
    void customerFifoMatch_splitsAcrossContractsAndAutoMaterializesUnbilledSchedules() {
        RentBillMapper billMapper = mock(RentBillMapper.class);
        RentScheduleMapper scheduleMapper = mock(RentScheduleMapper.class);
        ContractMapper contractMapper = mock(ContractMapper.class);
        CustomerMapper customerMapper = mock(CustomerMapper.class);
        AccountingPeriodMapper periodMapper = mock(AccountingPeriodMapper.class);
        OverdueCaseMapper overdueMapper = mock(OverdueCaseMapper.class);
        RuleConfigService ruleConfig = mock(RuleConfigService.class);
        AuditLogService auditLog = mock(AuditLogService.class);
        VoucherService voucherService = mock(VoucherService.class);
        PayProofService payProofService = mock(PayProofService.class);

        RentBillService svc = new RentBillService(
                billMapper, scheduleMapper, contractMapper, customerMapper,
                periodMapper, overdueMapper, ruleConfig, auditLog, voucherService, payProofService);

        Customer cust = new Customer();
        cust.setId(7L);
        cust.setName("广东云山供应链科技有限公司");
        cust.setIsDeleted(0);
        when(customerMapper.selectById(7L)).thenReturn(cust);

        Contract cRack = new Contract();
        cRack.setId(6L);
        cRack.setNo("YAOSHI-货架租赁-2026001");
        cRack.setCustomerId(7L);
        cRack.setStatus("生效");
        cRack.setIsDeleted(0);

        Contract cSorter = new Contract();
        cSorter.setId(8L);
        cSorter.setNo("YAOSHI-播种墙租赁-2026001");
        cSorter.setCustomerId(7L);
        cSorter.setStatus("生效");
        cSorter.setIsDeleted(0);

        when(contractMapper.selectList(any())).thenReturn(Arrays.asList(cRack, cSorter));
        when(contractMapper.selectById(6L)).thenReturn(cRack);
        when(contractMapper.selectById(8L)).thenReturn(cSorter);

        // 模拟内存账单仓库（含已有 P01 两张账单 + 预收时自动插入的 P02 账单）
        Map<Long, RentBill> billStore = new HashMap<>();
        AtomicLong idGen = new AtomicLong(100L);

        RentBill b1 = new RentBill();
        b1.setId(11L);
        b1.setBillNo("RB-RACK-P01");
        b1.setContractId(6L);
        b1.setPeriodNo(1);
        b1.setDueDate(LocalDate.of(2026, 10, 15));
        b1.setAmount(new BigDecimal("7184.95"));
        b1.setReceivedAmount(BigDecimal.ZERO);
        b1.setStatus("待收");
        b1.setBillKind("正常");
        b1.setIsDeleted(0);
        billStore.put(11L, b1);

        RentBill b2 = new RentBill();
        b2.setId(12L);
        b2.setBillNo("RB-SORTER-P01");
        b2.setContractId(8L);
        b2.setPeriodNo(1);
        b2.setDueDate(LocalDate.of(2026, 10, 20));
        b2.setAmount(new BigDecimal("9251.23"));
        b2.setReceivedAmount(BigDecimal.ZERO);
        b2.setStatus("待收");
        b2.setBillKind("正常");
        b2.setIsDeleted(0);
        billStore.put(12L, b2);

        // 货架 P02 尚未生单，存在于 rent_schedule
        RentSchedule sNext = new RentSchedule();
        sNext.setId(201L);
        sNext.setContractId(6L);
        sNext.setPeriodNo(2);
        sNext.setDueDate(LocalDate.of(2026, 11, 15));
        sNext.setAmount(new BigDecimal("7184.95"));
        sNext.setPlanStatus("未到期");

        when(billMapper.selectList(any())).thenReturn(new ArrayList<>(Arrays.asList(b1, b2)), Collections.emptyList());
        when(billMapper.selectById(anyLong())).thenAnswer(inv -> billStore.get(inv.getArgument(0)));
        when(billMapper.insert(any(RentBill.class))).thenAnswer(inv -> {
            RentBill nb = inv.getArgument(0);
            nb.setId(idGen.incrementAndGet());
            nb.setIsDeleted(0);
            billStore.put(nb.getId(), nb);
            return 1;
        });
        when(scheduleMapper.selectList(any())).thenReturn(new ArrayList<>(Collections.singletonList(sNext)));
        when(voucherService.postRentIncome(anyLong(), any(), any(), any(), anyInt())).thenReturn(500L);

        // 一次合并打款 7184.95 + 9251.23 + 7184.95 = 23621.13（跨 2 份合同 + 穿透预收第 2 期）
        BillDtos.CustomerFifoMatchRequest req = new BillDtos.CustomerFifoMatchRequest();
        req.setCustomerId(7L);
        req.setReceivedAmount(new BigDecimal("23621.13"));
        req.setBankSerial("ICBC-20261223-FIFO-01");
        req.setIncludeUnbilledSchedules(true);

        BillDtos.CustomerFifoMatchResult res = svc.customerFifoMatch(req);

        assertEquals(3, res.getMatchedBillCount());
        assertEquals(1, res.getAutoGeneratedBillCount());
        assertEquals(new BigDecimal("23621.13"), res.getTotalAllocated());
        assertEquals(new BigDecimal("0.00"), res.getRemainingUnallocated());
        assertEquals("已核销", b1.getStatus());
        assertEquals("已核销", b2.getStatus());
        assertEquals("已生成单", sNext.getPlanStatus());
        assertNotNull(sNext.getRentBillId());
        assertTrue(res.getAllocations().get(2).isAutoGeneratedBill());
        verify(voucherService, times(3)).postRentIncome(anyLong(), any(), any(), any(), anyInt());
    }

    @Test
    void bankReconcile_detectsMultiContractCustomerFifoLumpSum() {
        BankReconcileService svc = new BankReconcileService(
                mock(BankStatementMapper.class),
                mock(RentBillMapper.class),
                mock(ContractMapper.class),
                mock(CustomerMapper.class),
                mock(RentBillService.class),
                mock(AuditLogService.class));

        Customer cust = new Customer();
        cust.setId(7L);
        cust.setName("广东云山供应链科技有限公司");

        Contract c1 = new Contract();
        c1.setId(6L);
        c1.setNo("YAOSHI-货架租赁-2026001");
        c1.setCustomerId(7L);

        Contract c2 = new Contract();
        c2.setId(8L);
        c2.setNo("YAOSHI-播种墙租赁-2026001");
        c2.setCustomerId(7L);

        RentBill b1 = new RentBill();
        b1.setId(11L);
        b1.setBillNo("RB-RACK-P01");
        b1.setContractId(6L);
        b1.setPeriodNo(1);
        b1.setDueDate(LocalDate.of(2026, 10, 15));
        b1.setAmount(new BigDecimal("7184.95"));
        b1.setReceivedAmount(BigDecimal.ZERO);

        RentBill b2 = new RentBill();
        b2.setId(12L);
        b2.setBillNo("RB-SORTER-P01");
        b2.setContractId(8L);
        b2.setPeriodNo(1);
        b2.setDueDate(LocalDate.of(2026, 10, 20));
        b2.setAmount(new BigDecimal("9251.23"));
        b2.setReceivedAmount(BigDecimal.ZERO);

        Map<Long, Contract> ctMap = new HashMap<>();
        ctMap.put(6L, c1);
        ctMap.put(8L, c2);
        Map<Long, Customer> custMap = Collections.singletonMap(7L, cust);

        BankStatement st = new BankStatement();
        st.setCounterpartyName("广东云山供应链科技有限公司");
        st.setAmount(new BigDecimal("16436.18")); // 7184.95 + 9251.23
        st.setDirection("IN");
        st.setMemo("10月设备租金合并付款");

        svc.applySmartMatch(st, Arrays.asList(b1, b2), ctMap, custMap);

        assertEquals("已匹配", st.getMatchStatus());
        assertEquals("CUSTOMER_FIFO", st.getMatchType());
        assertEquals(Long.valueOf(7L), st.getMatchedBizId());
        assertEquals(Integer.valueOf(94), st.getConfidence());
    }

    @Test
    void depreciationBackfill_catchesUpMissingMonthsIdempotently() {
        AssetMapper assetMapper = mock(AssetMapper.class);
        AssetEventMapper eventMapper = mock(AssetEventMapper.class);
        AssetDepreciationLineMapper lineMapper = mock(AssetDepreciationLineMapper.class);
        VoucherService voucherService = mock(VoucherService.class);
        RuleConfigService rules = mock(RuleConfigService.class);

        DepreciationService svc = new DepreciationService(assetMapper, eventMapper, lineMapper, voucherService, rules);

        Asset sorter = new Asset();
        sorter.setId(12L);
        sorter.setSerialNo("YS-BZ-20260001");
        sorter.setCategory("立体播种墙");
        sorter.setStatus("在租");
        sorter.setPurchasePrice(new BigDecimal("222662.47"));
        sorter.setMarketPrice(new BigDecimal("258597.33"));

        AssetEvent deploy = new AssetEvent();
        deploy.setAssetId(12L);
        deploy.setEventType("投放");
        deploy.setBizTime(LocalDateTime.of(2026, 10, 1, 9, 0));

        when(assetMapper.selectList(any())).thenReturn(Collections.singletonList(sorter));
        when(eventMapper.selectList(any())).thenReturn(Collections.singletonList(deploy));
        when(rules.getValue(eq("term_months"), eq("立体播种墙"), any())).thenReturn(new BigDecimal("36"));
        when(rules.getValue(eq("transfer_rate"), eq("立体播种墙"), any())).thenReturn(new BigDecimal("0.05"));
        when(voucherService.postDepreciation(anyLong(), anyString(), anyInt(), any(), any())).thenReturn(800L);

        // 模拟持久化的折旧行，验证 2026-10、2026-11、2026-12 逐月补提且二次运行 0 重复
        List<AssetDepreciationLine> persisted = new ArrayList<>();
        when(lineMapper.insert(any(AssetDepreciationLine.class))).thenAnswer(inv -> {
            persisted.add(inv.getArgument(0));
            return 1;
        });
        when(lineMapper.selectList(any())).thenAnswer(inv -> new ArrayList<>(persisted));
        when(lineMapper.selectCount(any())).thenAnswer(inv -> {
            // 首次补提时前 3 次检查各月均未计提；二次运行时全部已存在
            return persisted.size() >= 3 ? 1L : 0L;
        });

        VoucherDtos.DepreciationBackfillResult r1 = svc.backfillMonthlyDepreciation(LocalDate.of(2026, 12, 23));
        assertEquals("2026-12", r1.getUpToPeriod());
        assertEquals(3, r1.getPeriodsProcessed());
        assertEquals(3, r1.getTotalLinesGenerated());
        assertEquals(3, r1.getTotalVouchersPosted());
        assertEquals(3, persisted.size());
        assertTrue(r1.getTotalDepr().signum() > 0);

        // 二次触发严格幂等
        VoucherDtos.DepreciationBackfillResult r2 = svc.backfillMonthlyDepreciation(LocalDate.of(2026, 12, 23));
        assertEquals(0, r2.getTotalLinesGenerated());
        assertEquals(new BigDecimal("0.00"), r2.getTotalDepr());
    }
}
