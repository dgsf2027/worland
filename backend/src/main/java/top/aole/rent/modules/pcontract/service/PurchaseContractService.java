package top.aole.rent.modules.pcontract.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import top.aole.rent.common.audit.AuditLogService;
import top.aole.rent.common.auth.CurrentUser;
import top.aole.rent.common.auth.UserContext;
import top.aole.rent.common.exception.BizException;
import top.aole.rent.modules.finance.service.VoucherService;
import top.aole.rent.modules.payproof.service.PayProofService;
import top.aole.rent.modules.pcontract.domain.PurchaseContract;
import top.aole.rent.modules.pcontract.domain.PurchaseContractTerm;
import top.aole.rent.modules.pcontract.domain.PurchaseInvoice;
import top.aole.rent.modules.pcontract.domain.SupplierPayment;
import top.aole.rent.modules.pcontract.domain.SupplierPaymentAlloc;
import top.aole.rent.modules.pcontract.dto.PcDtos;
import top.aole.rent.modules.pcontract.mapper.PurchaseContractMapper;
import top.aole.rent.modules.pcontract.mapper.PurchaseContractTermMapper;
import top.aole.rent.modules.pcontract.mapper.PurchaseInvoiceMapper;
import top.aole.rent.modules.pcontract.mapper.SupplierPaymentAllocMapper;
import top.aole.rent.modules.pcontract.mapper.SupplierPaymentMapper;
import top.aole.rent.modules.pcontract.mapper.SupplierPaymentPayableMapper;
import top.aole.rent.modules.pcontract.domain.SupplierPaymentPayable;
import top.aole.rent.modules.purchase.domain.Payable;
import top.aole.rent.modules.purchase.domain.PurchaseIn;
import top.aole.rent.modules.purchase.mapper.PayableMapper;
import top.aole.rent.modules.purchase.mapper.PurchaseInMapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import top.aole.rent.modules.supplier.domain.Supplier;
import top.aole.rent.modules.contract.domain.Contract;
import top.aole.rent.modules.contract.mapper.ContractMapper;
import top.aole.rent.modules.customer.domain.Customer;
import top.aole.rent.modules.customer.mapper.CustomerMapper;
import top.aole.rent.modules.supplier.mapper.SupplierMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 采购合同 → 付款 → 进项发票。
 * <p>付款节点属于与供应商签的采购合同;一笔银行付款可以核销多个节点;收票按合同累计,
 * 付款、收票都不得超过合同含税总价。付款必须先传回单并生成付款凭证(借应付/贷银行)。
 * 曜石为简易计税,进项税不抵扣,收票只登记不过账。
 */
@Service
@RequiredArgsConstructor
public class PurchaseContractService {

    public static final String PAYMENT_BIZ = "supplier_payment";
    public static final String CONTRACT_BIZ = "pc_contract";
    public static final String INVOICE_BIZ = "pc_invoice";
    private static final BigDecimal TOL = new BigDecimal("0.01");

    private final PurchaseContractMapper contractMapper;
    private final PurchaseContractTermMapper termMapper;
    private final SupplierPaymentMapper paymentMapper;
    private final SupplierPaymentAllocMapper allocMapper;
    private final PurchaseInvoiceMapper invoiceMapper;
    private final SupplierMapper supplierMapper;
    private final PayProofService payProofService;
    private final VoucherService voucherService;
    private final AuditLogService auditLogService;
    private final PurchaseInMapper purchaseInMapper;
    private final PayableMapper payableMapper;
    private final SupplierPaymentPayableMapper settleMapper;
    private final ContractMapper rentContractMapper;
    private final CustomerMapper customerMapper;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private top.aole.rent.modules.project.mapper.ProjectMapper projectMapper;

    // ---------------- 合同 ----------------

    @Transactional(rollbackFor = Exception.class)
    public Long create(PcDtos.CreateRequest req) {
        if (blank(req.getContractNo())) {
            throw new BizException(400, "请填写采购合同号");
        }
        if (req.getSupplierId() == null || supplierMapper.selectById(req.getSupplierId()) == null) {
            throw new BizException(400, "供应商不存在");
        }
        BigDecimal total = money(req.getTotalAmount());
        if (total.signum() <= 0) {
            throw new BizException(400, "合同含税总价须大于 0");
        }
        if (contractMapper.selectCount(new LambdaQueryWrapper<PurchaseContract>()
                .eq(PurchaseContract::getContractNo, req.getContractNo().trim())) > 0) {
            throw new BizException(400, "采购合同号已存在: " + req.getContractNo());
        }
        if (req.getTerms() == null || req.getTerms().isEmpty()) {
            throw new BizException(400, "请至少设置一个付款节点");
        }
        List<BigDecimal> amounts = new ArrayList<>();
        BigDecimal sum = BigDecimal.ZERO;
        for (PcDtos.TermInput t : req.getTerms()) {
            if (blank(t.getStageName())) {
                throw new BizException(400, "付款节点名称不能为空");
            }
            BigDecimal a;
            if (t.getAmount() != null) {
                a = money(t.getAmount());
            } else if (t.getRatio() != null) {
                a = total.multiply(t.getRatio()).setScale(2, RoundingMode.HALF_UP);
            } else {
                throw new BizException(400, "节点「" + t.getStageName() + "」须填比例或金额");
            }
            if (a.signum() <= 0) {
                throw new BizException(400, "节点「" + t.getStageName() + "」金额须大于 0");
            }
            amounts.add(a);
            sum = sum.add(a);
        }
        if (sum.subtract(total).abs().compareTo(TOL) > 0) {
            throw new BizException(400, "付款节点合计 " + sum + " 与合同总价 " + total + " 不一致");
        }
        CurrentUser u = UserContext.require();
        PurchaseContract c = new PurchaseContract();
        c.setContractNo(req.getContractNo().trim());
        c.setSupplierId(req.getSupplierId());
        c.setRentContractId(req.getRentContractId());
        c.setTotalAmount(total);
        c.setDetailSubtotal(req.getDetailSubtotal() == null ? null : money(req.getDetailSubtotal()));
        BigDecimal disc = req.getDiscountAmount() != null ? money(req.getDiscountAmount())
                : (req.getDetailSubtotal() != null ? money(req.getDetailSubtotal()).subtract(total).max(BigDecimal.ZERO) : BigDecimal.ZERO);
        c.setDiscountAmount(disc);
        c.setTaxRate(req.getTaxRate() == null ? new BigDecimal("0.13") : req.getTaxRate());
        c.setSignedDate(req.getSignedDate());
        c.setWarrantyYears(req.getWarrantyYears());
        c.setDeliveryAddress(req.getDeliveryAddress());
        c.setDeliveryContact(req.getDeliveryContact());
        c.setAcceptanceDate(req.getAcceptanceDate());
        c.setAuditPassDate(req.getAuditPassDate());
        c.setStatus("执行中");
        c.setRemark(req.getRemark());
        c.setCreateByName(u.getUserName());
        contractMapper.insert(c);
        int i = 1;
        for (PcDtos.TermInput t : req.getTerms()) {
            PurchaseContractTerm term = new PurchaseContractTerm();
            term.setPcId(c.getId());
            term.setSortNo(i);
            term.setStageName(t.getStageName().trim());
            term.setRatio(t.getRatio());
            term.setAmount(amounts.get(i - 1));
            term.setTriggerPoint(t.getTriggerPoint());
            term.setDueRule(top.aole.rent.modules.contract.service.PaymentDueDateCalculator.normalizeRule(t.getDueRule()));
            term.setDueDays(t.getDueDays() == null ? 0 : t.getDueDays());
            term.setDueDayOfMonth(t.getDueDayOfMonth());
            LocalDate base = resolveTermBaseDate(c, t.getTriggerPoint());
            term.setDueDate(t.getDueDate() != null ? t.getDueDate()
                    : top.aole.rent.modules.contract.service.PaymentDueDateCalculator.computeDueDate(
                            base, term.getDueRule(), term.getDueDays(), term.getDueDayOfMonth()));
            term.setConditionText(t.getConditionText());
            termMapper.insert(term);
            i++;
        }
        if (req.getProofFileIds() != null && !req.getProofFileIds().isEmpty()) {
            payProofService.bind(CONTRACT_BIZ, Collections.singletonList(c.getId()), "合同", req.getProofFileIds());
        }
        // 自动回写关联项目卡片的采购合同与供应商（一单到底联动 · P1）
        if (c.getRentContractId() != null && projectMapper != null) {
            List<top.aole.rent.modules.project.domain.Project> linkedProjects = projectMapper.selectList(
                    new LambdaQueryWrapper<top.aole.rent.modules.project.domain.Project>()
                            .eq(top.aole.rent.modules.project.domain.Project::getRentContractId, c.getRentContractId())
                            .eq(top.aole.rent.modules.project.domain.Project::getIsDeleted, 0));
            for (top.aole.rent.modules.project.domain.Project p : linkedProjects) {
                boolean changed = false;
                if (p.getPurchaseContractId() == null) {
                    p.setPurchaseContractId(c.getId());
                    changed = true;
                }
                if (p.getSupplierId() == null && c.getSupplierId() != null) {
                    p.setSupplierId(c.getSupplierId());
                    changed = true;
                }
                if (changed) {
                    projectMapper.updateById(p);
                }
            }
        }
        auditLogService.record("采购合同创建", "purchase_contract", c.getId(), AuditLogService.EXECUTED,
                c.getContractNo() + " 含税 " + total + " · " + req.getTerms().size() + " 个付款节点");
        return c.getId();
    }

