package top.aole.rent.modules.automation;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import top.aole.rent.common.audit.AuditLogService;
import top.aole.rent.modules.asset.dto.AssetSaveRequest;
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
import top.aole.rent.modules.billing.domain.RentBill;
import top.aole.rent.modules.billing.mapper.OverdueCaseMapper;
import top.aole.rent.modules.billing.mapper.RentBillMapper;
import top.aole.rent.modules.contract.domain.Contract;
import top.aole.rent.modules.contract.mapper.ContractAssetMapper;
import top.aole.rent.modules.contract.mapper.ContractMapper;
import top.aole.rent.modules.contract.service.ContractService;
import top.aole.rent.modules.customer.domain.Customer;
import top.aole.rent.modules.customer.mapper.CustomerMapper;
import top.aole.rent.modules.finance.service.VoucherService;
import top.aole.rent.modules.pcontract.domain.PurchaseContract;
import top.aole.rent.modules.pcontract.mapper.PurchaseContractMapper;
import top.aole.rent.modules.pcontract.mapper.PurchaseContractTermMapper;
import top.aole.rent.modules.pcontract.mapper.SupplierPaymentAllocMapper;
import top.aole.rent.modules.project.mapper.ProjectMapper;
import top.aole.rent.modules.rule.service.RuleConfigService;
import top.aole.rent.modules.task.service.TaskService;
import top.aole.rent.modules.transfer.domain.TransferOrder;
import top.aole.rent.modules.transfer.dto.TransferDtos;
import top.aole.rent.modules.transfer.mapper.TransferOrderLineMapper;
import top.aole.rent.modules.transfer.mapper.TransferOrderMapper;
import top.aole.rent.modules.transfer.service.TransferService;
import top.aole.rent.modules.workbench.service.WorkbenchCashWaterlineService;

import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * V136 正式履约合同对齐单元测试：
 * 1) 二手设备销售专票号、开票日期与《二手设备所有权转移确认书》签署状态补录；
 * 2) 逾期 T+30 催款函自动升级为「T+30解约收回预警」并计算 20% 未履行期租金合理损失上限及收款账户；
 * 3) 播种墙合同签约自动建档为单机设备（1年质保、采购原值 vs 评估原值分离）。
 */
class FormalContractV136Test {

    @Test
    void transferService_updateDeliveryInvoice_persistsSecondHandInvoiceAndConfirmation() {
        TransferOrderMapper orderMapper = mock(TransferOrderMapper.class);
        TransferOrderLineMapper lineMapper = mock(TransferOrderLineMapper.class);
        ContractMapper contractMapper = mock(ContractMapper.class);
        ContractAssetMapper contractAssetMapper = mock(ContractAssetMapper.class);
        ContractService contractService = mock(ContractService.class);
        AssetService assetService = mock(AssetService.class);
        VoucherService voucherService = mock(VoucherService.class);
        RuleConfigService rules = mock(RuleConfigService.class);
        AuditLogService auditLogService = mock(AuditLogService.class);
        AssetMapper assetMapper = mock(AssetMapper.class);
        CustomerMapper customerMapper = mock(CustomerMapper.class);

        TransferService svc = new TransferService(
                orderMapper, lineMapper, contractMapper, contractAssetMapper,
                contractService, assetService, voucherService, rules,
                auditLogService, assetMapper, customerMapper);

        TransferOrder existing = new TransferOrder();
        existing.setId(88L);
        existing.setNo("TR-BZ-20290930");
        existing.setType("转让");
        existing.setStatus("已完成");
        existing.setIsDeleted(0);
        when(orderMapper.selectById(88L)).thenReturn(existing);

        TransferDtos.DeliveryInvoiceRequest req = new TransferDtos.DeliveryInvoiceRequest();
        req.setInvoiceNo("29442000001234567890");
        req.setInvoiceDate(LocalDate.of(2029, 10, 12));
        req.setInvoiceType("二手设备销售专票");
        req.setConfirmationSigned(true);
        req.setRemark("已收齐5%残值款12929.87元");

        TransferDtos.TransferItem item = svc.updateDeliveryInvoice(88L, req);

        assertEquals("29442000001234567890", item.getInvoiceNo());
        assertEquals(LocalDate.of(2029, 10, 12), item.getInvoiceDate());
        assertEquals("二手设备销售专票", item.getInvoiceType());
        assertEquals(Boolean.TRUE, item.getConfirmationSigned());
        verify(orderMapper).updateById(existing);
        verify(auditLogService).record(eq("登记买断二手专票与过户确认书"), eq("transfer_order"), eq(88L), any(), contains("已签署"));
    }

