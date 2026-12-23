package top.aole.rent.modules.workbench.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import top.aole.rent.common.audit.AuditLogService;
import top.aole.rent.common.exception.BizException;
import top.aole.rent.modules.asset.domain.Asset;
import top.aole.rent.modules.asset.mapper.AssetMapper;
import top.aole.rent.modules.automation.domain.BankStatement;
import top.aole.rent.modules.automation.mapper.BankStatementMapper;
import top.aole.rent.modules.billing.domain.OverdueCase;
import top.aole.rent.modules.billing.domain.RentBill;
import top.aole.rent.modules.billing.mapper.OverdueCaseMapper;
import top.aole.rent.modules.billing.mapper.RentBillMapper;
import top.aole.rent.modules.contract.domain.Contract;
import top.aole.rent.modules.contract.domain.ContractAsset;
import top.aole.rent.modules.contract.mapper.ContractAssetMapper;
import top.aole.rent.modules.contract.mapper.ContractMapper;
import top.aole.rent.modules.customer.domain.Customer;
import top.aole.rent.modules.customer.mapper.CustomerMapper;
import top.aole.rent.modules.finance.domain.Voucher;
import top.aole.rent.modules.finance.mapper.VoucherMapper;
import top.aole.rent.modules.pcontract.domain.PurchaseContract;
import top.aole.rent.modules.pcontract.domain.PurchaseInvoice;
import top.aole.rent.modules.pcontract.domain.SupplierPayment;
import top.aole.rent.modules.pcontract.mapper.PurchaseContractMapper;
import top.aole.rent.modules.pcontract.mapper.PurchaseInvoiceMapper;
import top.aole.rent.modules.pcontract.mapper.SupplierPaymentMapper;
import top.aole.rent.modules.project.domain.Project;
import top.aole.rent.modules.project.mapper.ProjectMapper;
import top.aole.rent.modules.supplier.domain.Supplier;
import top.aole.rent.modules.supplier.mapper.SupplierMapper;
import top.aole.rent.modules.workbench.dto.WorkbenchWaterlineDtos;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 自测演练数据安全清场工具（P3）：
 * <ul>
 *   <li>严格只匹配名称含「【自测演练】」或编号含「DEMO-B1 / CT-DEMO / PC-DEMO」的演练测试记录；</li>
 *   <li>绝不触碰任何真实客户、真实供应商、供应商考察记录或正式业务单据；</li>
 *   <li>默认仅提供只读预览，执行清场须人工输入二次确认口令 {@code 确认清理自测数据}。</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class DemoCleanupService {

    public static final String CONFIRM_PHRASE = "确认清理自测数据";
    private static final String DEMO_TAG = "【自测演练】";

    private final CustomerMapper customerMapper;
    private final SupplierMapper supplierMapper;
    private final ContractMapper contractMapper;
    private final ContractAssetMapper contractAssetMapper;
    private final PurchaseContractMapper pcMapper;
    private final SupplierPaymentMapper spMapper;
    private final PurchaseInvoiceMapper piMapper;
    private final ProjectMapper projectMapper;
    private final AssetMapper assetMapper;
    private final RentBillMapper rentBillMapper;
    private final OverdueCaseMapper overdueCaseMapper;
    private final BankStatementMapper bankStatementMapper;
    private final VoucherMapper voucherMapper;
    private final AuditLogService auditLogService;

    private static class Scope {
        List<Customer> customers = new ArrayList<>();
        List<Supplier> suppliers = new ArrayList<>();
        List<Contract> contracts = new ArrayList<>();
        List<PurchaseContract> pcs = new ArrayList<>();
        List<Project> projects = new ArrayList<>();
        List<Asset> assets = new ArrayList<>();
        List<RentBill> bills = new ArrayList<>();
        List<SupplierPayment> payments = new ArrayList<>();
        List<PurchaseInvoice> invoices = new ArrayList<>();
        List<BankStatement> statements = new ArrayList<>();
        List<Voucher> vouchers = new ArrayList<>();
    }

    /** 只读预览待清理的自测演练记录（绝不修改数据库）。 */
    public WorkbenchWaterlineDtos.DemoCleanupPreview preview() {
        Scope s = scanDemoScope();
        WorkbenchWaterlineDtos.DemoCleanupPreview p = new WorkbenchWaterlineDtos.DemoCleanupPreview();
        p.setCustomerCount(s.customers.size());
        p.setSupplierCount(s.suppliers.size());
        p.setContractCount(s.contracts.size());
        p.setPurchaseContractCount(s.pcs.size());
        p.setProjectCount(s.projects.size());
        p.setAssetCount(s.assets.size());
        p.setRentBillCount(s.bills.size());
        p.setBankStatementCount(s.statements.size());
        p.setVoucherCount(s.vouchers.size());
        p.setTotalCount(s.customers.size() + s.suppliers.size() + s.contracts.size() + s.pcs.size()
                + s.projects.size() + s.assets.size() + s.bills.size() + s.statements.size() + s.vouchers.size());

        for (Customer c : s.customers) p.getSampleItems().add("客户：" + c.getName());
        for (Supplier sp : s.suppliers) p.getSampleItems().add("供应商：" + sp.getName());
        for (Contract ct : s.contracts) p.getSampleItems().add("租赁合同：" + ct.getNo());
        for (PurchaseContract pc : s.pcs) p.getSampleItems().add("采购合同：" + pc.getContractNo());
        for (Project prj : s.projects) p.getSampleItems().add("项目：" + prj.getProjectNo() + " · " + prj.getName());
        for (Asset a : s.assets) p.getSampleItems().add("资产：" + a.getSerialNo() + "（" + a.getModel() + "）");
        if (s.bills.size() > 0) p.getSampleItems().add("收租单：" + s.bills.size() + " 笔");
        if (s.statements.size() > 0) p.getSampleItems().add("银行流水：" + s.statements.size() + " 笔");
        if (s.vouchers.size() > 0) p.getSampleItems().add("会计凭证：" + s.vouchers.size() + " 张");

        p.setSafetyNote("安全承诺：仅匹配带「【自测演练】」或「DEMO」测试标记的孤立演练数据，绝对不会触碰真实客户档案、真实供应商档案或供应商考察记录。");
        return p;
    }

    /** 二次口令确认后，按依赖顺序安全清理隔离的自测演练记录。 */
    @Transactional(rollbackFor = Exception.class)
    public WorkbenchWaterlineDtos.DemoCleanupResult execute(String confirmText) {
        if (!CONFIRM_PHRASE.equals(confirmText == null ? "" : confirmText.trim())) {
            throw new BizException(400, "请输入完整确认口令：" + CONFIRM_PHRASE);
        }
        Scope s = scanDemoScope();
        WorkbenchWaterlineDtos.DemoCleanupResult res = new WorkbenchWaterlineDtos.DemoCleanupResult();
        int cleaned = 0;

        // 1. 凭证逻辑作废/删除（全局 logic-delete-field 下必须调 deleteById 才能落库 is_deleted=1）
        for (Voucher v : s.vouchers) {
            v.setIsDeleted(1);
            voucherMapper.deleteById(v.getId());
            cleaned++;
        }
        if (!s.vouchers.isEmpty()) res.getDetails().add("清理演练凭证 " + s.vouchers.size() + " 张");

        // 2. 银行流水
        for (BankStatement st : s.statements) {
            st.setIsDeleted(1);
            bankStatementMapper.deleteById(st.getId());
            cleaned++;
        }
        if (!s.statements.isEmpty()) res.getDetails().add("清理演练银行流水 " + s.statements.size() + " 条");

        // 3. 收租单与关联逾期案
        Set<Long> billIds = new HashSet<>();
        for (RentBill b : s.bills) {
            billIds.add(b.getId());
            b.setIsDeleted(1);
            rentBillMapper.deleteById(b.getId());
            cleaned++;
        }
        if (!billIds.isEmpty()) {
            List<OverdueCase> ocs = overdueCaseMapper.selectList(new LambdaQueryWrapper<OverdueCase>()
                    .in(OverdueCase::getRentBillId, billIds)
                    .eq(OverdueCase::getIsDeleted, 0));
            for (OverdueCase oc : ocs) {
                oc.setIsDeleted(1);
                overdueCaseMapper.deleteById(oc.getId());
            }
            res.getDetails().add("清理演练收租单 " + s.bills.size() + " 笔（含关联逾期案 " + ocs.size() + " 件）");
        }

        // 4. 采购付款/进项发票/采购合同
        for (SupplierPayment p : s.payments) {
            p.setStatus("撤销");
            spMapper.updateById(p);
        }
        for (PurchaseInvoice inv : s.invoices) {
            inv.setStatus("作废");
            piMapper.updateById(inv);
        }
        for (PurchaseContract pc : s.pcs) {
            pc.setStatus("作废");
            pcMapper.updateById(pc);
            pcMapper.deleteById(pc.getId());
            cleaned++;
        }
        if (!s.pcs.isEmpty()) res.getDetails().add("清理演练采购合同 " + s.pcs.size() + " 份");

        // 5. 项目
        for (Project prj : s.projects) {
            prj.setIsDeleted(1);
            projectMapper.deleteById(prj.getId());
            cleaned++;
        }
        if (!s.projects.isEmpty()) res.getDetails().add("清理演练项目 " + s.projects.size() + " 个");

        // 6. 租赁合同与合同-资产关联
        Set<Long> ctIds = new HashSet<>();
        for (Contract c : s.contracts) {
            ctIds.add(c.getId());
            c.setIsDeleted(1);
            contractMapper.deleteById(c.getId());
            cleaned++;
        }
        if (!ctIds.isEmpty()) {
            List<ContractAsset> links = contractAssetMapper.selectList(new LambdaQueryWrapper<ContractAsset>()
                    .in(ContractAsset::getContractId, ctIds));
            for (ContractAsset ca : links) {
                contractAssetMapper.deleteById(ca.getId());
            }
            res.getDetails().add("清理演练租赁合同 " + s.contracts.size() + " 份");
        }

        // 7. 演练资产
        for (Asset a : s.assets) {
            a.setIsDeleted(1);
            assetMapper.deleteById(a.getId());
            cleaned++;
        }
        if (!s.assets.isEmpty()) res.getDetails().add("清理演练设备资产 " + s.assets.size() + " 台/套");

        // 8. 演练客户与供应商（绝不涉及真实客户与供应商）
        for (Customer c : s.customers) {
            c.setIsDeleted(1);
            customerMapper.deleteById(c.getId());
            cleaned++;
        }
        if (!s.customers.isEmpty()) res.getDetails().add("清理演练客户 " + s.customers.size() + " 家");

        for (Supplier sp : s.suppliers) {
            sp.setIsDeleted(1);
            supplierMapper.deleteById(sp.getId());
            cleaned++;
        }
        if (!s.suppliers.isEmpty()) res.getDetails().add("清理演练供应商 " + s.suppliers.size() + " 家");

        res.setTotalCleaned(cleaned);
        auditLogService.record("清理自测演练数据", "demo_cleanup", 0L, AuditLogService.EXECUTED,
                "共安全清理 " + cleaned + " 条隔离自测记录：" + String.join("；", res.getDetails()));
        return res;
    }

    private Scope scanDemoScope() {
        Scope s = new Scope();

        // 1. 仅匹配名称含【自测演练】的客户与供应商
        Set<Long> demoCustIds = new HashSet<>();
        for (Customer c : customerMapper.selectList(new LambdaQueryWrapper<Customer>().eq(Customer::getIsDeleted, 0))) {
            if (containsDemoTag(c.getName())) {
                s.customers.add(c);
                demoCustIds.add(c.getId());
            }
        }
        Set<Long> demoSupIds = new HashSet<>();
        for (Supplier sp : supplierMapper.selectList(new LambdaQueryWrapper<Supplier>().eq(Supplier::getIsDeleted, 0))) {
            if (containsDemoTag(sp.getName())) {
                s.suppliers.add(sp);
                demoSupIds.add(sp.getId());
            }
        }

        // 2. 租赁合同：属于演练客户 或 编号带 DEMO
        Set<Long> demoCtIds = new HashSet<>();
        for (Contract ct : contractMapper.selectList(new LambdaQueryWrapper<Contract>().eq(Contract::getIsDeleted, 0))) {
            if (demoCustIds.contains(ct.getCustomerId()) || isDemoCode(ct.getNo())) {
                s.contracts.add(ct);
                demoCtIds.add(ct.getId());
            }
        }

        // 3. 采购合同：属于演练供应商 / 关联演练租赁合同 / 编号带 DEMO
        Set<Long> demoPcIds = new HashSet<>();
        for (PurchaseContract pc : pcMapper.selectList(new LambdaQueryWrapper<>())) {
            if (demoSupIds.contains(pc.getSupplierId())
                    || demoCtIds.contains(pc.getRentContractId())
                    || isDemoCode(pc.getContractNo())) {
                s.pcs.add(pc);
                demoPcIds.add(pc.getId());
            }
        }

        // 4. 项目
        for (Project p : projectMapper.selectList(new LambdaQueryWrapper<Project>().eq(Project::getIsDeleted, 0))) {
            if (containsDemoTag(p.getName()) || isDemoCode(p.getProjectNo())
                    || demoCtIds.contains(p.getRentContractId())
                    || demoPcIds.contains(p.getPurchaseContractId())) {
                s.projects.add(p);
            }
        }

        // 5. 资产
        for (Asset a : assetMapper.selectList(new LambdaQueryWrapper<Asset>().eq(Asset::getIsDeleted, 0))) {
            if (demoCtIds.contains(a.getContractId())
                    || demoCustIds.contains(a.getCurrentHolderCustomerId())
                    || containsDemoTag(a.getModel())
                    || containsDemoTag(a.getRemark())
                    || isDemoCode(a.getSerialNo())) {
                s.assets.add(a);
            }
        }

        // 6. 收租单 / 采购付款 / 进项发票
        Set<Long> demoBillIds = new HashSet<>();
        if (!demoCtIds.isEmpty()) {
            s.bills = rentBillMapper.selectList(new LambdaQueryWrapper<RentBill>()
                    .in(RentBill::getContractId, demoCtIds)
                    .eq(RentBill::getIsDeleted, 0));
            for (RentBill b : s.bills) demoBillIds.add(b.getId());
        }
        Set<Long> demoPayIds = new HashSet<>();
        if (!demoPcIds.isEmpty()) {
            s.payments = spMapper.selectList(new LambdaQueryWrapper<SupplierPayment>()
                    .in(SupplierPayment::getPcId, demoPcIds));
            for (SupplierPayment p : s.payments) demoPayIds.add(p.getId());
            s.invoices = piMapper.selectList(new LambdaQueryWrapper<PurchaseInvoice>()
                    .in(PurchaseInvoice::getPcId, demoPcIds));
        }

        // 7. 银行流水
        for (BankStatement st : bankStatementMapper.selectList(new LambdaQueryWrapper<BankStatement>().eq(BankStatement::getIsDeleted, 0))) {
            if (containsDemoTag(st.getCounterpartyName()) || isDemoCode(st.getMemo()) || isDemoCode(st.getBankSerial())
                    || ("RENT_BILL".equals(st.getMatchType()) && demoBillIds.contains(st.getMatchedBizId()))) {
                s.statements.add(st);
            }
        }

        // 8. 会计凭证
        for (Voucher v : voucherMapper.selectList(new LambdaQueryWrapper<Voucher>().eq(Voucher::getIsDeleted, 0))) {
            boolean hitSource = ("rent_bill".equals(v.getSourceDocType()) && demoBillIds.contains(v.getSourceDocId()))
                    || ("supplier_payment".equals(v.getSourceDocType()) && demoPayIds.contains(v.getSourceDocId()));
            if (hitSource || containsDemoTag(v.getSummary()) || isDemoCode(v.getSummary())) {
                s.vouchers.add(v);
            }
        }
        return s;
    }

    private static boolean containsDemoTag(String s) {
        return s != null && s.contains(DEMO_TAG);
    }

    private static boolean isDemoCode(String s) {
        if (s == null) return false;
        String up = s.toUpperCase(Locale.ROOT);
        return up.contains("DEMO-B1") || up.contains("CT-DEMO") || up.contains("PC-DEMO");
    }
}