    public List<PcDtos.ContractView> list() {
        List<PurchaseContract> cs = contractMapper.selectList(new LambdaQueryWrapper<PurchaseContract>()
                .orderByDesc(PurchaseContract::getId));
        List<PcDtos.ContractView> out = new ArrayList<>();
        for (PurchaseContract c : cs) {
            out.add(view(c));
        }
        return out;
    }

    public PcDtos.Detail detail(Long id) {
        PurchaseContract c = require(id);
        PcDtos.Detail d = new PcDtos.Detail();
        d.setContract(view(c));
        Map<Long, BigDecimal> paidByTerm = paidByTerm(id);
        List<PcDtos.TermView> tvs = new ArrayList<>();
        for (PurchaseContractTerm t : terms(id)) {
            PcDtos.TermView v = new PcDtos.TermView();
            v.setId(t.getId());
            v.setSortNo(t.getSortNo());
            v.setStageName(t.getStageName());
            v.setRatio(t.getRatio());
            v.setAmount(t.getAmount());
            BigDecimal paid = paidByTerm.getOrDefault(t.getId(), BigDecimal.ZERO);
            v.setPaid(paid);
            v.setUnpaid(t.getAmount().subtract(paid));
            v.setTriggerPoint(t.getTriggerPoint());
            v.setDueRule(t.getDueRule());
            v.setDueDays(t.getDueDays());
            v.setDueDayOfMonth(t.getDueDayOfMonth());
            v.setDueDate(t.getDueDate());
            v.setRuleDesc(t.getTriggerPoint() == null ? null
                    : top.aole.rent.modules.contract.service.PaymentDueDateCalculator.describeRule(
                            t.getTriggerPoint(), t.getDueRule(), t.getDueDays(), t.getDueDayOfMonth()));
            v.setConditionText(t.getConditionText());
            tvs.add(v);
        }
        d.setTerms(tvs);
        List<SupplierPayment> ps = paymentMapper.selectList(new LambdaQueryWrapper<SupplierPayment>()
                .eq(SupplierPayment::getPcId, id)
                .orderByAsc(SupplierPayment::getPaidDate).orderByAsc(SupplierPayment::getId));
        Map<Long, Integer> proofCount = payProofService.countMap(PAYMENT_BIZ,
                ps.stream().map(SupplierPayment::getId).collect(Collectors.toList()));
        List<PcDtos.PaymentView> pvs = new ArrayList<>();
        for (SupplierPayment p : ps) {
            PcDtos.PaymentView v = new PcDtos.PaymentView();
            v.setId(p.getId());
            v.setAmount(p.getAmount());
            v.setPaidDate(p.getPaidDate());
            v.setBankSerial(p.getBankSerial());
            v.setVoucherId(p.getVoucherId());
            v.setStatus(p.getStatus());
            v.setRemark(p.getRemark());
            v.setProofCount(proofCount.getOrDefault(p.getId(), 0));
            List<PcDtos.AllocInput> as = new ArrayList<>();
            for (SupplierPaymentAlloc a : allocMapper.selectList(new LambdaQueryWrapper<SupplierPaymentAlloc>()
                    .eq(SupplierPaymentAlloc::getPaymentId, p.getId()))) {
                PcDtos.AllocInput ai = new PcDtos.AllocInput();
                ai.setTermId(a.getTermId());
                ai.setAmount(a.getAmount());
                as.add(ai);
            }
            v.setAllocs(as);
            pvs.add(v);
        }
        d.setPayments(pvs);
        d.setPurchases(linkedPurchases(id));
        d.setContractProofCount(payProofService.countMap(CONTRACT_BIZ, Collections.singletonList(id)).getOrDefault(id, 0));
        d.setInvoices(invoiceMapper.selectList(new LambdaQueryWrapper<PurchaseInvoice>()
                .eq(PurchaseInvoice::getPcId, id)
                .orderByAsc(PurchaseInvoice::getIssueDate).orderByAsc(PurchaseInvoice::getId)));
        d.setInvoiceProofCounts(payProofService.countMap(INVOICE_BIZ,
                d.getInvoices().stream().map(PurchaseInvoice::getId).collect(Collectors.toList())));
        return d;
    }

