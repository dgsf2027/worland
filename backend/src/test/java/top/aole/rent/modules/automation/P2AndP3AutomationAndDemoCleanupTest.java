package top.aole.rent.modules.automation;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import top.aole.rent.common.audit.AuditLogService;
import top.aole.rent.common.auth.CurrentUser;
import top.aole.rent.common.auth.UserContext;
import top.aole.rent.common.exception.BizException;
import top.aole.rent.modules.asset.domain.Asset;
import top.aole.rent.modules.asset.mapper.AssetMapper;
import top.aole.rent.modules.automation.domain.AutomationRule;
import top.aole.rent.modules.automation.domain.BankStatement;
import top.aole.rent.modules.automation.dto.AutomationDtos;
import top.aole.rent.modules.automation.mapper.AutomationLogMapper;
import top.aole.rent.modules.automation.mapper.AutomationRuleMapper;
import top.aole.rent.modules.automation.mapper.BankStatementMapper;
import top.aole.rent.modules.automation.mapper.NotifyChannelMapper;
import top.aole.rent.modules.automation.service.AutomationEngineService;
import top.aole.rent.modules.automation.service.AutomationEventService;
import top.aole.rent.modules.automation.service.WebhookNotifyService;
import top.aole.rent.modules.billing.mapper.OverdueCaseMapper;
import top.aole.rent.modules.billing.mapper.RentBillMapper;
import top.aole.rent.modules.contract.domain.Contract;
import top.aole.rent.modules.contract.mapper.ContractAssetMapper;
import top.aole.rent.modules.contract.mapper.ContractMapper;
import top.aole.rent.modules.customer.domain.Customer;
import top.aole.rent.modules.customer.mapper.CustomerMapper;
import top.aole.rent.modules.distribution.domain.Distribution;
import top.aole.rent.modules.distribution.dto.DistributionDtos;
import top.aole.rent.modules.distribution.service.DistributionService;
import top.aole.rent.modules.finance.mapper.VoucherMapper;
import top.aole.rent.modules.monthly.dto.MonthlyDtos;
import top.aole.rent.modules.monthly.service.MonthlyReportService;
import top.aole.rent.modules.pcontract.domain.PurchaseContract;
import top.aole.rent.modules.pcontract.mapper.PurchaseContractMapper;
import top.aole.rent.modules.pcontract.mapper.PurchaseContractTermMapper;
import top.aole.rent.modules.pcontract.mapper.PurchaseInvoiceMapper;
import top.aole.rent.modules.pcontract.mapper.SupplierPaymentAllocMapper;
import top.aole.rent.modules.pcontract.mapper.SupplierPaymentMapper;
import top.aole.rent.modules.project.mapper.ProjectMapper;
import top.aole.rent.modules.supplier.domain.Supplier;
import top.aole.rent.modules.supplier.mapper.SupplierMapper;
import top.aole.rent.modules.task.service.TaskService;
import top.aole.rent.modules.workbench.dto.WorkbenchWaterlineDtos;
import top.aole.rent.modules.workbench.service.DemoCleanupService;
import top.aole.rent.modules.workbench.service.WorkbenchCashWaterlineService;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * P2 + P3 核心单元测试：
 * 1. 每月 2 日月报简报自动推送（含系统直达链接）；
 * 2. 每月 5 日分红测算提醒自动推送（含系统直达链接）；
 * 3. 一键启用「标准托管防打扰模式」；
 * 4. 自测演练数据清场工具：严格隔离【自测演练】数据、绝不触碰真实客户/供应商、二次口令校验。
 */
@ExtendWith(MockitoExtension.class)
class P2AndP3AutomationAndDemoCleanupTest {

    @Mock private AutomationRuleMapper ruleMapper;
    @Mock private NotifyChannelMapper channelMapper;
    @Mock private AutomationLogMapper logMapper;
    @Mock private BankStatementMapper bankStatementMapper;
    @Mock private RentBillMapper rentBillMapper;
    @Mock private ContractMapper contractMapper;
    @Mock private ContractAssetMapper contractAssetMapper;
    @Mock private CustomerMapper customerMapper;
    @Mock private SupplierMapper supplierMapper;
    @Mock private PurchaseContractMapper pcMapper;
    @Mock private PurchaseContractTermMapper pcTermMapper;
    @Mock private SupplierPaymentMapper spMapper;
    @Mock private SupplierPaymentAllocMapper spAllocMapper;
    @Mock private PurchaseInvoiceMapper piMapper;
    @Mock private ProjectMapper projectMapper;
    @Mock private AssetMapper assetMapper;
    @Mock private OverdueCaseMapper overdueCaseMapper;
    @Mock private VoucherMapper voucherMapper;
    @Mock private TaskService taskService;
    @Mock private WorkbenchCashWaterlineService waterlineService;
    @Mock private WebhookNotifyService webhookNotifyService;
    @Mock private AutomationEventService eventService;
    @Mock private AuditLogService auditLogService;
    @Mock private MonthlyReportService monthlyReportService;
    @Mock private DistributionService distributionService;

