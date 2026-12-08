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
import top.aole.rent.modules.asset.domain.Asset;
import top.aole.rent.modules.asset.domain.AssetDepreciationLine;
import top.aole.rent.modules.asset.dto.AssetSaveRequest;
import top.aole.rent.modules.asset.mapper.AssetDepreciationLineMapper;
import top.aole.rent.modules.asset.mapper.AssetMapper;
import top.aole.rent.modules.asset.service.AssetService;
import top.aole.rent.modules.automation.domain.AutomationRule;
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
import top.aole.rent.modules.contract.domain.ContractAsset;
import top.aole.rent.modules.contract.mapper.ContractAssetMapper;
import top.aole.rent.modules.contract.mapper.ContractMapper;
import top.aole.rent.modules.customer.domain.Customer;
import top.aole.rent.modules.customer.mapper.CustomerMapper;
import top.aole.rent.modules.file.mapper.FileObjectMapper;
import top.aole.rent.modules.finance.dto.VoucherDtos;
import top.aole.rent.modules.finance.service.DepreciationService;
import top.aole.rent.modules.inventory.dto.InvDtos;
import top.aole.rent.modules.inventory.mapper.InvCompPriceMapper;
import top.aole.rent.modules.inventory.mapper.InvCompanyMapper;
import top.aole.rent.modules.inventory.mapper.InvDamageMapper;
import top.aole.rent.modules.inventory.mapper.InvItemMapper;
import top.aole.rent.modules.inventory.mapper.InvMovementMapper;
import top.aole.rent.modules.inventory.mapper.InvRentalMapper;
import top.aole.rent.modules.inventory.service.InvService;
import top.aole.rent.modules.payproof.service.PayProofService;
import top.aole.rent.modules.pcontract.domain.PurchaseContract;
import top.aole.rent.modules.pcontract.mapper.PurchaseContractMapper;
import top.aole.rent.modules.pcontract.mapper.PurchaseContractTermMapper;
import top.aole.rent.modules.pcontract.mapper.SupplierPaymentAllocMapper;
import top.aole.rent.modules.project.domain.Project;
import top.aole.rent.modules.project.mapper.ProjectMapper;
import top.aole.rent.modules.task.service.TaskService;
import top.aole.rent.modules.workbench.service.WorkbenchCashWaterlineService;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * V134 资产板块全生命周期自动化单元测试：
 * 1. 每月1日自动折旧计提与企微净值通报；
 * 2. 长租资产闲置/临期 + 库房短租物资全量每日巡检与企微推送；
 * 3. 租赁合同签约自动建档工程套装资产并幂等回写项目主资产；
 * 4. 统一资产全景概览聚合 + LP 角色成本字段严格打码隔离。
 */
@ExtendWith(MockitoExtension.class)
class AssetAutomationV134Test {

    @Mock private AutomationRuleMapper ruleMapper;
    @Mock private NotifyChannelMapper channelMapper;
    @Mock private AutomationLogMapper logMapper;
    @Mock private BankStatementMapper bankStatementMapper;
    @Mock private RentBillMapper rentBillMapper;
    @Mock private ContractMapper contractMapper;
    @Mock private CustomerMapper customerMapper;
    @Mock private PurchaseContractMapper pcMapper;
    @Mock private PurchaseContractTermMapper pcTermMapper;
    @Mock private SupplierPaymentAllocMapper spAllocMapper;
    @Mock private ProjectMapper projectMapper;
    @Mock private AssetMapper assetMapper;
    @Mock private AssetDepreciationLineMapper deprLineMapper;
    @Mock private AssetService assetService;
    @Mock private ContractAssetMapper contractAssetMapper;
    @Mock private OverdueCaseMapper overdueCaseMapper;
    @Mock private TaskService taskService;
    @Mock private WorkbenchCashWaterlineService waterlineService;
    @Mock private WebhookNotifyService webhookNotifyService;
    @Mock private AutomationEventService eventServiceMock;
    @Mock private AuditLogService auditLogService;
    @Mock private DepreciationService depreciationService;
    @Mock private InvService invServiceMock;

    @Mock private InvItemMapper invItemMapper;
    @Mock private InvRentalMapper invRentalMapper;
    @Mock private InvMovementMapper invMovementMapper;
    @Mock private InvDamageMapper invDamageMapper;
    @Mock private InvCompPriceMapper invCompPriceMapper;
    @Mock private InvCompanyMapper invCompanyMapper;
    @Mock private FileObjectMapper fileObjectMapper;
    @Mock private PayProofService payProofService;

    private AutomationEngineService engineService;
    private AutomationEventService realEventService;
    private InvService realInvService;