    /** 补绑/换绑主租赁合同(先采后签场景:采购合同 8 月签、租赁合同 11 月补签后关联)。 */
    @Transactional(rollbackFor = Exception.class)
    public void bindRentContract(Long pcId, Long rentContractId) {
        PurchaseContract c = requireActive(pcId);
        if (rentContractId != null) {
            Contract rc = rentContractMapper.selectById(rentContractId);
            if (rc == null || Integer.valueOf(1).equals(rc.getIsDeleted())) {
                throw new BizException(404, "租赁合同不存在: id=" + rentContractId);
            }
        }
        contractMapper.update(null, new LambdaUpdateWrapper<PurchaseContract>()
                .eq(PurchaseContract::getId, pcId).set(PurchaseContract::getRentContractId, rentContractId));
        // 同步回填已关联但尚未绑定主合同的采购入库单
        if (rentContractId != null) {
            purchaseInMapper.update(null, new LambdaUpdateWrapper<PurchaseIn>()
                    .eq(PurchaseIn::getPcId, pcId)
                    .isNull(PurchaseIn::getContractId)
                    .set(PurchaseIn::getContractId, rentContractId));
        }
        auditLogService.record("采购合同关联主合同", "purchase_contract", pcId, AuditLogService.EXECUTED,
                c.getContractNo() + " → 主租赁合同#" + rentContractId);
    }

    /** 登记采购合同交付/过磅/安装/验收/资料审核通过日,自动按月结/次月/次次月规则重算各付款节点到期日。 */
    @Transactional(rollbackFor = Exception.class)
    public void recordAcceptance(Long pcId, PcDtos.AcceptanceRequest req) {
        PurchaseContract c = requireActive(pcId);
        if (req.getShippedDate() != null) c.setShippedDate(req.getShippedDate());
        if (req.getInstallDoneDate() != null) c.setInstallDoneDate(req.getInstallDoneDate());
        if (req.getLoadTestDate() != null) c.setLoadTestDate(req.getLoadTestDate());
        if (req.getWeighTons() != null) c.setWeighTons(req.getWeighTons());
        if (req.getPalletSlots() != null) c.setPalletSlots(req.getPalletSlots());
        if (req.getAcceptanceDate() != null) c.setAcceptanceDate(req.getAcceptanceDate());
        if (req.getAuditPassDate() != null) c.setAuditPassDate(req.getAuditPassDate());
        if (req.getWarrantyYears() != null) c.setWarrantyYears(req.getWarrantyYears());
        if (req.getDeliveryAddress() != null) c.setDeliveryAddress(req.getDeliveryAddress());
        if (req.getDeliveryContact() != null) c.setDeliveryContact(req.getDeliveryContact());

        // V139: 采购合同验收合格自动记固定资产入账与应付挂账凭证（借1601固定资产 / 贷2202应付账款），彻底闭环防2202负余额
        if (c.getAcceptanceDate() != null && c.getAssetVoucherId() == null) {
            Long vid = voucherService.postPurchaseContractAcceptance(
                    c.getId(), c.getTotalAmount(), c.getAcceptanceDate(),
                    "采购验收固定资产入账 " + c.getContractNo() + " " + c.getTotalAmount() + "元");
            if (vid != null) {
                c.setAssetVoucherId(vid);
            }
        }
        contractMapper.updateById(c);

        for (PurchaseContractTerm t : terms(pcId)) {
            LocalDate base = resolveTermBaseDate(c, t.getTriggerPoint());
            if (base != null) {
                LocalDate due = top.aole.rent.modules.contract.service.PaymentDueDateCalculator.computeDueDate(
                        base, t.getDueRule(), t.getDueDays(), t.getDueDayOfMonth());
                if (due != null) {
                    t.setDueDate(due);
                    termMapper.updateById(t);
                }
            }
        }
        auditLogService.record("采购合同验收审核", "purchase_contract", pcId, AuditLogService.EXECUTED,
                c.getContractNo() + " 过磅=" + c.getWeighTons() + "吨 验收日=" + c.getAcceptanceDate()
                        + " 审核日=" + c.getAuditPassDate()
                        + (c.getAssetVoucherId() != null ? " · 资产入账凭证#" + c.getAssetVoucherId() : ""));
    }

    /** 在线编辑/拆分采购合同付款节点（V139）：已核销节点保护金额不可低于已付额，未付节点可自由增改拆期。 */
    @Transactional(rollbackFor = Exception.class)
    public PcDtos.Detail updateTerms(Long pcId, List<PcDtos.TermInput> inputs) {
        PurchaseContract c = requireActive(pcId);
        if (inputs == null || inputs.isEmpty()) {
            throw new BizException(400, "请至少保留一个付款节点");
        }
        BigDecimal total = c.getTotalAmount();
        List<PurchaseContractTerm> existingTerms = terms(pcId);
        Map<Long, PurchaseContractTerm> existingMap = existingTerms.stream()
                .collect(Collectors.toMap(PurchaseContractTerm::getId, t -> t));
        Map<Long, BigDecimal> paidMap = paidByTerm(pcId);

        BigDecimal sum = BigDecimal.ZERO;
        List<BigDecimal> amounts = new ArrayList<>();
        java.util.Set<Long> keepIds = new java.util.HashSet<>();
        for (PcDtos.TermInput in : inputs) {
            if (blank(in.getStageName())) {
                throw new BizException(400, "付款节点名称不能为空");
            }
            BigDecimal a;
            if (in.getAmount() != null) {
                a = money(in.getAmount());
            } else if (in.getRatio() != null) {
                a = total.multiply(in.getRatio()).setScale(2, RoundingMode.HALF_UP);
            } else {
                throw new BizException(400, "节点「" + in.getStageName() + "」须填比例或金额");
            }
            if (a.signum() <= 0) {
                throw new BizException(400, "节点「" + in.getStageName() + "」金额须大于 0");
            }
            if (in.getId() != null && existingMap.containsKey(in.getId())) {
                BigDecimal alreadyPaid = paidMap.getOrDefault(in.getId(), BigDecimal.ZERO);
                if (a.compareTo(alreadyPaid) < 0) {
                    throw new BizException(400, "节点「" + in.getStageName() + "」已付款 ¥" + alreadyPaid + "，不可调低于已付金额");
                }
                keepIds.add(in.getId());
            }
            amounts.add(a);
            sum = sum.add(a);
        }
        if (sum.subtract(total).abs().compareTo(TOL) > 0) {
            throw new BizException(400, "付款节点合计 " + sum + " 与合同含税总价 " + total + " 不一致");
        }
        // 已发生付款核销的旧节点不可被移除
        for (PurchaseContractTerm old : existingTerms) {
            BigDecimal alreadyPaid = paidMap.getOrDefault(old.getId(), BigDecimal.ZERO);
            if (alreadyPaid.signum() > 0 && !keepIds.contains(old.getId())) {
                throw new BizException(400, "节点「" + old.getStageName() + "」已核销付款 ¥" + alreadyPaid + "，不可删除");
            }
        }
        // 删除未付款且不再保留的旧节点
        for (PurchaseContractTerm old : existingTerms) {
            if (!keepIds.contains(old.getId())) {
                termMapper.deleteById(old.getId());
            }
        }
        // 更新保留节点 & 新增节点
        for (int i = 0; i < inputs.size(); i++) {
            PcDtos.TermInput in = inputs.get(i);
            BigDecimal amt = amounts.get(i);
            BigDecimal ratio = in.getRatio() != null ? in.getRatio()
                    : (total.signum() > 0 ? amt.divide(total, 4, RoundingMode.HALF_UP) : null);
            LocalDate base = resolveTermBaseDate(c, in.getTriggerPoint());
            LocalDate due = in.getDueDate() != null ? in.getDueDate()
                    : (base != null ? top.aole.rent.modules.contract.service.PaymentDueDateCalculator.computeDueDate(
                            base, in.getDueRule(), in.getDueDays(), in.getDueDayOfMonth()) : null);
            if (in.getId() != null && existingMap.containsKey(in.getId())) {
                PurchaseContractTerm t = existingMap.get(in.getId());
                t.setSortNo(i + 1);
                t.setStageName(in.getStageName().trim());
                t.setRatio(ratio);
                t.setAmount(amt);
                t.setTriggerPoint(in.getTriggerPoint());
                t.setDueRule(top.aole.rent.modules.contract.service.PaymentDueDateCalculator.normalizeRule(in.getDueRule()));
                t.setDueDays(in.getDueDays() == null ? 0 : in.getDueDays());
                t.setDueDayOfMonth(in.getDueDayOfMonth());
                t.setDueDate(due);
                t.setConditionText(in.getConditionText());
                termMapper.updateById(t);
            } else {
                PurchaseContractTerm t = new PurchaseContractTerm();
                t.setPcId(pcId);
                t.setSortNo(i + 1);
                t.setStageName(in.getStageName().trim());
                t.setRatio(ratio);
                t.setAmount(amt);
                t.setTriggerPoint(in.getTriggerPoint());
                t.setDueRule(top.aole.rent.modules.contract.service.PaymentDueDateCalculator.normalizeRule(in.getDueRule()));
                t.setDueDays(in.getDueDays() == null ? 0 : in.getDueDays());
                t.setDueDayOfMonth(in.getDueDayOfMonth());
                t.setDueDate(due);
                t.setConditionText(in.getConditionText());
                termMapper.insert(t);
            }
        }
        auditLogService.record("调整采购付款节点", "purchase_contract", pcId, AuditLogService.EXECUTED,
                c.getContractNo() + " 节点更新为 " + inputs.size() + " 期（合计 ¥" + total + "）");
        return detail(pcId);
    }