    private AutomationEngineService engineService;
    private DemoCleanupService demoCleanupService;

    @BeforeEach
    void setUp() {
        engineService = new AutomationEngineService(
                ruleMapper, channelMapper, logMapper, bankStatementMapper,
                rentBillMapper, contractMapper, customerMapper, pcMapper,
                pcTermMapper, spAllocMapper, projectMapper, assetMapper,
                overdueCaseMapper, taskService, waterlineService,
                webhookNotifyService, eventService, auditLogService);
        ReflectionTestUtils.setField(engineService, "monthlyReportService", monthlyReportService);
        ReflectionTestUtils.setField(engineService, "distributionService", distributionService);

        demoCleanupService = new DemoCleanupService(
                customerMapper, supplierMapper, contractMapper, contractAssetMapper,
                pcMapper, spMapper, piMapper, projectMapper, assetMapper,
                rentBillMapper, overdueCaseMapper, bankStatementMapper, voucherMapper,
                auditLogService);

        UserContext.set(new CurrentUser(1L, "老板", "老板", 1L));
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void monthlyReportAutoPush_buildsBriefWithDirectLink() {
        AutomationRule rule = new AutomationRule();
        rule.setId(14L);
        rule.setRuleKey("monthly_report_auto_push");
        rule.setRuleName("月度经营报表自动汇总与企微简报");
        rule.setEnabled(1);
        rule.setTargetRole("老板");
        when(ruleMapper.selectOne(any())).thenReturn(rule);

        MonthlyDtos.PackageResp pkg = new MonthlyDtos.PackageResp();
        pkg.setPeriod("2026-11");
        MonthlyDtos.RentLedger rl = new MonthlyDtos.RentLedger();
        rl.setTotalReceivable(new BigDecimal("20000.00"));
        rl.setTotalReceived(new BigDecimal("18000.00"));
        rl.setCollectionRate(new BigDecimal("0.9000"));
        pkg.setRentLedger(rl);
        MonthlyDtos.ProfitStatement pl = new MonthlyDtos.ProfitStatement();
        pl.setOperatingProfit(new BigDecimal("11200.50"));
        pl.setBookTaxDiff(new BigDecimal("4000.00"));
        pkg.setProfit(pl);
        MonthlyDtos.BalanceSnapshot bs = new MonthlyDtos.BalanceSnapshot();
        bs.setBankBalance(new BigDecimal("150000.00"));
        bs.setTotalAssets(new BigDecimal("500000.00"));
        bs.setTotalLiabilities(new BigDecimal("120000.00"));
        pkg.setBalanceSheet(bs);

        when(monthlyReportService.buildPackage(anyString())).thenReturn(pkg);
        when(webhookNotifyService.pushToRole(eq("老板"), contains("月度经营简报"), anyString())).thenReturn(1);

        AutomationDtos.RunResult res = engineService.runRule("monthly_report_auto_push", "CRON", false);
        assertEquals("SUCCESS", res.getStatus());
        assertEquals(1, res.getPushedCount());
        assertTrue(res.getPreviewText().contains("11200.50"));
        assertTrue(res.getPreviewText().contains("https://rent.vvaix.com/monthly"));
    }

    @Test
    void monthlyDistributionAutoPush_computesAndPushesWithLink() {
        AutomationRule rule = new AutomationRule();
        rule.setId(15L);
        rule.setRuleKey("monthly_distribution_auto_push");
        rule.setRuleName("月度分红测算与 GP/LP 确认提醒");
        rule.setEnabled(1);
        rule.setTargetRole("老板");
        when(ruleMapper.selectOne(any())).thenReturn(rule);

        DistributionDtos.DistributionItem dist = new DistributionDtos.DistributionItem();
        dist.setDistributable(new BigDecimal("40000.00"));
        dist.setCash50(new BigDecimal("20000.00"));
        dist.setRoll50(new BigDecimal("20000.00"));
        dist.setMgmtFee(new BigDecimal("4000.00"));
        DistributionDtos.DistributionDetail detail = new DistributionDtos.DistributionDetail();
        detail.setDistribution(dist);
        when(distributionService.run(any())).thenReturn(detail);
        when(webhookNotifyService.pushToRole(eq("老板"), contains("月度分红提醒"), anyString())).thenReturn(1);

        AutomationDtos.RunResult res = engineService.runRule("monthly_distribution_auto_push", "CRON", false);
        assertEquals("SUCCESS", res.getStatus());
        assertEquals(1, res.getAffectedCount());
        assertTrue(res.getPreviewText().contains("40000.00"));
        assertTrue(res.getPreviewText().contains("https://rent.vvaix.com/cashflow"));
    }

    @Test
    void standardManagedPreset_turnsOnCoreDigestAndMutesFragmentedPushes() {
        AutomationRule rMorning = new AutomationRule();
        rMorning.setRuleKey("boss_morning_brief");
        rMorning.setEnabled(0);
        AutomationRule rTodo = new AutomationRule();
        rTodo.setRuleKey("finance_daily_todo");
        rTodo.setEnabled(0);
        AutomationRule rInvoice = new AutomationRule();
        rInvoice.setRuleKey("invoice_overdue_scan");
        rInvoice.setEnabled(1);
        AutomationRule rWarranty = new AutomationRule();
        rWarranty.setRuleKey("warranty_expiry_scan");
        rWarranty.setEnabled(1);

        when(ruleMapper.selectList(any())).thenReturn(Arrays.asList(rMorning, rTodo, rInvoice, rWarranty));

        String msg = engineService.applyStandardManagedPreset();
        assertTrue(msg.contains("标准托管防打扰模式"));
        assertEquals(1, rMorning.getEnabled());
        assertEquals(1, rTodo.getEnabled());
        assertEquals(0, rInvoice.getEnabled());
        assertEquals(0, rWarranty.getEnabled());
        verify(ruleMapper, times(4)).updateById(any());
    }

    @Test
    void demoCleanup_strictlyIsolatesDemoRecordsAndProtectsRealData() {
        Customer realCust = new Customer();
        realCust.setId(7L);
        realCust.setName("广东云山供应链科技有限公司");
        Customer demoCust = new Customer();
        demoCust.setId(99L);
        demoCust.setName("【自测演练】星海云仓科技有限公司");
        when(customerMapper.selectList(any())).thenReturn(Arrays.asList(realCust, demoCust));

        Supplier realSup = new Supplier();
        realSup.setId(6L);
        realSup.setName("广州金铁牛货架有限公司");
        Supplier demoSup = new Supplier();
        demoSup.setId(98L);
        demoSup.setName("【自测演练】宏达货架测试厂");
        when(supplierMapper.selectList(any())).thenReturn(Arrays.asList(realSup, demoSup));

        Contract realCt = new Contract();
        realCt.setId(6L);
        realCt.setNo("YAOSHI-货架租赁-2026001");
        realCt.setCustomerId(7L);
        Contract demoCt = new Contract();
        demoCt.setId(97L);
        demoCt.setNo("CT-DEMO-B1-20261128");
        demoCt.setCustomerId(99L);
        when(contractMapper.selectList(any())).thenReturn(Arrays.asList(realCt, demoCt));

        PurchaseContract realPc = new PurchaseContract();
        realPc.setId(2L);
        realPc.setContractNo("GZJTN20260820LGY01");
        realPc.setSupplierId(6L);
        PurchaseContract demoPc = new PurchaseContract();
        demoPc.setId(96L);
        demoPc.setContractNo("PC-DEMO-B1-20261128");
        demoPc.setSupplierId(98L);
        when(pcMapper.selectList(any())).thenReturn(Arrays.asList(realPc, demoPc));

        when(projectMapper.selectList(any())).thenReturn(Collections.emptyList());
        Asset realAsset = new Asset();
        realAsset.setId(10L);
        realAsset.setSerialNo("AS20261126001");
        realAsset.setContractId(6L);
        Asset demoAsset = new Asset();
        demoAsset.setId(95L);
        demoAsset.setSerialNo("AS20261128001");
        demoAsset.setContractId(97L);
        when(assetMapper.selectList(any())).thenReturn(Arrays.asList(realAsset, demoAsset));

        when(rentBillMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(spMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(piMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(bankStatementMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(voucherMapper.selectList(any())).thenReturn(Collections.emptyList());

        // 1) 预览只统计演练数据，绝对不含真实记录
        WorkbenchWaterlineDtos.DemoCleanupPreview prev = demoCleanupService.preview();
        assertEquals(1, prev.getCustomerCount());
        assertEquals(1, prev.getSupplierCount());
        assertEquals(1, prev.getContractCount());
        assertEquals(1, prev.getPurchaseContractCount());
        assertEquals(1, prev.getAssetCount());
        assertEquals(5, prev.getTotalCount());

        // 2) 口令错误必须拒绝
        assertThrows(BizException.class, () -> demoCleanupService.execute("随便输错口令"));

        // 3) 正确口令只删 demo，绝不动 real
        when(contractAssetMapper.selectList(any())).thenReturn(Collections.emptyList());
        WorkbenchWaterlineDtos.DemoCleanupResult res = demoCleanupService.execute(DemoCleanupService.CONFIRM_PHRASE);
        assertEquals(5, res.getTotalCleaned());
        assertEquals(1, demoCust.getIsDeleted());
        assertNull(realCust.getIsDeleted());
        assertEquals(1, demoSup.getIsDeleted());
        assertNull(realSup.getIsDeleted());
        assertEquals(1, demoCt.getIsDeleted());
        assertNull(realCt.getIsDeleted());
        assertEquals(1, demoAsset.getIsDeleted());
        assertNull(realAsset.getIsDeleted());
    }
}
