package top.aole.rent.modules.billing.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import top.aole.rent.common.audit.AuditLogService;
import top.aole.rent.common.auth.DataScope;
import top.aole.rent.common.auth.UserContext;
import top.aole.rent.common.exception.BizException;
import top.aole.rent.common.result.PageResult;
import top.aole.rent.modules.billing.domain.AccountingPeriod;
import top.aole.rent.modules.billing.domain.OverdueCase;
import top.aole.rent.modules.billing.domain.RentBill;
import top.aole.rent.modules.billing.dto.BillDtos;
import top.aole.rent.modules.billing.mapper.AccountingPeriodMapper;
import top.aole.rent.modules.billing.mapper.OverdueCaseMapper;
import top.aole.rent.modules.billing.mapper.RentBillMapper;
import top.aole.rent.modules.contract.domain.Contract;
import top.aole.rent.modules.contract.domain.RentSchedule;
import top.aole.rent.modules.contract.mapper.ContractMapper;
import top.aole.rent.modules.contract.mapper.RentScheduleMapper;
import top.aole.rent.modules.customer.domain.Customer;
import top.aole.rent.modules.customer.mapper.CustomerMapper;
import top.aole.rent.modules.finance.dto.VoucherDtos;
import top.aole.rent.modules.finance.service.VoucherService;
import top.aole.rent.modules.payproof.service.PayProofService;
import top.aole.rent.modules.rule.service.RuleConfigService;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