    /** 安全删除采购合同（老板/财务 · 限无有效付款且无有效进项发票；自动解绑关联采购单）。 */
    @Transactional(rollbackFor = Exception.class)
    public void delete(Long pcId) {
        PurchaseContract c = require(pcId);
        long validPays = paymentMapper.selectCount(new LambdaQueryWrapper<SupplierPayment>()
                .eq(SupplierPayment::getPcId, pcId)
                .eq(SupplierPayment::getStatus, "有效"));
        if (validPays > 0) {
            throw new BizException(400, "采购合同 " + c.getContractNo() + " 仍有 " + validPays + " 笔有效付款，请先撤销付款再删除");
        }
        long validInvs = invoiceMapper.selectCount(new LambdaQueryWrapper<PurchaseInvoice>()
                .eq(PurchaseInvoice::getPcId, pcId)
                .eq(PurchaseInvoice::getStatus, "有效"));
        if (validInvs > 0) {
            throw new BizException(400, "采购合同 " + c.getContractNo() + " 仍有 " + validInvs + " 张有效进项发票，请先作废发票再删除");
        }
        purchaseInMapper.update(null, new LambdaUpdateWrapper<PurchaseIn>()
                .eq(PurchaseIn::getPcId, pcId)
                .set(PurchaseIn::getPcId, null));
        termMapper.delete(new LambdaQueryWrapper<PurchaseContractTerm>()
                .eq(PurchaseContractTerm::getPcId, pcId));
        // 释放 contract_no 唯一键，允许删除后用原合同号重新录入
        String origNo = c.getContractNo();
        String freedNo = (origNo.length() > 45 ? origNo.substring(0, 45) : origNo) + "#DEL" + pcId;
        c.setContractNo(freedNo);
        contractMapper.updateById(c);
        contractMapper.deleteById(pcId);
        auditLogService.record("删除采购合同", "purchase_contract", pcId, AuditLogService.EXECUTED,
                "删除采购合同 " + origNo);
    }

    private LocalDate resolveTermBaseDate(PurchaseContract c, String triggerPoint) {
        if (triggerPoint == null) {
            return null;
        }
        if (top.aole.rent.modules.contract.service.PaymentDueDateCalculator.TRIGGER_AUDIT.equals(triggerPoint)) {
            return c.getAuditPassDate() != null ? c.getAuditPassDate() : c.getAcceptanceDate();
        }
        if (top.aole.rent.modules.contract.service.PaymentDueDateCalculator.TRIGGER_ACCEPT.equals(triggerPoint)) {
            return c.getAcceptanceDate();
        }
        if (top.aole.rent.modules.contract.service.PaymentDueDateCalculator.TRIGGER_ORDER.equals(triggerPoint)) {
            return c.getSignedDate();
        }
        return c.getAcceptanceDate();
    }

    // ---------------- 付款 ----------------

    /** 一张回单一笔付款；任何一笔失败时，付款、核销、应付和凭证全部回滚。 */
    @Transactional(rollbackFor = Exception.class)
    public List<Long> payBatch(Long pcId, PcDtos.BatchPaymentRequest req) {
        List<PcDtos.PaymentRequest> rows = req == null ? null : req.getPayments();
        if (rows == null || rows.isEmpty() || rows.size() > 20) {
            throw new BizException(400, "一次请登记 1 至 20 笔付款");
        }
        // 同一合同批次串行校验余额，避免两个批次同时读到相同未付金额。
        PurchaseContract locked = contractMapper.selectOne(new LambdaQueryWrapper<PurchaseContract>()
                .eq(PurchaseContract::getId, pcId).last("FOR UPDATE"));
        if (locked == null) throw new BizException(404, "采购合同不存在: id=" + pcId);
        java.util.Set<Long> files = new java.util.HashSet<>();
        java.util.Set<String> serials = new java.util.HashSet<>();
        BigDecimal total = BigDecimal.ZERO;
        for (PcDtos.PaymentRequest row : rows) {
            if (row == null || money(row.getAmount()).signum() <= 0 || row.getPaidDate() == null) {
                throw new BizException(400, "请逐笔填写大于 0 的金额和付款日期");
            }
            boolean hasProof = row.getProofFileIds() != null && !row.getProofFileIds().isEmpty() && row.getProofFileIds().get(0) != null;
            boolean hasSerial = !blank(row.getBankSerial());
            if (!hasProof && !hasSerial) {
                throw new BizException(400, "每笔付款须上传银行回单图片，或填写银行流水号（二选一）");
            }
            if (hasProof) {
                if (row.getProofFileIds().size() != 1) {
                    throw new BizException(400, "逐笔登记时每笔付款对应一份回单");
                }
                if (!files.add(row.getProofFileIds().get(0))) throw new BizException(400, "同一回单不能重复登记到多笔付款");
            }
            if (hasSerial && !serials.add(row.getBankSerial().trim())) {
                throw new BizException(400, "本批次银行流水号重复，请核对回单");
            }
            if (row.getBankSerial() != null && row.getBankSerial().length() > 64) throw new BizException(400, "银行流水号不能超过 64 字");
            total = total.add(money(row.getAmount()));
        }
        if (paidTotal(pcId).add(total).compareTo(locked.getTotalAmount()) > 0) {
            throw new BizException(400, "本批次付款合计将超过合同剩余未付金额");
        }
        if (!files.isEmpty()) {
            payProofService.assertUnusedForPayment(new ArrayList<>(files));
        }
        List<Long> ids = new ArrayList<>();
        // 外层事务覆盖内部 pay 调用，无需逐笔单独开启事务。
        for (PcDtos.PaymentRequest row : rows) ids.add(pay(pcId, row));
        return ids;
    }