    @Test
    void collectionNotices_tPlus30EscalatesToTerminationWarningWith20PctLossCap() {
        RentBillMapper rentBillMapper = mock(RentBillMapper.class);
        ContractMapper contractMapper = mock(ContractMapper.class);
        CustomerMapper customerMapper = mock(CustomerMapper.class);

        AutomationEngineService engine = new AutomationEngineService(
                mock(AutomationRuleMapper.class),
                mock(NotifyChannelMapper.class),
                mock(AutomationLogMapper.class),
                mock(BankStatementMapper.class),
                rentBillMapper,
                contractMapper,
                customerMapper,
                mock(PurchaseContractMapper.class),
                mock(PurchaseContractTermMapper.class),
                mock(SupplierPaymentAllocMapper.class),
                mock(ProjectMapper.class),
                mock(AssetMapper.class),
                mock(OverdueCaseMapper.class),
                mock(TaskService.class),
                mock(WorkbenchCashWaterlineService.class),
                mock(WebhookNotifyService.class),
                mock(AutomationEventService.class),
                mock(AuditLogService.class)
        );

        Contract c = new Contract();
        c.setId(101L);
        c.setNo("YAOSHI-播种墙租赁-2026001");
        c.setCustomerId(201L);
        c.setTermMonths(36);
        c.setMonthRent(new BigDecimal("9251.23"));
        c.setOverdueDailyRate(new BigDecimal("0.0005"));
        when(contractMapper.selectById(101L)).thenReturn(c);

        Customer cust = new Customer();
        cust.setId(201L);
        cust.setName("广东云山供应链科技有限公司");
        when(customerMapper.selectById(201L)).thenReturn(cust);

        RentBill bill = new RentBill();
        bill.setId(301L);
        bill.setContractId(101L);
        bill.setPeriodNo(10);
        bill.setDueDate(LocalDate.now().minusDays(35));
        bill.setAmount(new BigDecimal("9251.23"));
        bill.setReceivedAmount(BigDecimal.ZERO);
        bill.setStatus("逾期");
        when(rentBillMapper.selectList(any())).thenReturn(Collections.singletonList(bill));

        List<AutomationDtos.CollectionNotice> notices = engine.listCollectionNotices(null);

        assertEquals(1, notices.size());
        AutomationDtos.CollectionNotice n = notices.get(0);
        assertEquals("T+30解约收回预警", n.getLevel());
        assertTrue(n.getNoticeText().contains("第3.4条及第7.1条"));
        assertTrue(n.getNoticeText().contains("丧失期末5%优先购买权"));
        // 剩余 26 期 × 9251.23 × 20% = 48106.40
        assertTrue(n.getNoticeText().contains("48,106.40") || n.getNoticeText().contains("48106.40"));
    }

    @Test
    void automationEventService_sorterContractAutoCreatesSingleUnitAssetWith1YearWarranty() throws Exception {
        AutomationRuleMapper ruleMapper = mock(AutomationRuleMapper.class);
        AutomationLogMapper logMapper = mock(AutomationLogMapper.class);
        ProjectMapper projectMapper = mock(ProjectMapper.class);
        CustomerMapper customerMapper = mock(CustomerMapper.class);
        PurchaseContractMapper pcMapper = mock(PurchaseContractMapper.class);
        AssetMapper assetMapper = mock(AssetMapper.class);
        AssetService assetService = mock(AssetService.class);
        RentBillMapper rentBillMapper = mock(RentBillMapper.class);
        ContractMapper contractMapper = mock(ContractMapper.class);
        ContractAssetMapper contractAssetMapper = mock(ContractAssetMapper.class);

        AutomationEventService eventService = new AutomationEventService(
                ruleMapper, logMapper, projectMapper, customerMapper, pcMapper,
                assetMapper, assetService, rentBillMapper, contractMapper);
        Field f = AutomationEventService.class.getDeclaredField("contractAssetMapper");
        f.setAccessible(true);
        f.set(eventService, contractAssetMapper);

        AutomationRule rule = new AutomationRule();
        rule.setRuleKey(AutomationEventService.RULE_CASCADE);
        rule.setEnabled(1);
        when(ruleMapper.selectOne(any())).thenReturn(rule);

        Customer cust = new Customer();
        cust.setId(201L);
        cust.setName("广东云山供应链科技有限公司");
        when(customerMapper.selectById(201L)).thenReturn(cust);

        PurchaseContract pc = new PurchaseContract();
        pc.setId(501L);
        pc.setTotalAmount(new BigDecimal("222662.47"));
        when(pcMapper.selectOne(any())).thenReturn(pc);

        when(contractAssetMapper.selectOne(any())).thenReturn(null);
        when(assetMapper.selectOne(any())).thenReturn(null);
        when(assetService.create(any())).thenReturn(9001L);

        Contract c = new Contract();
        c.setId(101L);
        c.setNo("YAOSHI-播种墙租赁-2026001");
        c.setCustomerId(201L);
        c.setFinalDealPrice(new BigDecimal("258597.33"));
        c.setMonthRent(new BigDecimal("9251.23"));
        c.setTermMonths(36);
        c.setEndTransferPrice(new BigDecimal("12929.87"));
        c.setStartDate(LocalDate.of(2026, 10, 1));

        eventService.onContractSigned(c);

        ArgumentCaptor<AssetSaveRequest> captor = ArgumentCaptor.forClass(AssetSaveRequest.class);
        verify(assetService).create(captor.capture());
        AssetSaveRequest req = captor.getValue();
        assertEquals("播种墙", req.getCategory());
        assertEquals("单机设备", req.getAssetMode());
        assertEquals(Integer.valueOf(1), req.getWarrantyYears());
        assertEquals(LocalDate.of(2027, 10, 1), req.getWarrantyEndDate());
        assertEquals(new BigDecimal("222662.47"), req.getPurchasePrice());
        assertEquals(new BigDecimal("258597.33"), req.getMarketPrice());
    }
}