/**
 * 收租服务(M2-01/02/03/04)。收租单生成 / 到账核销 / 红冲(P0-F) / 退款 / 钱该动没动稽核。
 *
 * <p><b>单一真相源(§4.24)</b>:{@code rent_bill} = 收款态 owner;{@code rent_schedule.plan_status}
 * 单向回写(生成单→"已生成单",红冲→回退"未到期")。设备状态机仍归 AssetService。
 * <p><b>P0-F 红冲三保险</b>:①{@code @Transactional} 单事务原子 ②{@code reverses_id} 唯一约束幂等键
 * (重复红冲 DB 层 DuplicateKey 被拒) ③锁账守卫(落 is_locked 期的写一律拒,只走上期调整)。
 * <p><b>收入记账简化</b>:核销即以 {@code rent_bill(status=已核销,received_amount)} 作简化收入流水;
 * 完整双账凭证 M3 接入,{@code voucher_id} 为其预留钩子(M2 恒 NULL,稽核据此亮"已核销缺凭证")。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RentBillService {

    private final RentBillMapper rentBillMapper;
    private final RentScheduleMapper rentScheduleMapper;
    private final ContractMapper contractMapper;
    private final CustomerMapper customerMapper;
    private final AccountingPeriodMapper accountingPeriodMapper;
    private final OverdueCaseMapper overdueCaseMapper;
    private final RuleConfigService rules;
    private final AuditLogService auditLogService;
    private final VoucherService voucherService;
    private final PayProofService payProofService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    @org.springframework.context.annotation.Lazy
    private top.aole.rent.modules.automation.service.AutomationEventService automationEventService;

    private static final DateTimeFormatter YM = DateTimeFormatter.ofPattern("yyyy-MM");
    /** 收入记账账套(分期收款销售);锁账守卫按此账套判期。 */
    private static final String BOOK = "tax";

    // ============ M2-01 收租单生成(cron 执行体) ============

    /**
     * 按 rent_schedule 到期日 T-lead 生成收租单,回写 plan_status=已生成单 + rent_bill_id。
     * 幂等:已回填 rent_bill_id 或 plan_status=已生成单 的计划行跳过;单事务保证"建单+回写"同生共死。
     */
    @Transactional
    public BillDtos.GenResult runRentBillGen() {
        int lead = leadDays();
        LocalDate horizon = LocalDate.now().plusDays(lead);
        // 到期窗口内、尚未生成单的计划行(排除已删/已生成)
        List<RentSchedule> due = rentScheduleMapper.selectList(new LambdaQueryWrapper<RentSchedule>()
                .le(RentSchedule::getDueDate, horizon)
                .ne(RentSchedule::getPlanStatus, "已生成单")
                .isNull(RentSchedule::getRentBillId)
                .orderByAsc(RentSchedule::getContractId).orderByAsc(RentSchedule::getPeriodNo));

        BillDtos.GenResult r = new BillDtos.GenResult();
        r.setHorizon(horizon);
        List<String> bills = new ArrayList<>();
        int skipped = 0;
        for (RentSchedule s : due) {
            Contract c = contractMapper.selectById(s.getContractId());
            // 仅生效合同生成;草稿/关闭/作废跳过
            if (c == null || !"生效".equals(c.getStatus())) {
                skipped++;
                continue;
            }
            RentBill bill = new RentBill();
            bill.setBillNo(genBillNo(c, s.getPeriodNo()));
            bill.setContractId(s.getContractId());
            bill.setPeriodNo(s.getPeriodNo());
            bill.setDueDate(s.getDueDate());
            bill.setAmount(s.getAmount());
            bill.setReceivedAmount(BigDecimal.ZERO);
            bill.setStatus("待收");
            bill.setBillKind("正常");
            bill.setOperatorId(currentUserId());
            bill.setRemark("cron 到期生成(T-" + lead + ")");
            rentBillMapper.insert(bill);

            // 回写租金计划:plan_status=已生成单 + rent_bill_id
            s.setPlanStatus("已生成单");
            s.setRentBillId(bill.getId());
            rentScheduleMapper.updateById(s);
            bills.add(bill.getBillNo());
        }
        r.setGenerated(bills.size());
        r.setSkipped(skipped);
        r.setBills(bills);
        if (!bills.isEmpty()) {
            log.info("[收租单生成] 窗口<= {}, 生成 {} 张, 跳过 {}", horizon, bills.size(), skipped);
        }
        return r;
    }

    // ============ 列表 / 详情 ============

    public PageResult<BillDtos.BillItem> list(String status, Long contractId, Long customerId, String billKind, int page, int size) {
        return list(status, contractId, customerId, billKind, null, page, size);
    }

    public PageResult<BillDtos.BillItem> list(String status, Long contractId, Long customerId, String billKind,
                                              String invoiceStatus, int page, int size) {
        java.util.Set<Long> customerContractIds = null;
        if (customerId != null) {
            customerContractIds = contractMapper.selectList(new LambdaQueryWrapper<Contract>()
                    .eq(Contract::getCustomerId, customerId)).stream().map(Contract::getId)
                    .collect(java.util.stream.Collectors.toSet());
            if (customerContractIds.isEmpty()) {
                return new PageResult<>(0L, page, size, new ArrayList<>());
            }
        }
        LambdaQueryWrapper<RentBill> qw = new LambdaQueryWrapper<RentBill>()
                .eq(status != null && !status.isEmpty(), RentBill::getStatus, status)
                .eq(contractId != null, RentBill::getContractId, contractId)
                .in(customerContractIds != null, RentBill::getContractId, customerContractIds)
                .eq(billKind != null && !billKind.isEmpty(), RentBill::getBillKind, billKind)
                .eq(invoiceStatus != null && !invoiceStatus.isEmpty(), RentBill::getInvoiceStatus, invoiceStatus)
                .orderByDesc(RentBill::getId);
        List<RentBill> all = rentBillMapper.selectList(qw);
        List<BillDtos.BillItem> items = new ArrayList<>();
        for (RentBill b : all) {
            items.add(toItem(b));
        }
        java.util.Map<Long, Integer> proofCounts = payProofService.countMap(PayProofService.RENT_BILL,
                all.stream().map(RentBill::getId).collect(java.util.stream.Collectors.toList()));
        for (BillDtos.BillItem it : items) {
            it.setProofCount(proofCounts.getOrDefault(it.getId(), 0));
        }
        long total = items.size();
        int from = Math.max(0, (page - 1) * size);
        int to = Math.min(items.size(), from + size);
        List<BillDtos.BillItem> records = from >= items.size() ? new ArrayList<>() : items.subList(from, to);
        return new PageResult<>(total, page, size, records);
    }

    public BillDtos.BillDetail detail(Long id) {
        RentBill b = load(id);
        BillDtos.BillDetail d = new BillDtos.BillDetail();
        d.setBill(toItem(b));
        // 关联单:指向本单的红冲 + 退款 + 同期罚息
        List<RentBill> related = rentBillMapper.selectList(new LambdaQueryWrapper<RentBill>()
                .and(w -> w.eq(RentBill::getReversesId, id).or().eq(RentBill::getRefBillId, id)));
        List<BillDtos.BillItem> relItems = new ArrayList<>();
        for (RentBill r : related) {
            relItems.add(toItem(r));
        }
        d.setRelated(relItems);
        OverdueCase oc = overdueCaseMapper.selectOne(new LambdaQueryWrapper<OverdueCase>()
                .eq(OverdueCase::getRentBillId, id).last("limit 1"));
        d.setOverdueCaseId(oc != null ? oc.getId() : null);
        return d;
    }

    // ============ M2-02 到账核销 ============

    /**
     * 到账匹配核销:金额一致自动核销(不一致→人工处理,拒绝)。
     * 核销即写简化收入流水(rent_bill 已核销 + received_amount);记账期=当月,受锁账守卫。
     * 若该单处逾期且有开启中的逾期案 → 顺带关闭案(还款恢复)。
     */
    @Transactional
    public BillDtos.BillItem match(Long id, BillDtos.MatchRequest req) {
        return match(id, req, "核销");
    }

    /** 核销凭据放宽为「收款回单图片 或 银行流水号 二选一」(V139)；action 区分 核销/还款。 */
    @Transactional
    public BillDtos.BillItem match(Long id, BillDtos.MatchRequest req, String action) {
        List<Long> proofs = req == null ? null : req.getProofFileIds();
        String serial = (req == null || req.getBankSerial() == null) ? "" : req.getBankSerial().trim();
        boolean hasProof = proofs != null && !proofs.isEmpty();
        if (hasProof) {
            payProofService.bind(PayProofService.RENT_BILL, java.util.Collections.singletonList(id), action, proofs);
        } else if (serial.isEmpty()) {
            throw new BizException(400, "请上传收款回单图片，或填写银行流水号（二选一）");
        }
        if (!serial.isEmpty() && req != null) {
            String baseRemark = req.getRemark() == null ? "" : req.getRemark().trim();
            if (!baseRemark.contains(serial)) {
                req.setRemark((baseRemark.isEmpty() ? "银行流水核销" : baseRemark) + " [流水:" + serial + "]");
            }
        }
        return matchCore(id, req);
    }

    /** 银行流水自动核销入口（V132）：以银行流水号为收款凭据，直接走统一核销+记账凭证+开票倒计时+满期自动留购检查。 */
    @Transactional
    public BillDtos.BillItem matchFromBankStatement(Long id, BigDecimal receivedAmount, String bankSerial, String remark) {
        BillDtos.MatchRequest req = new BillDtos.MatchRequest();
        req.setReceivedAmount(receivedAmount);
        req.setRemark((remark == null ? "银行流水自动核销" : remark)
                + (bankSerial != null && !bankSerial.trim().isEmpty() ? " [流水:" + bankSerial.trim() + "]" : ""));
        return matchCore(id, req);
    }

    private BillDtos.BillItem matchCore(Long id, BillDtos.MatchRequest req) {
        RentBill b = load(id);
        if ("红冲".equals(b.getStatus())) {
            throw new BizException(400, "收租单已红冲,不可核销");
        }
        if ("已核销".equals(b.getStatus())) {
            throw new BizException(400, "收租单已核销(幂等拒):" + b.getBillNo());
        }
        BigDecimal already = b.getReceivedAmount() != null ? b.getReceivedAmount() : BigDecimal.ZERO;
        BigDecimal remaining = b.getAmount().subtract(already);
        BigDecimal received = req != null && req.getReceivedAmount() != null
                ? req.getReceivedAmount().setScale(2, java.math.RoundingMode.HALF_UP) : remaining;
        if (received.signum() <= 0) {
            throw new BizException(400, "本次实收金额须大于 0");
        }
        if (received.compareTo(remaining) > 0) {
            throw new BizException(400, "本次实收(" + received + ")超过剩余应收(" + remaining + ")");
        }
        String period = LocalDate.now().format(YM);
        assertPeriodOpen(period);   // 锁账守卫:收入落当期,期锁则拒

        BigDecimal totalReceived = already.add(received).setScale(2, java.math.RoundingMode.HALF_UP);
        boolean fullyPaid = totalReceived.compareTo(b.getAmount()) >= 0;

        b.setReceivedAmount(totalReceived);
        b.setStatus(fullyPaid ? "已核销" : "部分已收");
        b.setMatchedAt(LocalDateTime.now());
        b.setAccountPeriod(period);
        if (req != null && req.getRemark() != null) {
            b.setRemark(appendRemark(b.getRemark(), req.getRemark()));
        }
        // M3-01:按本次实际收款金额过账收入凭证(支持分笔收款逐步入账)
        Long voucherId = voucherService.postRentIncome(id, received, LocalDate.now(),
                contractNo(b.getContractId()), b.getPeriodNo() != null ? b.getPeriodNo() : 0);
        b.setVoucherId(voucherId);
        // V139: 核销弹窗内若同步填写了销项发票号，一窗直接完成 3% 专票登记；否则全额核销后自动进入「待开票」队列
        String inlineInvNo = (req == null || req.getInvoiceNo() == null) ? "" : req.getInvoiceNo().trim();
        if (!inlineInvNo.isEmpty()) {
            Contract c = b.getContractId() == null ? null : contractMapper.selectById(b.getContractId());
            BigDecimal invTax = req.getInvoiceTaxRate() != null ? req.getInvoiceTaxRate()
                    : (c != null && c.getInvoiceTaxRate() != null ? c.getInvoiceTaxRate() : new BigDecimal("0.0300"));
            b.setInvoiceStatus("已开票");
            b.setInvoiceNo(inlineInvNo);
            b.setInvoiceDate(req.getInvoiceDate() != null ? req.getInvoiceDate() : LocalDate.now());
            b.setInvoiceAmount(req.getInvoiceAmount() != null ? req.getInvoiceAmount().setScale(2, java.math.RoundingMode.HALF_UP) : totalReceived);
            b.setInvoiceTaxRate(invTax);
        } else if (fullyPaid && "正常".equals(b.getBillKind()) && !"已开票".equals(b.getInvoiceStatus())) {
            Contract c = b.getContractId() == null ? null : contractMapper.selectById(b.getContractId());
            int deadlineDays = c != null && c.getInvoiceDeadlineDays() != null ? c.getInvoiceDeadlineDays() : 10;
            BigDecimal invTax = c != null && c.getInvoiceTaxRate() != null ? c.getInvoiceTaxRate() : new BigDecimal("0.0300");
            b.setInvoiceStatus("待开票");
            b.setInvoiceDueDate(top.aole.rent.modules.contract.service.PaymentDueDateCalculator.addBusinessDays(LocalDate.now(), deadlineDays));
            b.setInvoiceTaxRate(invTax);
        }
        rentBillMapper.updateById(b);

        // 还款恢复:全额核销逾期单 → 关闭其开启中的逾期案
        if (fullyPaid) {
            OverdueCase oc = overdueCaseMapper.selectOne(new LambdaQueryWrapper<OverdueCase>()
                    .eq(OverdueCase::getRentBillId, id).eq(OverdueCase::getStatus, "开启").last("limit 1"));
            if (oc != null) {
                oc.setStep("关闭");
                oc.setStatus("关闭");
                oc.setClosedAt(LocalDateTime.now());
                oc.setNextAction(null);
                oc.setRemark(appendRemark(oc.getRemark(), "还款到账核销·案关闭恢复"));
                overdueCaseMapper.updateById(oc);
                log.info("[还款恢复] 核销逾期单 {} 顺带关闭逾期案 #{}", b.getBillNo(), oc.getId());
            }
            if (automationEventService != null) {
                automationEventService.onRentBillFullyPaid(b);
            }
        }

        auditLogService.record(fullyPaid ? "收租核销" : "收租部分核销", "rent_bill", id, AuditLogService.EXECUTED,
                (fullyPaid ? "核销 " : "部分核销 ") + b.getBillNo() + " 本次收 " + received
                        + " 累计 " + totalReceived + "/" + b.getAmount() + " 期=" + period);
        log.info("[核销] {} 本次收 {} 累计 {}/{} 期 {} by {}", b.getBillNo(), received, totalReceived, b.getAmount(), period, currentUserId());
        return toItem(load(id));
    }

    @Transactional
    public List<BillDtos.BillItem> batchMatch(List<Long> ids, List<Long> proofFileIds) {
        return batchMatch(ids, proofFileIds, null);
    }

    @Transactional
    public List<BillDtos.BillItem> batchMatch(List<Long> ids, List<Long> proofFileIds, String bankSerial) {
        if (ids == null || ids.isEmpty()) {
            throw new BizException(400, "批量核销 ids 不能为空");
        }
        String serial = bankSerial == null ? "" : bankSerial.trim();
        boolean hasProof = proofFileIds != null && !proofFileIds.isEmpty();
        if (hasProof) {
            payProofService.bind(PayProofService.RENT_BILL, ids, "批量核销", proofFileIds);
        } else if (serial.isEmpty()) {
            throw new BizException(400, "批量核销须上传银行回单图片，或填写银行流水号（二选一）");
        }
        List<BillDtos.BillItem> out = new ArrayList<>();
        for (Long id : ids) {
            BillDtos.MatchRequest mr = null;
            if (!serial.isEmpty()) {
                mr = new BillDtos.MatchRequest();
                mr.setRemark("批量流水核销 [流水:" + serial + "]");
            }
            out.add(matchCore(id, mr));   // 各单按应收全额核销
        }
        return out;
    }

    /**
     * 同客户多合同合并打款 FIFO 自动拆单 + 预收未生单期次一键核销（V140）：
     * <ul>
     *   <li>按该客户名下所有「生效」合同的未结清收租单（按到期日升序、合同ID升序、期次升序）逐笔 FIFO 冲抵；</li>
     *   <li>若 {@code includeUnbilledSchedules} 为 true（缺省 true）且尚有余款，自动穿透读取未来未生单的
     *       {@code rent_schedule}，即时生单并继续核销过账（一步完成连收 N 期/预收核销）；</li>
     *   <li>全流程单事务原子提交，复用统一 {@code matchCore}（双账收入凭证 + 3%待开票队列 + 满期检查）。</li>
     * </ul>
     */
    @Transactional
    public BillDtos.CustomerFifoMatchResult customerFifoMatch(BillDtos.CustomerFifoMatchRequest req) {
        if (req == null || req.getCustomerId() == null) {
            throw new BizException(400, "请选择承租客户");
        }
        if (req.getReceivedAmount() == null || req.getReceivedAmount().signum() <= 0) {
            throw new BizException(400, "本次实收金额须大于 0");
        }
        String serial = req.getBankSerial() == null ? "" : req.getBankSerial().trim();
        List<Long> proofs = req.getProofFileIds();
        boolean hasProof = proofs != null && !proofs.isEmpty();
        if (!hasProof && serial.isEmpty()) {
            throw new BizException(400, "请上传收款回单图片，或填写银行流水号（二选一）");
        }
        return customerFifoMatchCore(req.getCustomerId(), req.getReceivedAmount(), serial, proofs,
                req.getIncludeUnbilledSchedules() == null || req.getIncludeUnbilledSchedules(),
                req.getRemark());
    }

    /** 银行流水自动核销：同客户多合同合并打款 / 预收 FIFO 拆单入口（V140）。 */
    @Transactional
    public BillDtos.CustomerFifoMatchResult matchCustomerFifoFromBankStatement(Long customerId, BigDecimal amount,
                                                                               String bankSerial, String remark) {
        return customerFifoMatchCore(customerId, amount,
                bankSerial == null ? "" : bankSerial.trim(), null, true,
                remark == null ? "银行流水FIFO合并拆单核销" : remark);
    }

    private BillDtos.CustomerFifoMatchResult customerFifoMatchCore(Long customerId, BigDecimal receivedAmount,
                                                                   String serial, List<Long> proofs,
                                                                   boolean includeUnbilled, String remark) {
        Customer cust = customerMapper.selectById(customerId);
        if (cust == null || Integer.valueOf(1).equals(cust.getIsDeleted())) {
            throw new BizException(404, "客户不存在: id=" + customerId);
        }
        List<Contract> contracts = contractMapper.selectList(new LambdaQueryWrapper<Contract>()
                .eq(Contract::getCustomerId, customerId)
                .eq(Contract::getStatus, "生效")
                .eq(Contract::getIsDeleted, 0)
                .orderByAsc(Contract::getId));
        if (contracts.isEmpty()) {
            throw new BizException(400, "客户「" + cust.getName() + "」当前无生效租赁合同");
        }
        java.util.Map<Long, Contract> ctMap = new java.util.HashMap<>();
        List<Long> ctIds = new ArrayList<>();
        for (Contract c : contracts) {
            ctMap.put(c.getId(), c);
            ctIds.add(c.getId());
        }

        BigDecimal totalReceived = receivedAmount.setScale(2, java.math.RoundingMode.HALF_UP);
        BigDecimal left = totalReceived;
        List<BillDtos.CustomerFifoAllocationItem> allocations = new ArrayList<>();
        List<Long> touchedBillIds = new ArrayList<>();
        int autoGenCount = 0;

        String baseRemark = (remark == null || remark.trim().isEmpty() ? "客户合并打款FIFO核销" : remark.trim())
                + (serial != null && !serial.isEmpty() ? " [流水:" + serial + "]" : "");

        // 1. 先按到期日升序核销已出账的未结清正常收租单
        List<RentBill> openBills = rentBillMapper.selectList(new LambdaQueryWrapper<RentBill>()
                .in(RentBill::getContractId, ctIds)
                .eq(RentBill::getBillKind, "正常")
                .in(RentBill::getStatus, "逾期", "待收", "部分已收")
                .eq(RentBill::getIsDeleted, 0));
        openBills.sort(java.util.Comparator
                .comparing((RentBill b) -> b.getDueDate() == null ? LocalDate.MAX : b.getDueDate())
                .thenComparing(b -> b.getContractId() == null ? Long.MAX_VALUE : b.getContractId())
                .thenComparing(b -> b.getPeriodNo() == null ? Integer.MAX_VALUE : b.getPeriodNo()));

        for (RentBill b : openBills) {
            if (left.signum() <= 0) break;
            BigDecimal already = b.getReceivedAmount() != null ? b.getReceivedAmount() : BigDecimal.ZERO;
            BigDecimal rem = b.getAmount().subtract(already).setScale(2, java.math.RoundingMode.HALF_UP);
            if (rem.signum() <= 0) continue;
            BigDecimal alloc = left.min(rem);
            BillDtos.MatchRequest mr = new BillDtos.MatchRequest();
            mr.setReceivedAmount(alloc);
            mr.setRemark(baseRemark);
            BillDtos.BillItem item = matchCore(b.getId(), mr);
            touchedBillIds.add(b.getId());
            allocations.add(toFifoAlloc(item, alloc, false));
            left = left.subtract(alloc).setScale(2, java.math.RoundingMode.HALF_UP);
        }

        // 2. 若仍有余款且允许预收，穿透读取未生单的租金计划行，自动生单并继续 FIFO 核销
        if (left.signum() > 0 && includeUnbilled) {
            List<RentSchedule> schedules = rentScheduleMapper.selectList(new LambdaQueryWrapper<RentSchedule>()
                    .in(RentSchedule::getContractId, ctIds)
                    .ne(RentSchedule::getPlanStatus, "已生成单")
                    .isNull(RentSchedule::getRentBillId));
            schedules.sort(java.util.Comparator
                    .comparing((RentSchedule s) -> s.getDueDate() == null ? LocalDate.MAX : s.getDueDate())
                    .thenComparing(s -> s.getContractId() == null ? Long.MAX_VALUE : s.getContractId())
                    .thenComparing(s -> s.getPeriodNo() == null ? Integer.MAX_VALUE : s.getPeriodNo()));

            for (RentSchedule s : schedules) {
                if (left.signum() <= 0) break;
                if (s.getAmount() == null || s.getAmount().signum() <= 0) continue;
                Contract c = ctMap.get(s.getContractId());
                if (c == null) continue;

                RentBill bill = new RentBill();
                bill.setBillNo(genBillNo(c, s.getPeriodNo()));
                bill.setContractId(s.getContractId());
                bill.setPeriodNo(s.getPeriodNo());
                bill.setDueDate(s.getDueDate());
                bill.setAmount(s.getAmount().setScale(2, java.math.RoundingMode.HALF_UP));
                bill.setReceivedAmount(BigDecimal.ZERO);
                bill.setStatus("待收");
                bill.setBillKind("正常");
                bill.setOperatorId(currentUserId());
                bill.setRemark("预收/合并打款FIFO自动生单");
                rentBillMapper.insert(bill);

                s.setPlanStatus("已生成单");
                s.setRentBillId(bill.getId());
                rentScheduleMapper.updateById(s);
                autoGenCount++;

                BigDecimal alloc = left.min(bill.getAmount());
                BillDtos.MatchRequest mr = new BillDtos.MatchRequest();
                mr.setReceivedAmount(alloc);
                mr.setRemark(baseRemark + " (预收生单)");
                BillDtos.BillItem item = matchCore(bill.getId(), mr);
                touchedBillIds.add(bill.getId());
                allocations.add(toFifoAlloc(item, alloc, true));
                left = left.subtract(alloc).setScale(2, java.math.RoundingMode.HALF_UP);
            }
        }

        if (allocations.isEmpty()) {
            throw new BizException(400, "客户「" + cust.getName() + "」当前无可核销的待收租金单"
                    + (includeUnbilled ? "或未生单期次" : "（可勾选「穿透预收未生单期次」）"));
        }

        if (proofs != null && !proofs.isEmpty() && !touchedBillIds.isEmpty()) {
            payProofService.bind(PayProofService.RENT_BILL, touchedBillIds, "合并FIFO核销", proofs);
        }

        BigDecimal totalAllocated = totalReceived.subtract(left).setScale(2, java.math.RoundingMode.HALF_UP);
        auditLogService.record("客户合并打款FIFO核销", "customer", customerId, AuditLogService.EXECUTED,
                cust.getName() + " 实收 " + totalReceived + "，自动拆单核销 " + allocations.size()
                        + " 笔（其中预收自动生单 " + autoGenCount + " 笔），余款 " + left);

        BillDtos.CustomerFifoMatchResult res = new BillDtos.CustomerFifoMatchResult();
        res.setCustomerId(customerId);
        res.setCustomerName(cust.getName());
        res.setTotalReceived(totalReceived);
        res.setTotalAllocated(totalAllocated);
        res.setRemainingUnallocated(left);
        res.setMatchedBillCount(allocations.size());
        res.setAutoGeneratedBillCount(autoGenCount);
        res.setAllocations(allocations);
        return res;
    }

    private BillDtos.CustomerFifoAllocationItem toFifoAlloc(BillDtos.BillItem item, BigDecimal alloc, boolean autoGen) {
        BillDtos.CustomerFifoAllocationItem a = new BillDtos.CustomerFifoAllocationItem();
        a.setBillId(item.getId());
        a.setBillNo(item.getBillNo());
        a.setContractId(item.getContractId());
        a.setContractNo(item.getContractNo());
        a.setPeriodNo(item.getPeriodNo());
        a.setDueDate(item.getDueDate());
        a.setAllocatedAmount(alloc);
        a.setStatusAfter(item.getStatus());
        a.setAutoGeneratedBill(autoGen);
        return a;
    }

    // ============ M2-03 红冲(P0-F:原子 + 幂等 + 锁账守卫) ============

    /**
     * 红冲一张收租单:
     * ① 单事务原子(失败整体回滚);
     * ② reverses_id 唯一约束(幂等键)——重复红冲触发 DuplicateKey,DB 层拒;
     * ③ 锁账守卫——原单记账期(已核销单)或到期月(待收单)若 is_locked 则拒,只走上期调整;
     * ④ 生成负额红冲行 + 原单转红冲 + 回退租金计划(已生成单→未到期,清 rent_bill_id)。
     * 返回影响清单。
     */
    @Transactional
    public BillDtos.ReverseImpact reverse(Long id, BillDtos.ReverseRequest req) {
        RentBill b = load(id);
        if ("红冲".equals(b.getStatus())) {
            throw new BizException(400, "收租单已是红冲态,不可再红冲");
        }
        if ("红冲".equals(b.getBillKind())) {
            throw new BizException(400, "红冲行本身不可再红冲");
        }
        String reason = req != null && req.getReason() != null ? req.getReason() : "收租红冲";

        // 锁账守卫:已核销取记账期,未核销取到期月;缺则当月
        String period = b.getAccountPeriod() != null ? b.getAccountPeriod()
                : (b.getDueDate() != null ? b.getDueDate().format(YM) : LocalDate.now().format(YM));
        assertPeriodOpen(period);

        // 幂等键:已存在指向本单的红冲行 → 拒(DB 唯一约束兜底,此处先友好提示)
        boolean existRev = !rentBillMapper.selectList(new LambdaQueryWrapper<RentBill>()
                .eq(RentBill::getReversesId, id)).isEmpty();
        if (existRev) {
            throw new BizException(400, "该单已被红冲(幂等拒),不可重复红冲: " + b.getBillNo());
        }

        List<String> impact = new ArrayList<>();
        // 生成负额红冲行(reverses_id=原单·唯一)
        RentBill rev = new RentBill();
        rev.setBillNo(b.getBillNo() + "-R");
        rev.setContractId(b.getContractId());
        rev.setPeriodNo(b.getPeriodNo());
        rev.setDueDate(b.getDueDate());
        rev.setAmount(b.getAmount().negate());
        rev.setReceivedAmount(b.getReceivedAmount() != null ? b.getReceivedAmount().negate() : BigDecimal.ZERO);
        rev.setStatus("红冲");
        rev.setBillKind("红冲");
        rev.setReversesId(id);
        rev.setAccountPeriod(period);
        rev.setOperatorId(currentUserId());
        rev.setRemark("红冲: " + reason);
        rentBillMapper.insert(rev);   // 唯一约束在此兜底(并发重复红冲抛 DuplicateKey → 事务回滚)
        impact.add("生成红冲行 " + rev.getBillNo() + " 金额 " + rev.getAmount());

        // 原单转红冲
        b.setStatus("红冲");
        b.setRemark(appendRemark(b.getRemark(), "已红冲: " + reason));
        rentBillMapper.updateById(b);
        impact.add("原单 " + b.getBillNo() + " 状态 → 红冲");

        // 回退租金计划:已生成单 → 未到期,清 rent_bill_id(正常单红冲才回退;罚息/退款单无计划)
        if ("正常".equals(b.getBillKind())) {
            RentSchedule s = rentScheduleMapper.selectOne(new LambdaQueryWrapper<RentSchedule>()
                    .eq(RentSchedule::getContractId, b.getContractId())
                    .eq(RentSchedule::getPeriodNo, b.getPeriodNo())
                    .last("limit 1"));
            if (s != null) {
                s.setPlanStatus("未到期");
                s.setRentBillId(null);
                // updateById 跳过 null;用 mapper.update 显式清 rent_bill_id
                rentScheduleMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<RentSchedule>()
                        .eq(RentSchedule::getId, s.getId())
                        .set(RentSchedule::getPlanStatus, "未到期")
                        .set(RentSchedule::getRentBillId, null));
                impact.add("租金计划 期" + s.getPeriodNo() + " 回退未到期 + 清收租单关联");
            }
        }
        // M3-01:联动红冲收入凭证(税务账+经营账·ledger_book 同步写负额冲销·营收红线回退)
        int revVouchers = voucherService.reverseBySource("rent_bill", id, "收租单红冲联动: " + reason);
        if (revVouchers > 0) {
            impact.add("联动红冲收入凭证 " + revVouchers + " 张(税务账+经营账·ledger_book 同步冲销·营收红线回退)");
        } else if (b.getVoucherId() != null) {
            impact.add("凭证 #" + b.getVoucherId() + " 已红冲,无需重复冲销");
        } else {
            impact.add("原单无凭证,无需冲销凭证");
        }

        auditLogService.record("收租红冲", "rent_bill", id, AuditLogService.EXECUTED,
                "红冲 " + b.getBillNo() + " 期=" + period + " · " + reason);
        log.info("[红冲] {} 期 {} by {} 影响 {} 项", b.getBillNo(), period, currentUserId(), impact.size());

        BillDtos.ReverseImpact ri = new BillDtos.ReverseImpact();
        ri.setOriginalBillId(id);
        ri.setReversalBillId(rev.getId());
        ri.setOriginalAmount(b.getAmount());
        ri.setReversalAmount(rev.getAmount());
        ri.setAccountPeriod(period);
        ri.setItems(impact);
        return ri;
    }

    // ============ 登记销项发票(V129:收款后按合同约定如 10 工作日开具 3% 专票) ============

    @Transactional
    public BillDtos.BillItem registerInvoice(Long id, BillDtos.InvoiceRequest req) {
        RentBill b = load(id);
        if (!"已核销".equals(b.getStatus()) && !"部分已收".equals(b.getStatus())) {
            throw new BizException(400, "仅已核销或部分已收单可登记销项发票,当前: " + b.getStatus());
        }
        if (req == null || req.getInvoiceNo() == null || req.getInvoiceNo().trim().isEmpty()) {
            throw new BizException(400, "请填写销项发票号码");
        }
        b.setInvoiceStatus("已开票");
        b.setInvoiceNo(req.getInvoiceNo().trim());
        b.setInvoiceDate(req.getInvoiceDate() != null ? req.getInvoiceDate() : LocalDate.now());
        b.setInvoiceAmount(req.getInvoiceAmount() != null ? req.getInvoiceAmount().setScale(2, java.math.RoundingMode.HALF_UP)
                : (b.getReceivedAmount() != null ? b.getReceivedAmount() : b.getAmount()));
        if (req.getInvoiceTaxRate() != null) {
            b.setInvoiceTaxRate(req.getInvoiceTaxRate());
        } else if (b.getInvoiceTaxRate() == null) {
            b.setInvoiceTaxRate(new BigDecimal("0.0300"));
        }
        if (req.getRemark() != null && !req.getRemark().trim().isEmpty()) {
            b.setRemark(appendRemark(b.getRemark(), "开票:" + req.getRemark().trim()));
        }
        rentBillMapper.updateById(b);
        auditLogService.record("收租登记销项发票", "rent_bill", id, AuditLogService.EXECUTED,
                b.getBillNo() + " 发票号 " + b.getInvoiceNo() + " 金额 " + b.getInvoiceAmount());
        return toItem(load(id));
    }

    // ============ 退款(退款单·负额) ============

    /** 退款:对已核销单退回款项(生成负额退款单,ref_bill_id 追溯原单)。受锁账守卫。 */
    @Transactional
    public BillDtos.BillItem refund(Long id, BillDtos.RefundRequest req) {
        RentBill b = load(id);
        if (!"已核销".equals(b.getStatus())) {
            throw new BizException(400, "仅已核销单可退款,当前: " + b.getStatus());
        }
        BigDecimal amt = req != null && req.getAmount() != null ? req.getAmount()
                : (b.getReceivedAmount() != null ? b.getReceivedAmount() : b.getAmount());
        if (amt.signum() <= 0) {
            throw new BizException(400, "退款金额须 > 0");
        }
        if (amt.compareTo(b.getReceivedAmount() != null ? b.getReceivedAmount() : b.getAmount()) > 0) {
            throw new BizException(400, "退款金额不可超过已收额");
        }
        String period = LocalDate.now().format(YM);
        assertPeriodOpen(period);
        String reason = req != null && req.getReason() != null ? req.getReason() : "退款";

        RentBill rf = new RentBill();
        rf.setBillNo(b.getBillNo() + "-RF");
        rf.setContractId(b.getContractId());
        rf.setPeriodNo(b.getPeriodNo());
        rf.setDueDate(b.getDueDate());
        rf.setAmount(amt.negate());
        rf.setReceivedAmount(amt.negate());
        rf.setStatus("已核销");   // 退款即时出账
        rf.setBillKind("退款");
        rf.setRefBillId(id);
        rf.setMatchedAt(LocalDateTime.now());
        rf.setAccountPeriod(period);
        rf.setOperatorId(currentUserId());
        rf.setRemark("退款: " + reason);
        rentBillMapper.insert(rf);
        // 退款回单挂在新生成的退款单上;缺回单整笔回滚
        payProofService.bind(PayProofService.RENT_BILL, java.util.Collections.singletonList(rf.getId()), "退款",
                req == null ? null : req.getProofFileIds());

        auditLogService.record("收租退款", "rent_bill", id, AuditLogService.EXECUTED,
                "退款 " + amt + " 追溯 " + b.getBillNo() + " · " + reason);
        log.info("[退款] 原单 {} 退 {} 期 {} by {}", b.getBillNo(), amt, period, currentUserId());
        return toItem(rf);
    }

    // ============ M3-01 回填历史已核销单收入凭证(消稽核 matchedNoVoucher) ============

    /**
     * 为历史"已核销缺凭证"单补生成收入凭证(税务账+经营账)+ 回填 voucher_id。
     * M2 遗留的已核销单(voucher_id=NULL)一次性入账,钱该动没动稽核 matchedNoVoucher → 0。幂等(已过账跳过)。
     */
    @Transactional
    public VoucherDtos.BackfillResult backfillRentIncomeVouchers() {
        List<RentBill> matched = rentBillMapper.selectList(new LambdaQueryWrapper<RentBill>()
                .eq(RentBill::getStatus, "已核销")
                .isNull(RentBill::getVoucherId));
        VoucherDtos.BackfillResult r = new VoucherDtos.BackfillResult();
        List<String> details = new ArrayList<>();
        int posted = 0, voucherCount = 0;
        for (RentBill b : matched) {
            LocalDate bizDate = b.getAccountPeriod() != null
                    ? LocalDate.parse(b.getAccountPeriod() + "-01") : LocalDate.now();
            Long taxId = voucherService.postRentIncome(b.getId(), b.getAmount(), bizDate,
                    contractNo(b.getContractId()), b.getPeriodNo() != null ? b.getPeriodNo() : 0);
            b.setVoucherId(taxId);
            rentBillMapper.updateById(b);
            posted++;
            voucherCount += 2;   // 税务账 + 经营账
            details.add(b.getBillNo() + "(" + b.getBillKind() + ") → tax凭证#" + taxId + " +ops");
        }
        r.setScanned(matched.size());
        r.setPosted(posted);
        r.setVoucherCount(voucherCount);
        r.setDetails(details);
        log.info("[凭证回填] 已核销缺凭证 {} 单入账,生成凭证 {} 张", posted, voucherCount);
        return r;
    }

    // ============ M2-04 钱该动没动稽核 ============

    public BillDtos.CashCheck cashCheck() {
        LocalDate today = LocalDate.now();
        BillDtos.CashCheck cc = new BillDtos.CashCheck();

        // ① 到期未生成收租单:生效合同的计划行 due<=today 且未生成单
        List<String> notGen = new ArrayList<>();
        List<RentSchedule> overdueSchedules = rentScheduleMapper.selectList(new LambdaQueryWrapper<RentSchedule>()
                .le(RentSchedule::getDueDate, today)
                .ne(RentSchedule::getPlanStatus, "已生成单"));
        for (RentSchedule s : overdueSchedules) {
            Contract c = contractMapper.selectById(s.getContractId());
            if (c != null && "生效".equals(c.getStatus())) {
                notGen.add(c.getNo() + " 期" + s.getPeriodNo() + " 到期 " + s.getDueDate() + " 未生成收租单");
            }
        }

        // ② 已到账未核销:待收/逾期 但 received_amount>0(款到了没销账)
        List<String> notMatched = new ArrayList<>();
        List<RentBill> received = rentBillMapper.selectList(new LambdaQueryWrapper<RentBill>()
                .in(RentBill::getStatus, "待收", "逾期")
                .gt(RentBill::getReceivedAmount, BigDecimal.ZERO));
        for (RentBill b : received) {
            notMatched.add(b.getBillNo() + " 已收 " + b.getReceivedAmount() + " 但状态仍 " + b.getStatus());
        }

        // ③ 已核销缺凭证:已核销 且 voucher_id 为空(M2 恒亮·待 M3 凭证接入)
        List<String> noVoucher = new ArrayList<>();
        List<RentBill> matched = rentBillMapper.selectList(new LambdaQueryWrapper<RentBill>()
                .eq(RentBill::getStatus, "已核销")
                .isNull(RentBill::getVoucherId));
        for (RentBill b : matched) {
            noVoucher.add(b.getBillNo() + " 已核销 " + b.getAccountPeriod() + " 缺收入凭证(M3 接入)");
        }

        // ④ 已核销无回单(10-07 纪要):正常/罚息单核销了却没挂收款回单(多为上线前历史单,可补传)
        List<String> noProof = new ArrayList<>();
        List<RentBill> matchedAll = rentBillMapper.selectList(new LambdaQueryWrapper<RentBill>()
                .eq(RentBill::getStatus, "已核销")
                .in(RentBill::getBillKind, "正常", "罚息"));
        java.util.Map<Long, Integer> proofCounts = payProofService.countMap(PayProofService.RENT_BILL,
                matchedAll.stream().map(RentBill::getId).collect(java.util.stream.Collectors.toList()));
        for (RentBill b : matchedAll) {
            if (proofCounts.getOrDefault(b.getId(), 0) == 0) {
                noProof.add(b.getBillNo() + " 已核销 " + (b.getAccountPeriod() == null ? "" : b.getAccountPeriod()) + " 无收款回单");
            }
        }

        // ⑤ 已核销待开销项发票(V129)
        List<String> pendingInv = new ArrayList<>();
        int overdueInv = 0;
        for (RentBill b : matchedAll) {
            if ("待开票".equals(b.getInvoiceStatus())) {
                boolean over = b.getInvoiceDueDate() != null && b.getInvoiceDueDate().isBefore(today);
                if (over) overdueInv++;
                pendingInv.add(b.getBillNo() + " 应于 " + (b.getInvoiceDueDate() == null ? "—" : b.getInvoiceDueDate())
                        + " 前开销项专票" + (over ? "(已超期)" : ""));
            }
        }

        cc.setBillNotGenerated(notGen.size());
        cc.setReceivedNotMatched(notMatched.size());
        cc.setMatchedNoVoucher(noVoucher.size());
        cc.setMatchedNoProof(noProof.size());
        cc.setPendingInvoice(pendingInv.size());
        cc.setOverdueInvoice(overdueInv);
        cc.setBillNotGeneratedDetail(notGen);
        cc.setReceivedNotMatchedDetail(notMatched);
        cc.setMatchedNoVoucherDetail(noVoucher);
        cc.setMatchedNoProofDetail(noProof);
        cc.setPendingInvoiceDetail(pendingInv);
        cc.setAllClear(notGen.isEmpty() && notMatched.isEmpty() && noVoucher.isEmpty() && noProof.isEmpty() && overdueInv == 0);
        return cc;
    }

    // ============ 工具 ============

    /** 锁账守卫:period(YYYY-MM) 在 BOOK 账套 is_locked=1 → 拒写(只走上期调整);无期间行=开放。 */
    private void assertPeriodOpen(String period) {
        AccountingPeriod ap = accountingPeriodMapper.selectOne(new LambdaQueryWrapper<AccountingPeriod>()
                .eq(AccountingPeriod::getPeriod, period)
                .eq(AccountingPeriod::getBook, BOOK)
                .last("limit 1"));
        if (ap != null && Integer.valueOf(1).equals(ap.getIsLocked())) {
            throw new BizException(400, "会计期 " + period + "(" + BOOK + ")已锁账,禁止写入;请走上期调整(P0-F 锁账守卫)");
        }
    }

    private int leadDays() {
        BigDecimal v = safeValue("rent_bill_gen_lead_days", "");
        return v != null && v.intValue() >= 0 ? v.intValue() : 3;
    }

    private BillDtos.BillItem toItem(RentBill b) {
        boolean seeAmount = true; // 收款额财务/老板/业务均可见(成本类才打码);收租单金额=对客应收,非成本
        BillDtos.BillItem it = new BillDtos.BillItem();
        it.setId(b.getId());
        it.setBillNo(b.getBillNo());
        it.setContractId(b.getContractId());
        it.setContractNo(contractNo(b.getContractId()));
        it.setCustomerName(customerNameOfContract(b.getContractId()));
        it.setPeriodNo(b.getPeriodNo());
        it.setDueDate(b.getDueDate());
        it.setAmount(b.getAmount());
        it.setReceivedAmount(b.getReceivedAmount());
        BigDecimal rem = b.getAmount() == null ? BigDecimal.ZERO
                : b.getAmount().subtract(b.getReceivedAmount() == null ? BigDecimal.ZERO : b.getReceivedAmount()).max(BigDecimal.ZERO);
        it.setRemainingAmount(rem);
        it.setStatus(b.getStatus());
        it.setBillKind(b.getBillKind());
        it.setMatchedAt(b.getMatchedAt());
        it.setAccountPeriod(b.getAccountPeriod());
        it.setReversesId(b.getReversesId());
        it.setVoucherId(b.getVoucherId());
        it.setInvoiceStatus(b.getInvoiceStatus() == null ? "未开票" : b.getInvoiceStatus());
        it.setInvoiceNo(b.getInvoiceNo());
        it.setInvoiceDate(b.getInvoiceDate());
        it.setInvoiceAmount(b.getInvoiceAmount());
        it.setInvoiceDueDate(b.getInvoiceDueDate());
        it.setInvoiceTaxRate(b.getInvoiceTaxRate());
        it.setInvoiceOverdue("待开票".equals(b.getInvoiceStatus()) && b.getInvoiceDueDate() != null
                && b.getInvoiceDueDate().isBefore(LocalDate.now()));
        it.setRemark(b.getRemark());
        boolean isOverdue = ("待收".equals(b.getStatus()) || "逾期".equals(b.getStatus()) || "部分已收".equals(b.getStatus()))
                && b.getDueDate() != null && b.getDueDate().isBefore(LocalDate.now());
        it.setOverdue(isOverdue);
        it.setOverdueDays(isOverdue ? (int) ChronoUnit.DAYS.between(b.getDueDate(), LocalDate.now()) : 0);
        // seeAmount 占位:成本口径打码在采购/设备模块;此处保持可见
        if (!seeAmount) {
            it.setAmount(null);
            it.setReceivedAmount(null);
        }
        return it;
    }

    /**
     * 收租单号:RB-{合同号}-P{期次};同期若已存在(如原单红冲后重新生成)追加 -G{n} 保证 bill_no 唯一。
     * 红冲→回退计划→再生成 是合法闭环,不可因单号撞车 500。
     */
    private String genBillNo(Contract c, int periodNo) {
        String base = "RB-" + c.getNo() + "-P" + String.format("%02d", periodNo);
        int existing = rentBillMapper.selectList(new LambdaQueryWrapper<RentBill>()
                .eq(RentBill::getContractId, c.getId())
                .eq(RentBill::getPeriodNo, periodNo)
                .eq(RentBill::getBillKind, "正常")).size();
        return existing == 0 ? base : base + "-G" + (existing + 1);
    }

    private RentBill load(Long id) {
        RentBill b = rentBillMapper.selectById(id);
        if (b == null || Integer.valueOf(1).equals(b.getIsDeleted())) {
            throw new BizException(404, "收租单不存在: id=" + id);
        }
        return b;
    }

    private String appendRemark(String base, String add) {
        if (add == null) {
            return base;
        }
        return (base == null || base.isEmpty()) ? add : base + " | " + add;
    }

    private Long currentUserId() {
        return UserContext.get() != null ? UserContext.get().getUserId() : null;
    }

    private BigDecimal safeValue(String ruleKey, String scopeKey) {
        try {
            return rules.getValue(ruleKey, scopeKey, LocalDate.now());
        } catch (Exception e) {
            return null;
        }
    }

    private String contractNo(Long contractId) {
        if (contractId == null) {
            return null;
        }
        Contract c = contractMapper.selectById(contractId);
        return c != null ? c.getNo() : ("合同#" + contractId);
    }

    private String customerNameOfContract(Long contractId) {
        if (contractId == null) {
            return null;
        }
        Contract c = contractMapper.selectById(contractId);
        if (c == null) {
            return null;
        }
        Customer cust = customerMapper.selectById(c.getCustomerId());
        return cust != null ? cust.getName() : ("客户#" + c.getCustomerId());
    }

    // DataScope import 占位:保留成本可见性判断接口一致性(收租额非成本,当前全可见)
    @SuppressWarnings("unused")
    private boolean seeCost() {
        return DataScope.canSeeCost(UserContext.getRole());
    }
}