    @Transactional(rollbackFor = Exception.class)
    public Long pay(Long pcId, PcDtos.PaymentRequest req) {
        PurchaseContract c = requireActive(pcId);
        BigDecimal amount = money(req.getAmount());
        if (amount.signum() <= 0) {
            throw new BizException(400, "付款金额须大于 0");
        }
        BigDecimal paidSoFar = paidTotal(pcId);
        if (paidSoFar.add(amount).compareTo(c.getTotalAmount()) > 0) {
            throw new BizException(400, "累计付款 " + paidSoFar.add(amount) + " 将超过合同总价 " + c.getTotalAmount());
        }
        String serial = blank(req.getBankSerial()) ? null : req.getBankSerial().trim();
        if (serial != null && paymentMapper.selectCount(new LambdaQueryWrapper<SupplierPayment>()
                .eq(SupplierPayment::getBankSerial, serial)) > 0) {
            throw new BizException(400, "银行流水号已登记过: " + serial);
        }
        List<PurchaseContractTerm> terms = terms(pcId);
        Map<Long, BigDecimal> paidByTerm = paidByTerm(pcId);
        List<PcDtos.AllocInput> allocs = req.getAllocs();
        if (allocs == null || allocs.isEmpty()) {
            allocs = autoAlloc(terms, paidByTerm, amount);
        }
        Map<Long, PurchaseContractTerm> termMap = terms.stream()
                .collect(Collectors.toMap(PurchaseContractTerm::getId, t -> t));
        Map<Long, BigDecimal> thisRound = new LinkedHashMap<>();
        BigDecimal allocSum = BigDecimal.ZERO;
        for (PcDtos.AllocInput a : allocs) {
            PurchaseContractTerm t = termMap.get(a.getTermId());
            if (t == null) {
                throw new BizException(400, "核销节点不属于本合同: id=" + a.getTermId());
            }
            BigDecimal av = money(a.getAmount());
            if (av.signum() <= 0) {
                throw new BizException(400, "核销金额须大于 0");
            }
            BigDecimal used = paidByTerm.getOrDefault(t.getId(), BigDecimal.ZERO)
                    .add(thisRound.getOrDefault(t.getId(), BigDecimal.ZERO));
            if (used.add(av).compareTo(t.getAmount()) > 0) {
                throw new BizException(400, "节点「" + t.getStageName() + "」应付 " + t.getAmount()
                        + ",已核销 " + used + ",本次再核销 " + av + " 会超额");
            }
            thisRound.merge(t.getId(), av, BigDecimal::add);
            allocSum = allocSum.add(av);
        }
        if (allocSum.compareTo(amount) != 0) {
            throw new BizException(400, "核销合计 " + allocSum + " 与付款金额 " + amount + " 不一致");
        }
        LocalDate paidDate = req.getPaidDate() != null ? req.getPaidDate() : LocalDate.now();
        CurrentUser u = UserContext.require();
        SupplierPayment p = new SupplierPayment();
        p.setPcId(pcId);
        p.setSupplierId(c.getSupplierId());
        p.setAmount(amount);
        p.setPaidDate(paidDate);
        p.setBankSerial(serial);
        p.setStatus("有效");
        p.setRemark(req.getRemark());
        p.setCreateByName(u.getUserName());
        paymentMapper.insert(p);
        // V139: 放宽为「回单图片 或 银行流水号 二选一」
        boolean hasProof = req.getProofFileIds() != null && !req.getProofFileIds().isEmpty();
        if (hasProof) {
            payProofService.bind(PAYMENT_BIZ, Collections.singletonList(p.getId()), "付款", req.getProofFileIds());
        } else if (serial == null) {
            throw new BizException(400, "请上传银行回单图片，或填写银行流水号（二选一）");
        }
        for (Map.Entry<Long, BigDecimal> e : thisRound.entrySet()) {
            SupplierPaymentAlloc a = new SupplierPaymentAlloc();
            a.setPaymentId(p.getId());
            a.setTermId(e.getKey());
            a.setAmount(e.getValue());
            allocMapper.insert(a);
        }
        p.setVoucherId(voucherService.postSupplierPayment(p.getId(), amount, paidDate,
                "付款 " + c.getContractNo() + " " + amount + "元"));
        paymentMapper.updateById(p);
        BigDecimal settled = settlePayables(c, p.getId(), amount, paidDate);
        refreshStatus(c);
        auditLogService.record("采购合同付款", "purchase_contract", pcId, AuditLogService.EXECUTED,
                c.getContractNo() + " 付 " + amount + " 于 " + paidDate + (serial == null ? "" : " 流水 " + serial)
                        + (settled.signum() > 0 ? " · 冲销关联采购单应付 " + settled : ""));
        return p.getId();
    }