    @BeforeEach
    void setUp() {
        engineService = new AutomationEngineService(
                ruleMapper, channelMapper, logMapper, bankStatementMapper,
                rentBillMapper, contractMapper, customerMapper, pcMapper,
                pcTermMapper, spAllocMapper, projectMapper, assetMapper,
                overdueCaseMapper, taskService, waterlineService,
                webhookNotifyService, eventServiceMock, auditLogService);
        ReflectionTestUtils.setField(engineService, "depreciationService", depreciationService);
        ReflectionTestUtils.setField(engineService, "assetDepreciationLineMapper", deprLineMapper);
        ReflectionTestUtils.setField(engineService, "invService", invServiceMock);

        realEventService = new AutomationEventService(
                ruleMapper, logMapper, projectMapper, customerMapper,
                pcMapper, assetMapper, assetService, rentBillMapper, contractMapper);
        ReflectionTestUtils.setField(realEventService, "contractAssetMapper", contractAssetMapper);

        realInvService = new InvService(
                invItemMapper, invRentalMapper, invMovementMapper, invDamageMapper,
                invCompPriceMapper, invCompanyMapper, customerMapper, contractMapper,
                fileObjectMapper, auditLogService, payProofService);
        ReflectionTestUtils.setField(realInvService, "assetMapper", assetMapper);
        ReflectionTestUtils.setField(realInvService, "assetDepreciationLineMapper", deprLineMapper);

        UserContext.set(new CurrentUser(1L, "老板", "老板", 1L));
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void monthlyAutoDepreciation_runsAndPushesSummary() {
        AutomationRule rule = new AutomationRule();
        rule.setId(12L);
        rule.setRuleKey("monthly_auto_depreciation");
        rule.setRuleName("资产月度自动折旧与账面净值通报");
        rule.setEnabled(1);
        rule.setTargetRole("财务");
        when(ruleMapper.selectOne(any())).thenReturn(rule);

        VoucherDtos.DepreciationRunResult deprRes = new VoucherDtos.DepreciationRunResult();
        deprRes.setPeriod(LocalDate.now().toString().substring(0, 7));
        deprRes.setAssetsScanned(2);
        deprRes.setLinesGenerated(2);
        deprRes.setVouchersPosted(2);
        deprRes.setTotalDepr(new BigDecimal("4250.00"));
        when(depreciationService.runMonthlyDepreciation(any(LocalDate.class))).thenReturn(deprRes);

        AssetDepreciationLine l1 = new AssetDepreciationLine();
        l1.setAssetId(10L);
        l1.setDeprAmount(new BigDecimal("2500.00"));
        l1.setBookValueAfter(new BigDecimal("297500.00"));
        AssetDepreciationLine l2 = new AssetDepreciationLine();
        l2.setAssetId(11L);
        l2.setDeprAmount(new BigDecimal("1750.00"));
        l2.setBookValueAfter(new BigDecimal("198250.00"));
        when(deprLineMapper.selectList(any())).thenReturn(Arrays.asList(l1, l2));
        when(webhookNotifyService.pushToRole(eq("财务"), contains("折旧"), anyString())).thenReturn(1);

        AutomationDtos.RunResult res = engineService.runRule("monthly_auto_depreciation", "CRON", false);

        assertEquals("SUCCESS", res.getStatus());
        assertEquals(2, res.getAffectedCount());
        assertEquals(1, res.getPushedCount());
        assertTrue(res.getSummary().contains("4250.00"));
        assertTrue(res.getPreviewText().contains("495750.00"));
        verify(depreciationService).runMonthlyDepreciation(any(LocalDate.class));
        verify(webhookNotifyService).pushToRole(eq("财务"), contains("折旧"), contains("4250.00"));
    }

    @Test
    void assetHealthAndInvScan_scansLongTermAndShortTermWithoutDuplication() {
        AutomationRule rule = new AutomationRule();
        rule.setId(13L);
        rule.setRuleKey("asset_health_and_inv_scan");
        rule.setRuleName("长租资产与库房短租每日健康巡检");
        rule.setEnabled(1);
        rule.setLeadDays(30);
        rule.setThresholdAmount(new BigDecimal("30"));
        rule.setTargetRole("业务");
        when(ruleMapper.selectOne(any())).thenReturn(rule);

        // 长租 1：闲置 45 天
        Asset idleAsset = new Asset();
        idleAsset.setId(101L);
        idleAsset.setSerialNo("AS-IDLE-01");
        idleAsset.setCategory("货架");
        idleAsset.setStatus("收回待处置");
        idleAsset.setUpdateTime(LocalDateTime.now().minusDays(45));

        // 长租 2：合同 10 天后到期
        Asset expAsset = new Asset();
        expAsset.setId(102L);
        expAsset.setSerialNo("AS-EXP-02");
        expAsset.setCategory("货架");
        expAsset.setStatus("在租");
        expAsset.setContractId(201L);
        expAsset.setCurrentHolderCustomerId(301L);

        Contract c = new Contract();
        c.setId(201L);
        c.setNo("CT-EXP-01");
        c.setStartDate(LocalDate.now().minusMonths(12).plusDays(11));
        c.setTermMonths(12);
        Customer cust = new Customer();
        cust.setId(301L);
        cust.setName("广东云山供应链科技有限公司");

        when(assetMapper.selectList(any())).thenReturn(Arrays.asList(idleAsset, expAsset));
        when(contractMapper.selectById(201L)).thenReturn(c);
        when(customerMapper.selectById(301L)).thenReturn(cust);

        // 库房短租：1 条短租逾期 + 1 条长租标记提醒（应被跳过避免重复）
        InvDtos.Overview invOv = new InvDtos.Overview();
        invOv.setItemCount(2);
        invOv.setTotalQty(20);
        invOv.setRentedQty(5);
        InvDtos.Reminder shortRem = new InvDtos.Reminder();
        shortRem.setSource("short_term");
        shortRem.setType("设备逾期");
        shortRem.setLevel("danger");
        shortRem.setTitle("测试客户 · 播种墙 逾期 3 天未归还");
        shortRem.setRentalId(901L);
        shortRem.setDate(LocalDate.now().minusDays(3));
        InvDtos.Reminder dupLongRem = new InvDtos.Reminder();
        dupLongRem.setSource("long_term");
        dupLongRem.setType("长租到期预警");
        dupLongRem.setLevel("warning");
        dupLongRem.setAssetId(102L);
        invOv.setReminders(Arrays.asList(shortRem, dupLongRem));
        when(invServiceMock.overview()).thenReturn(invOv);
        when(webhookNotifyService.pushToRole(eq("业务"), contains("巡检"), anyString())).thenReturn(1);

        AutomationDtos.RunResult res = engineService.runRule("asset_health_and_inv_scan", "MANUAL", true);

        assertEquals("SUCCESS", res.getStatus());
        assertEquals(3, res.getAffectedCount()); // 1 长租闲置 + 1 长租临期 + 1 短租逾期（不重复计数）
        assertEquals(1, res.getPushedCount());
        assertTrue(res.getSummary().contains("长租闲置预警 1 项"));
        assertTrue(res.getSummary().contains("长租临期 1 项"));
        assertTrue(res.getSummary().contains("库房短租提醒 1 项"));
        verify(taskService, times(3)).systemDispatch(anyString(), anyString(), eq("业务"), anyString(), anyLong(), any(), anyString());
    }

    @Test
    void onContractSigned_autoCreatesEngineeringKitAndBackfillsProject() {
        AutomationRule cascade = new AutomationRule();
        cascade.setRuleKey("event_lifecycle_cascade");
        cascade.setEnabled(1);
        when(ruleMapper.selectOne(any())).thenReturn(cascade);

        Contract c = new Contract();
        c.setId(501L);
        c.setNo("CT-AUTO-KIT-01");
        c.setCustomerId(7L);
        c.setFinalDealPrice(new BigDecimal("350000.00"));
        c.setMonthRent(new BigDecimal("11500.00"));
        c.setTermMonths(36);
        c.setStartDate(LocalDate.of(2026, 12, 1));

        Customer cust = new Customer();
        cust.setId(7L);
        cust.setName("云山物流");
        when(customerMapper.selectById(7L)).thenReturn(cust);

        PurchaseContract pc = new PurchaseContract();
        pc.setId(601L);
        pc.setSupplierId(6L);
        pc.setTotalAmount(new BigDecimal("300000.00"));
        pc.setWarrantyYears(5);
        pc.setPalletSlots(2200);
        when(pcMapper.selectOne(any())).thenReturn(pc);

        when(projectMapper.selectOne(any())).thenReturn(null);
        when(contractAssetMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(assetMapper.selectOne(any())).thenReturn(null);
        when(assetService.create(any(AssetSaveRequest.class))).thenReturn(888L);

        realEventService.onContractSigned(c);

        ArgumentCaptor<AssetSaveRequest> reqCap = ArgumentCaptor.forClass(AssetSaveRequest.class);
        verify(assetService).create(reqCap.capture());
        assertEquals("工程套装", reqCap.getValue().getAssetMode());
        assertEquals(new BigDecimal("300000.00"), reqCap.getValue().getPurchasePrice());
        assertEquals(LocalDate.of(2031, 12, 1), reqCap.getValue().getWarrantyEndDate());
        assertEquals(2200, reqCap.getValue().getPalletSlots());

        verify(contractAssetMapper).insert(any(ContractAsset.class));
        verify(assetService).markRented(888L, 7L, 501L);
        ArgumentCaptor<Project> prjCap = ArgumentCaptor.forClass(Project.class);
        verify(projectMapper).updateById(prjCap.capture());
        assertEquals(888L, prjCap.getValue().getPrimaryAssetId());
    }

    @Test
    void onContractSigned_skipsAutoAssetWhenAlreadyLinked() {
        AutomationRule cascade = new AutomationRule();
        cascade.setRuleKey("event_lifecycle_cascade");
        cascade.setEnabled(1);
        when(ruleMapper.selectOne(any())).thenReturn(cascade);

        Contract c = new Contract();
        c.setId(502L);
        c.setNo("CT-EXISTING-01");
        c.setCustomerId(7L);

        Project existingPrj = new Project();
        existingPrj.setId(91L);
        existingPrj.setRentContractId(502L);
        when(projectMapper.selectOne(any())).thenReturn(existingPrj);

        ContractAsset existingLink = new ContractAsset();
        existingLink.setContractId(502L);
        existingLink.setAssetId(777L);
        when(contractAssetMapper.selectList(any())).thenReturn(Collections.singletonList(existingLink));

        realEventService.onContractSigned(c);

        verify(assetService, never()).create(any());
        verify(contractAssetMapper, never()).insert(any());
        assertEquals(777L, existingPrj.getPrimaryAssetId());
        verify(projectMapper).updateById(existingPrj);
    }

    @Test
    void invOverview_aggregatesLeaseAssetsAndMasksCostForLp() {
        when(invItemMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(invRentalMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(invDamageMapper.selectList(any())).thenReturn(Collections.emptyList());

        Asset a = new Asset();
        a.setId(10L);
        a.setSerialNo("AS20261126001");
        a.setCategory("货架");
        a.setAssetMode("工程套装");
        a.setModel("重型横梁货架");
        a.setStatus("在租");
        a.setPurchasePrice(new BigDecimal("300000.00"));
        a.setContractId(6L);
        a.setCurrentHolderCustomerId(7L);
        when(assetMapper.selectList(any())).thenReturn(Collections.singletonList(a));

        AssetDepreciationLine dl = new AssetDepreciationLine();
        dl.setAssetId(10L);
        dl.setPeriodNo(1);
        dl.setBookValueAfter(new BigDecimal("295000.00"));
        when(deprLineMapper.selectList(any())).thenReturn(Collections.singletonList(dl));

        Contract ct = new Contract();
        ct.setId(6L);
        ct.setNo("YAOSHI-2026001");
        ct.setStartDate(LocalDate.now());
        ct.setTermMonths(36);
        when(contractMapper.selectBatchIds(any())).thenReturn(Collections.singletonList(ct));

        Customer cu = new Customer();
        cu.setId(7L);
        cu.setName("广东云山供应链科技有限公司");
        when(customerMapper.selectBatchIds(any())).thenReturn(Collections.singletonList(cu));

        // 1) 老板视角：可见集采原值与账面净值
        UserContext.set(new CurrentUser(1L, "老板", "老板", 1L));
        InvDtos.Overview bossOv = realInvService.overview();
        assertNotNull(bossOv.getLeaseAssets());
        assertEquals(1, bossOv.getLeaseAssets().getTotalCount());
        assertEquals(new BigDecimal("100.0"), bossOv.getLeaseAssets().getUtilizationRate());
        assertEquals(new BigDecimal("300000.00"), bossOv.getLeaseAssets().getOriginalTotal());
        assertEquals(new BigDecimal("295000.00"), bossOv.getLeaseAssets().getBookValueTotal());
        assertEquals(new BigDecimal("5000.00"), bossOv.getLeaseAssets().getAccumulatedDepreciation());

        // 2) LP 视角：严格脱敏，原值/净值/折旧全为 null
        UserContext.set(new CurrentUser(9L, "投资人", "LP", 1L));
        InvDtos.Overview lpOv = realInvService.overview();
        assertNotNull(lpOv.getLeaseAssets());
        assertEquals(1, lpOv.getLeaseAssets().getTotalCount());
        assertNull(lpOv.getLeaseAssets().getOriginalTotal());
        assertNull(lpOv.getLeaseAssets().getBookValueTotal());
        assertNull(lpOv.getLeaseAssets().getAccumulatedDepreciation());
        assertNull(lpOv.getLeaseAssets().getItems().get(0).getPurchasePrice());
        assertNull(lpOv.getLeaseAssets().getItems().get(0).getBookValue());
    }
}