    /**
     * 银行对账单支出流水自动核销付款（P1 双向对账专用）：
     * 以网银流水本身作为银行凭证依据，免传手工回单图片，自动完成付款核销、凭证记账、应付冲销与状态结清。
     */
    @Transactional(rollbackFor = Exception.class)
    public Long payFromBankStatement(Long pcId, Long termId, BigDecimal rawAmount,
                                     LocalDate paidDate, String bankSerial, String remark) {
        PurchaseContract c = requireActive(pcId);
        BigDecimal amount = money(rawAmount);
        if (amount.signum() <= 0) {
            throw new BizException(400, "付款金额须大于 0");
        }
        BigDecimal paidSoFar = paidTotal(pcId);
        if (paidSoFar.add(amount).compareTo(c.getTotalAmount()) > 0) {
            throw new BizException(400, "累计付款 " + paidSoFar.add(amount) + " 将超过合同总价 " + c.getTotalAmount());
        }
        String serial = blank(bankSerial) ? null : bankSerial.trim();
        if (serial != null && paymentMapper.selectCount(new LambdaQueryWrapper<SupplierPayment>()
                .eq(SupplierPayment::getBankSerial, serial)) > 0) {
            throw new BizException(400, "银行流水号已登记过: " + serial);
        }

        List<PurchaseContractTerm> terms = terms(pcId);
        Map<Long, BigDecimal> paidByTerm = paidByTerm(pcId);
        Map<Long, BigDecimal> thisRound = new LinkedHashMap<>();

        if (termId != null) {
            PurchaseContractTerm target = terms.stream().filter(t -> t.getId().equals(termId)).findFirst().orElse(null);
            if (target == null) {
                throw new BizException(400, "目标付款节点不属于本合同: termId=" + termId);
            }
            BigDecimal rem = target.getAmount().subtract(paidByTerm.getOrDefault(termId, BigDecimal.ZERO));
            if (rem.signum() <= 0) {
                throw new BizException(400, "节点「" + target.getStageName() + "」已全部付清");
            }
            if (amount.compareTo(rem) <= 0) {
                thisRound.put(termId, amount);
            } else {
                // 若单笔付款跨节点，优先冲销指定节点，余款自动顺延至后续未付节点
                thisRound.put(termId, rem);
                BigDecimal left = amount.subtract(rem);
                for (PurchaseContractTerm t : terms) {
                    if (t.getId().equals(termId) || left.signum() <= 0) continue;
                    BigDecimal tRem = t.getAmount().subtract(paidByTerm.getOrDefault(t.getId(), BigDecimal.ZERO));
                    if (tRem.signum() <= 0) continue;
                    BigDecimal take = left.min(tRem);
                    thisRound.put(t.getId(), take);
                    left = left.subtract(take);
                }
            }
        } else {
            for (PcDtos.AllocInput ai : autoAlloc(terms, paidByTerm, amount)) {
                thisRound.merge(ai.getTermId(), money(ai.getAmount()), BigDecimal::add);
            }
        }

        LocalDate pDate = paidDate != null ? paidDate : LocalDate.now();
        CurrentUser u = UserContext.require();
        SupplierPayment p = new SupplierPayment();
        p.setPcId(pcId);
        p.setSupplierId(c.getSupplierId());
        p.setAmount(amount);
        p.setPaidDate(pDate);
        p.setBankSerial(serial);
        p.setStatus("有效");
        p.setRemark(remark);
        p.setCreateByName(u.getUserName());
        paymentMapper.insert(p);

        for (Map.Entry<Long, BigDecimal> e : thisRound.entrySet()) {
            SupplierPaymentAlloc a = new SupplierPaymentAlloc();
            a.setPaymentId(p.getId());
            a.setTermId(e.getKey());
            a.setAmount(e.getValue());
            allocMapper.insert(a);
        }
        p.setVoucherId(voucherService.postSupplierPayment(p.getId(), amount, pDate,
                "银行流水核销付款 " + c.getContractNo() + " " + amount + "元"));
        paymentMapper.updateById(p);
        BigDecimal settled = settlePayables(c, p.getId(), amount, pDate);
        refreshStatus(c);
        auditLogService.record("银行流水核销采购付款", "purchase_contract", pcId, AuditLogService.EXECUTED,
                c.getContractNo() + " 付 " + amount + " 于 " + pDate + (serial == null ? "" : " 流水 " + serial)
                        + (settled.signum() > 0 ? " · 冲销应付 " + settled : ""));
        return p.getId();
    }

    @Transactional(rollbackFor = Exception.class)
    public void voidPayment(Long paymentId, PcDtos.VoidRequest req) {
        SupplierPayment p = paymentMapper.selectById(paymentId);
        if (p == null) {
            throw new BizException(404, "付款不存在: id=" + paymentId);
        }
        if (!"有效".equals(p.getStatus())) {
            throw new BizException(400, "该付款已撤销");
        }
        String reason = req == null || blank(req.getReason()) ? "撤销付款" : req.getReason().trim();
        revertPayables(paymentId);
        voucherService.reverseBySource("supplier_payment", paymentId, reason);
        p.setStatus("撤销");
        paymentMapper.updateById(p);
        refreshStatus(require(p.getPcId()));
        auditLogService.record("采购合同撤销付款", "purchase_contract", p.getPcId(), AuditLogService.EXECUTED,
                "付款#" + paymentId + " " + p.getAmount() + " · " + reason);
    }

    // ---------------- 发票 ----------------

    @Transactional(rollbackFor = Exception.class)
    public Long addInvoice(Long pcId, PcDtos.InvoiceRequest req) {
        PurchaseContract c = requireActive(pcId);
        if (blank(req.getInvoiceNo())) {
            throw new BizException(400, "请填写发票号码");
        }
        if (!"专票".equals(req.getInvoiceType()) && !"普通".equals(req.getInvoiceType())) {
            throw new BizException(400, "发票类型须为 专票 或 普通");
        }
        if (req.getIssueDate() == null) {
            throw new BizException(400, "请填写开票日期");
        }
        BigDecimal ex = money(req.getAmountExTax());
        BigDecimal tax = money(req.getTaxAmount());
        BigDecimal total = money(req.getTotalAmount());
        if (total.signum() <= 0 || ex.signum() < 0 || tax.signum() < 0) {
            throw new BizException(400, "发票金额须为正数");
        }
        if (ex.add(tax).subtract(total).abs().compareTo(TOL) > 0) {
            throw new BizException(400, "不含税 " + ex + " + 税额 " + tax + " ≠ 价税合计 " + total);
        }
        if (invoiceMapper.selectCount(new LambdaQueryWrapper<PurchaseInvoice>()
                .eq(PurchaseInvoice::getInvoiceNo, req.getInvoiceNo().trim())) > 0) {
            throw new BizException(400, "发票号码已登记过: " + req.getInvoiceNo());
        }
        BigDecimal invoiced = invoicedTotal(pcId);
        if (invoiced.add(total).compareTo(c.getTotalAmount()) > 0) {
            throw new BizException(400, "累计收票 " + invoiced.add(total) + " 将超过合同总价 " + c.getTotalAmount());
        }
        CurrentUser u = UserContext.require();
        PurchaseInvoice inv = new PurchaseInvoice();
        inv.setPcId(pcId);
        inv.setInvoiceNo(req.getInvoiceNo().trim());
        inv.setInvoiceType(req.getInvoiceType());
        inv.setIssueDate(req.getIssueDate());
        inv.setSellerName(req.getSellerName());
        inv.setAmountExTax(ex);
        inv.setTaxAmount(tax);
        inv.setTotalAmount(total);
        inv.setTaxRate(req.getTaxRate() == null ? c.getTaxRate() : req.getTaxRate());
        inv.setStatus("有效");
        inv.setRemark(req.getRemark());
        inv.setCreateByName(u.getUserName());
        invoiceMapper.insert(inv);
        if (req.getProofFileIds() != null && !req.getProofFileIds().isEmpty()) {
            payProofService.bind(INVOICE_BIZ, Collections.singletonList(inv.getId()), "发票", req.getProofFileIds());
        }
        auditLogService.record("采购合同收票", "purchase_contract", pcId, AuditLogService.EXECUTED,
                c.getContractNo() + " 发票 " + inv.getInvoiceNo() + " 价税合计 " + total);
        return inv.getId();
    }

    @Transactional(rollbackFor = Exception.class)
    public void voidInvoice(Long invoiceId, PcDtos.VoidRequest req) {
        PurchaseInvoice inv = invoiceMapper.selectById(invoiceId);
        if (inv == null) {
            throw new BizException(404, "发票不存在: id=" + invoiceId);
        }
        if (!"有效".equals(inv.getStatus())) {
            throw new BizException(400, "该发票已作废");
        }
        inv.setStatus("作废");
        invoiceMapper.updateById(inv);
        auditLogService.record("采购合同发票作废", "purchase_contract", inv.getPcId(), AuditLogService.EXECUTED,
                "发票 " + inv.getInvoiceNo() + (req == null || blank(req.getReason()) ? "" : " · " + req.getReason()));
    }

    // ---------------- 关联采购入库单 ----------------

    @Transactional(rollbackFor = Exception.class)
    public void linkPurchases(Long pcId, PcDtos.LinkRequest req) {
        PurchaseContract c = requireActive(pcId);
        if (req == null || req.getPurchaseInIds() == null || req.getPurchaseInIds().isEmpty()) {
            throw new BizException(400, "请选择要关联的采购单");
        }
        for (Long id : req.getPurchaseInIds()) {
            PurchaseIn p = purchaseInMapper.selectById(id);
            if (p == null) {
                throw new BizException(404, "采购单不存在: id=" + id);
            }
            if ("已红冲".equals(p.getStatus())) {
                throw new BizException(400, "采购单 " + p.getNo() + " 已红冲,不能关联");
            }
            if (p.getPcId() != null && !p.getPcId().equals(pcId)) {
                throw new BizException(400, "采购单 " + p.getNo() + " 已关联其他采购合同");
            }
            if (p.getSupplierId() == null || !p.getSupplierId().equals(c.getSupplierId())) {
                throw new BizException(400, "采购单 " + p.getNo() + " 的供应商与合同 " + c.getContractNo() + " 不一致");
            }
            p.setPcId(pcId);
            purchaseInMapper.updateById(p);
            auditLogService.record("采购单关联采购合同", "purchase_in", id, AuditLogService.EXECUTED,
                    "采购单 " + p.getNo() + " → 合同 " + c.getContractNo());
        }
    }

    @Transactional(rollbackFor = Exception.class)
    public void unlinkPurchase(Long pcId, Long purchaseInId) {
        PurchaseIn p = purchaseInMapper.selectById(purchaseInId);
        if (p == null || !pcId.equals(p.getPcId())) {
            throw new BizException(400, "该采购单未关联本合同");
        }
        List<Long> payableIds = payableMapper.selectList(new LambdaQueryWrapper<Payable>()
                        .eq(Payable::getPurchaseInId, purchaseInId))
                .stream().map(Payable::getId).collect(Collectors.toList());
        if (!payableIds.isEmpty()) {
            List<Long> linkedPayments = settleMapper.selectList(new LambdaQueryWrapper<SupplierPaymentPayable>()
                            .in(SupplierPaymentPayable::getPayableId, payableIds))
                    .stream().map(SupplierPaymentPayable::getPaymentId).distinct().collect(Collectors.toList());
            for (Long payId : linkedPayments) {
                SupplierPayment sp = paymentMapper.selectById(payId);
                if (sp != null && "有效".equals(sp.getStatus())) {
                    throw new BizException(400, "该采购单的应付已被付款#" + payId + " 冲销,请先撤销该付款再解除关联");
                }
            }
        }
        purchaseInMapper.update(null, new LambdaUpdateWrapper<PurchaseIn>()
                .eq(PurchaseIn::getId, purchaseInId).set(PurchaseIn::getPcId, null));
        auditLogService.record("采购单解除采购合同", "purchase_in", purchaseInId, AuditLogService.EXECUTED,
                "采购单 " + p.getNo() + " 解除关联");
    }

    private List<PcDtos.LinkedPurchase> linkedPurchases(Long pcId) {
        List<PcDtos.LinkedPurchase> out = new ArrayList<>();
        for (PurchaseIn p : purchaseInMapper.selectList(new LambdaQueryWrapper<PurchaseIn>()
                .eq(PurchaseIn::getPcId, pcId).orderByAsc(PurchaseIn::getId))) {
            PcDtos.LinkedPurchase lp = new PcDtos.LinkedPurchase();
            lp.setId(p.getId());
            lp.setNo(p.getNo());
            lp.setStatus(p.getStatus());
            lp.setTotalAmount(p.getTotalAmount());
            lp.setPendingPayable(pendingPayables(p.getId()).stream().map(Payable::getAmount)
                    .reduce(BigDecimal.ZERO, BigDecimal::add));
            out.add(lp);
        }
        return out;
    }

    private List<Payable> pendingPayables(Long purchaseInId) {
        return payableMapper.selectList(new LambdaQueryWrapper<Payable>()
                .eq(Payable::getPurchaseInId, purchaseInId).eq(Payable::getStatus, "待付")
                .gt(Payable::getAmount, BigDecimal.ZERO)
                .orderByAsc(Payable::getDueDate).orderByAsc(Payable::getId));
    }

    /** 付款按到期日先后冲销关联采购单的待付应付;不足一整行则拆行。返回实际冲销金额。 */
    private BigDecimal settlePayables(PurchaseContract c, Long paymentId, BigDecimal amount, LocalDate paidDate) {
        List<Payable> rows = new ArrayList<>();
        for (PurchaseIn p : purchaseInMapper.selectList(new LambdaQueryWrapper<PurchaseIn>()
                .eq(PurchaseIn::getPcId, c.getId()).ne(PurchaseIn::getStatus, "已红冲"))) {
            rows.addAll(pendingPayables(p.getId()));
        }
        rows.sort(java.util.Comparator
                .comparing(Payable::getDueDate, java.util.Comparator.nullsLast(java.util.Comparator.<LocalDate>naturalOrder()))
                .thenComparing(Payable::getId));
        BigDecimal left = amount;
        BigDecimal settled = BigDecimal.ZERO;
        for (Payable row : rows) {
            if (left.signum() <= 0) {
                break;
            }
            BigDecimal due = row.getAmount();
            BigDecimal use = due.min(left);
            SupplierPaymentPayable link = new SupplierPaymentPayable();
            link.setPaymentId(paymentId);
            link.setPayableId(row.getId());
            link.setPaidAmount(use);
            link.setOrigAmount(due);
            if (use.compareTo(due) < 0) {
                Payable remain = new Payable();
                remain.setPurchaseInId(row.getPurchaseInId());
                remain.setAssetId(row.getAssetId());
                remain.setPurchaseItemId(row.getPurchaseItemId());
                remain.setTermId(row.getTermId());
                remain.setStage(row.getStage());
                remain.setDueDate(row.getDueDate());
                remain.setDueProvisional(row.getDueProvisional());
                remain.setAmount(due.subtract(use));
                remain.setAmountManual(1);
                remain.setStatus("待付");
                remain.setRemark("采购合同部分付款差额(原应付 " + due + ",已付 " + use + ")");
                payableMapper.insert(remain);
                link.setRemainderId(remain.getId());
                row.setAmount(use);
                row.setAmountManual(1);
            }
            row.setStatus("已付");
            row.setPaidDate(paidDate);
            payableMapper.updateById(row);
            settleMapper.insert(link);
            left = left.subtract(use);
            settled = settled.add(use);
        }
        return settled;
    }

    /** 撤销付款:把被冲销的应付行精确还原为待付;拆出的差额行若已被后续付款动过则拒绝。 */
    private void revertPayables(Long paymentId) {
        List<SupplierPaymentPayable> links = settleMapper.selectList(new LambdaQueryWrapper<SupplierPaymentPayable>()
                .eq(SupplierPaymentPayable::getPaymentId, paymentId));
        for (SupplierPaymentPayable l : links) {
            Payable row = payableMapper.selectById(l.getPayableId());
            if (row == null) {
                continue;
            }
            if (l.getRemainderId() != null) {
                Payable rem = payableMapper.selectById(l.getRemainderId());
                BigDecimal expect = l.getOrigAmount().subtract(l.getPaidAmount());
                if (rem != null) {
                    if (!"待付".equals(rem.getStatus()) || rem.getAmount().compareTo(expect) != 0) {
                        throw new BizException(400, "本次付款拆出的差额应付已被后续付款使用,请先撤销后续付款");
                    }
                    payableMapper.deleteById(rem.getId());
                }
            }
            payableMapper.update(null, new LambdaUpdateWrapper<Payable>()
                    .eq(Payable::getId, row.getId())
                    .set(Payable::getAmount, l.getOrigAmount())
                    .set(Payable::getStatus, "待付")
                    .set(Payable::getPaidDate, null));
            settleMapper.deleteById(l.getId());
        }
    }

    // ---------------- 内部 ----------------

    private List<PcDtos.AllocInput> autoAlloc(List<PurchaseContractTerm> terms, Map<Long, BigDecimal> paidByTerm,
                                              BigDecimal amount) {
        List<PcDtos.AllocInput> out = new ArrayList<>();
        BigDecimal left = amount;
        for (PurchaseContractTerm t : terms) {
            if (left.signum() <= 0) {
                break;
            }
            BigDecimal room = t.getAmount().subtract(paidByTerm.getOrDefault(t.getId(), BigDecimal.ZERO));
            if (room.signum() <= 0) {
                continue;
            }
            BigDecimal use = room.min(left);
            PcDtos.AllocInput a = new PcDtos.AllocInput();
            a.setTermId(t.getId());
            a.setAmount(use);
            out.add(a);
            left = left.subtract(use);
        }
        return out;
    }

    private PcDtos.ContractView view(PurchaseContract c) {
        PcDtos.ContractView v = new PcDtos.ContractView();
        v.setId(c.getId());
        v.setContractNo(c.getContractNo());
        v.setSupplierId(c.getSupplierId());
        Supplier s = supplierMapper.selectById(c.getSupplierId());
        v.setSupplierName(s == null ? null : s.getName());
        v.setRentContractId(c.getRentContractId());
        if (c.getRentContractId() != null) {
            Contract rc = rentContractMapper.selectById(c.getRentContractId());
            if (rc != null) {
                v.setRentContractNo(rc.getNo());
                Customer cu = rc.getCustomerId() == null ? null : customerMapper.selectById(rc.getCustomerId());
                v.setCustomerName(cu == null ? null : cu.getName());
                v.setRentTermMonths(rc.getTermMonths());
                v.setRentMonthRent(rc.getMonthRent());
                v.setRentStartDate(rc.getStartDate());
                v.setRentStatus(rc.getStatus());
            }
        }
        v.setTotalAmount(c.getTotalAmount());
        v.setDetailSubtotal(c.getDetailSubtotal());
        v.setDiscountAmount(c.getDiscountAmount());
        v.setTaxRate(c.getTaxRate());
        v.setSignedDate(c.getSignedDate());
        v.setWarrantyYears(c.getWarrantyYears());
        v.setDeliveryAddress(c.getDeliveryAddress());
        v.setDeliveryContact(c.getDeliveryContact());
        v.setShippedDate(c.getShippedDate());
        v.setInstallDoneDate(c.getInstallDoneDate());
        v.setLoadTestDate(c.getLoadTestDate());
        v.setWeighTons(c.getWeighTons());
        v.setPalletSlots(c.getPalletSlots());
        v.setAcceptanceDate(c.getAcceptanceDate());
        v.setAuditPassDate(c.getAuditPassDate());
        v.setAssetVoucherId(c.getAssetVoucherId());
        v.setStatus(c.getStatus());
        v.setRemark(c.getRemark());
        PcDtos.Summary sm = new PcDtos.Summary();
        BigDecimal paid = paidTotal(c.getId());
        BigDecimal inv = invoicedTotal(c.getId());
        sm.setTotal(c.getTotalAmount());
        sm.setPaid(paid);
        sm.setInvoiced(inv);
        sm.setUnpaid(c.getTotalAmount().subtract(paid));
        sm.setUninvoiced(c.getTotalAmount().subtract(inv));
        sm.setPaidNotInvoiced(paid.subtract(inv).max(BigDecimal.ZERO));
        sm.setInvoicedNotPaid(inv.subtract(paid).max(BigDecimal.ZERO));
        v.setSummary(sm);
        return v;
    }

    private void refreshStatus(PurchaseContract c) {
        if ("作废".equals(c.getStatus())) {
            return;
        }
        String next = paidTotal(c.getId()).compareTo(c.getTotalAmount()) >= 0 ? "已结清" : "执行中";
        if (!next.equals(c.getStatus())) {
            c.setStatus(next);
            contractMapper.updateById(c);
        }
    }

    private BigDecimal paidTotal(Long pcId) {
        return paymentMapper.selectList(new LambdaQueryWrapper<SupplierPayment>()
                        .eq(SupplierPayment::getPcId, pcId).eq(SupplierPayment::getStatus, "有效"))
                .stream().map(SupplierPayment::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private BigDecimal invoicedTotal(Long pcId) {
        return invoiceMapper.selectList(new LambdaQueryWrapper<PurchaseInvoice>()
                        .eq(PurchaseInvoice::getPcId, pcId).eq(PurchaseInvoice::getStatus, "有效"))
                .stream().map(PurchaseInvoice::getTotalAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private Map<Long, BigDecimal> paidByTerm(Long pcId) {
        List<Long> payIds = paymentMapper.selectList(new LambdaQueryWrapper<SupplierPayment>()
                        .eq(SupplierPayment::getPcId, pcId).eq(SupplierPayment::getStatus, "有效"))
                .stream().map(SupplierPayment::getId).collect(Collectors.toList());
        Map<Long, BigDecimal> m = new HashMap<>();
        if (payIds.isEmpty()) {
            return m;
        }
        for (SupplierPaymentAlloc a : allocMapper.selectList(new LambdaQueryWrapper<SupplierPaymentAlloc>()
                .in(SupplierPaymentAlloc::getPaymentId, payIds))) {
            m.merge(a.getTermId(), a.getAmount(), BigDecimal::add);
        }
        return m;
    }

    private List<PurchaseContractTerm> terms(Long pcId) {
        return termMapper.selectList(new LambdaQueryWrapper<PurchaseContractTerm>()
                .eq(PurchaseContractTerm::getPcId, pcId).orderByAsc(PurchaseContractTerm::getSortNo));
    }

    private PurchaseContract require(Long id) {
        PurchaseContract c = contractMapper.selectById(id);
        if (c == null) {
            throw new BizException(404, "采购合同不存在: id=" + id);
        }
        return c;
    }

    private PurchaseContract requireActive(Long id) {
        PurchaseContract c = require(id);
        if ("作废".equals(c.getStatus())) {
            throw new BizException(400, "采购合同已作废");
        }
        return c;
    }

    private static BigDecimal money(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v.setScale(2, RoundingMode.HALF_UP);
    }

    private static boolean blank(String s) {
        return s == null || s.trim().isEmpty();
    }
}
