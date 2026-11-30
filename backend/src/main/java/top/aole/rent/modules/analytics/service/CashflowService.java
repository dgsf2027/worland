package top.aole.rent.modules.analytics.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import top.aole.rent.modules.analytics.dto.CashflowDtos;
import top.aole.rent.modules.billing.domain.RentBill;
import top.aole.rent.modules.billing.mapper.RentBillMapper;
import top.aole.rent.modules.contract.domain.Contract;
import top.aole.rent.modules.contract.domain.RentSchedule;
import top.aole.rent.modules.contract.mapper.ContractMapper;
import top.aole.rent.modules.contract.mapper.RentScheduleMapper;
import top.aole.rent.modules.contract.service.PaymentDueDateCalculator;
import top.aole.rent.modules.customer.domain.Customer;
import top.aole.rent.modules.customer.mapper.CustomerMapper;
import top.aole.rent.modules.distribution.domain.Investor;
import top.aole.rent.modules.distribution.mapper.InvestorMapper;
import top.aole.rent.modules.expense.dto.ExpenseDtos;
import top.aole.rent.modules.expense.service.OperatingExpenseService;
import top.aole.rent.modules.pcontract.domain.PurchaseContract;
import top.aole.rent.modules.pcontract.domain.PurchaseContractTerm;
import top.aole.rent.modules.pcontract.domain.SupplierPayment;
import top.aole.rent.modules.pcontract.mapper.PurchaseContractMapper;
import top.aole.rent.modules.pcontract.mapper.PurchaseContractTermMapper;
import top.aole.rent.modules.pcontract.mapper.SupplierPaymentMapper;
import top.aole.rent.modules.purchase.domain.Payable;
import top.aole.rent.modules.purchase.domain.PurchaseIn;
import top.aole.rent.modules.purchase.mapper.PayableMapper;
import top.aole.rent.modules.purchase.mapper.PurchaseInMapper;
import top.aole.rent.modules.supplier.domain.Supplier;
import top.aole.rent.modules.supplier.mapper.SupplierMapper;
import top.aole.rent.modules.workbench.service.WorkbenchCashWaterlineService;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 资金调度与预测服务（M3-05 / V134 重构）：
 * <ul>
 *   <li>应收：只认生效未删除合同，精准扣减「部分已收」租金单；</li>
 *   <li>应付：合并「采购合同 40/30/30 月结未付节点」+「未绑合同的独立采购单待付」，彻底消除假绿灯；</li>
 *   <li>水位线：叠加当前校准银行余额 + 勾选的固定运营费模板，与经营驾驶舱 100% 同源。</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class CashflowService {

    private final RentScheduleMapper rentScheduleMapper;
    private final ContractMapper contractMapper;
    private final RentBillMapper rentBillMapper;
    private final PayableMapper payableMapper;
    private final InvestorMapper investorMapper;

    @Autowired(required = false) private PurchaseContractMapper pcMapper;
    @Autowired(required = false) private PurchaseContractTermMapper pcTermMapper;
    @Autowired(required = false) private SupplierPaymentMapper spMapper;
    @Autowired(required = false) private PurchaseInMapper purchaseInMapper;
    @Autowired(required = false) private CustomerMapper customerMapper;
    @Autowired(required = false) private SupplierMapper supplierMapper;
    @Autowired(required = false) private WorkbenchCashWaterlineService waterlineService;
    @Autowired(required = false) private OperatingExpenseService operatingExpenseService;

    private static final BigDecimal ZERO = BigDecimal.ZERO;
    private static final DateTimeFormatter YM = DateTimeFormatter.ofPattern("yyyy-MM");

    public CashflowDtos.Cashflow cashflow(Integer months) {
        int n = months != null && months > 0 ? months : 12;
        LocalDate asOf = LocalDate.now();

        List<Uncollected> receivables = uncollectedReceivables();
        List<UnpaidOutflow> outflows = unifiedUnpaidPayables();

        CashflowDtos.Cashflow cf = new CashflowDtos.Cashflow();
        cf.setAsOf(asOf);
        cf.setReceivable(receivableBucket(receivables, asOf));
        cf.setPayable(payableBucket(outflows, asOf));

        BigDecimal opening = waterlineService != null ? nz(waterlineService.savedCashBalance()) : ZERO;
        BigDecimal monthlyExpOut = operatingExpenseService != null ? nz(operatingExpenseService.monthlyWaterlineOutflow()) : ZERO;
        cf.setOpeningCashBalance(scale2(opening));

        List<CashflowDtos.MonthFlow> mfList = forecast(receivables, outflows, opening, monthlyExpOut, asOf, n);
        cf.setForecast(mfList);

        BigDecimal minBal = null;
        String minMonth = null;
        for (CashflowDtos.MonthFlow mf : mfList) {
            if (minBal == null || mf.getEndingBalance().compareTo(minBal) < 0) {
                minBal = mf.getEndingBalance();
                minMonth = mf.getPeriod();
            }
        }
        cf.setMinForecastBalance(scale2(minBal == null ? opening : minBal));
        cf.setMinForecastMonth(minMonth);

        cf.setLeverage(leverage(outflows));
        cf.setNetPosition(scale2(cf.getReceivable().getTotal().subtract(cf.getPayable().getTotal())));

        // 未来 30 天（含逾期）逐笔排款清单
        LocalDate horizon30 = asOf.plusDays(30);
        BigDecimal in30 = ZERO, out30 = ZERO;
        List<CashflowDtos.ScheduleItem> upcoming = new ArrayList<>();
        for (Uncollected u : receivables) {
            if (u.dueDate != null && !u.dueDate.isAfter(horizon30)) {
                in30 = in30.add(u.amount);
                CashflowDtos.ScheduleItem it = new CashflowDtos.ScheduleItem();
                it.setDirection("IN");
                it.setDueDate(u.dueDate);
                it.setDaysToDue(ChronoUnit.DAYS.between(asOf, u.dueDate));
                it.setCounterparty(u.customerName != null ? u.customerName : "承租客户");
                it.setDocNo(u.contractNo);
                it.setStage(u.periodNo != null ? "第" + u.periodNo + "期租金" : "租金");
                it.setAmount(scale2(u.amount));
                it.setOverdue(u.dueDate.isBefore(asOf));
                upcoming.add(it);
            }
        }
        for (UnpaidOutflow p : outflows) {
            if (p.dueDate != null && !p.dueDate.isAfter(horizon30)) {
                out30 = out30.add(p.amount);
                CashflowDtos.ScheduleItem it = new CashflowDtos.ScheduleItem();
                it.setDirection("OUT");
                it.setDueDate(p.dueDate);
                it.setDaysToDue(ChronoUnit.DAYS.between(asOf, p.dueDate));
                it.setCounterparty(p.supplierName != null ? p.supplierName : "上游供应商");
                it.setDocNo(p.contractNo);
                it.setStage(p.stage != null ? p.stage : "采购应付");
                it.setAmount(scale2(p.amount));
                it.setOverdue(p.dueDate.isBefore(asOf));
                upcoming.add(it);
            }
        }
        upcoming.sort(Comparator.comparing(CashflowDtos.ScheduleItem::getDueDate)
                .thenComparing(CashflowDtos.ScheduleItem::getDirection));
        cf.setUpcoming30dInflow(scale2(in30));
        cf.setUpcoming30dOutflow(scale2(out30));
        cf.setUpcomingItems(upcoming);

        // 本金回本进度 & 2241 关联往来余额
        BigDecimal totalPrincipal = computeTotalPurchasePrincipal();
        BigDecimal totalCollected = computeTotalRentCollected();
        cf.setTotalPurchasePrincipal(scale2(totalPrincipal));
        cf.setTotalRentCollected(scale2(totalCollected));
        cf.setPrincipalRecoveryPct(totalPrincipal.signum() > 0
                ? totalCollected.multiply(BigDecimal.valueOf(100)).divide(totalPrincipal, 2, RoundingMode.HALF_UP)
                : ZERO);
        if (operatingExpenseService != null) {
            ExpenseDtos.SummaryResp expSum = operatingExpenseService.summary(null);
            cf.setRelatedPartyPayable(scale2(expSum.getRelatedPartyBalanceTotal()));
        }
        return cf;
    }

    // ---------- 应收未收（精准扣减部分收款） ----------

    public static class Uncollected {
        public final BigDecimal amount;
        public final LocalDate dueDate;
        public final String contractNo;
        public final String customerName;
        public final Integer periodNo;

        Uncollected(BigDecimal amount, LocalDate dueDate, String contractNo, String customerName, Integer periodNo) {
            this.amount = amount;
            this.dueDate = dueDate;
            this.contractNo = contractNo;
            this.customerName = customerName;
            this.periodNo = periodNo;
        }
    }

    /** 统一待付应付条目（采购合同月结节点 + 独立采购单应付，不重算、不漏账）。 */
    public static class UnpaidOutflow {
        public final Long id;
        public final Long purchaseInId;
        public final String supplierName;
        public final String contractNo;
        public final String stage;
        public final LocalDate dueDate;
        public final BigDecimal amount;

        UnpaidOutflow(Long id, Long purchaseInId, String supplierName, String contractNo,
                      String stage, LocalDate dueDate, BigDecimal amount) {
            this.id = id;
            this.purchaseInId = purchaseInId;
            this.supplierName = supplierName;
            this.contractNo = contractNo;
            this.stage = stage;
            this.dueDate = dueDate;
            this.amount = amount;
        }
    }

    public List<Uncollected> uncollectedReceivables() {
        List<RentSchedule> schedules = rentScheduleMapper.selectList(new LambdaQueryWrapper<RentSchedule>()
                .eq(RentSchedule::getIsDeleted, 0));
        Map<Long, Contract> liveContractMap = liveContractMap(schedules);
        Map<Long, String> custNameMap = loadCustomerNames(liveContractMap);

        List<Long> billIds = new ArrayList<>();
        for (RentSchedule s : schedules) {
            if (s.getRentBillId() != null) billIds.add(s.getRentBillId());
        }
        Map<Long, RentBill> billMap = new HashMap<>();
        if (!billIds.isEmpty()) {
            for (RentBill b : rentBillMapper.selectBatchIds(billIds)) {
                billMap.put(b.getId(), b);
            }
        }
        List<Uncollected> out = new ArrayList<>();
        for (RentSchedule s : schedules) {
            Contract c = liveContractMap.get(s.getContractId());
            if (c == null) continue;
            BigDecimal amt = nz(s.getAmount());
            if (s.getRentBillId() != null) {
                RentBill b = billMap.get(s.getRentBillId());
                if (b != null) {
                    if ("已核销".equals(b.getStatus()) || "红冲".equals(b.getStatus())) continue;
                    amt = nz(b.getAmount()).subtract(nz(b.getReceivedAmount())).max(ZERO);
                }
            }
            if (amt.signum() > 0) {
                out.add(new Uncollected(amt, s.getDueDate(), c.getNo(),
                        custNameMap.get(c.getCustomerId()), s.getPeriodNo()));
            }
        }
        return out;
    }

    /** 合并采购合同 40/30/30 月结未付节点 + 未关联采购合同的独立采购单待付应付。 */
    public List<UnpaidOutflow> unifiedUnpaidPayables() {
        List<UnpaidOutflow> out = new ArrayList<>();
        Set<Long> activePcIds = new HashSet<>();
        Map<Long, String> supNames = loadSupplierNames();

        if (pcMapper != null && pcTermMapper != null) {
            List<PurchaseContract> pcs = pcMapper.selectList(new LambdaQueryWrapper<PurchaseContract>()
                    .ne(PurchaseContract::getStatus, "作废")
                    .ne(PurchaseContract::getStatus, "已结清"));
            for (PurchaseContract pc : pcs) {
                activePcIds.add(pc.getId());
                BigDecimal pcPaid = ZERO;
                if (spMapper != null) {
                    for (SupplierPayment sp : spMapper.selectList(new LambdaQueryWrapper<SupplierPayment>()
                            .eq(SupplierPayment::getPcId, pc.getId())
                            .eq(SupplierPayment::getStatus, "有效"))) {
                        pcPaid = pcPaid.add(nz(sp.getAmount()));
                    }
                }
                List<PurchaseContractTerm> terms = pcTermMapper.selectList(new LambdaQueryWrapper<PurchaseContractTerm>()
                        .eq(PurchaseContractTerm::getPcId, pc.getId())
                        .orderByAsc(PurchaseContractTerm::getSortNo)
                        .orderByAsc(PurchaseContractTerm::getId));
                BigDecimal remainPaid = pcPaid;
                for (PurchaseContractTerm term : terms) {
                    BigDecimal tAmt = nz(term.getAmount());
                    if (tAmt.signum() <= 0 && term.getRatio() != null && pc.getTotalAmount() != null) {
                        tAmt = pc.getTotalAmount().multiply(term.getRatio()).setScale(2, RoundingMode.HALF_UP);
                    }
                    BigDecimal covered = remainPaid.min(tAmt);
                    remainPaid = remainPaid.subtract(covered);
                    BigDecimal unpaid = tAmt.subtract(covered);
                    if (unpaid.signum() <= 0) continue;

                    LocalDate due = term.getDueDate();
                    if (due == null) {
                        LocalDate base = pc.getAuditPassDate() != null ? pc.getAuditPassDate()
                                : (pc.getAcceptanceDate() != null ? pc.getAcceptanceDate() : pc.getSignedDate());
                        due = PaymentDueDateCalculator.computeDueDate(base, term.getDueRule(), term.getDueDays(), term.getDueDayOfMonth());
                    }
                    String supName = supNames.getOrDefault(pc.getSupplierId(), "供应商#" + pc.getSupplierId());
                    out.add(new UnpaidOutflow(term.getId(), null, supName, pc.getContractNo(),
                            term.getStageName(), due, scale2(unpaid)));
                }
            }
        }

        // 未关联活跃采购合同的独立采购单应付（不重复计数）
        Set<Long> pcLinkedPoIds = new HashSet<>();
        if (purchaseInMapper != null && !activePcIds.isEmpty()) {
            for (PurchaseIn po : purchaseInMapper.selectList(new LambdaQueryWrapper<PurchaseIn>()
                    .eq(PurchaseIn::getIsDeleted, 0)
                    .in(PurchaseIn::getPcId, activePcIds))) {
                pcLinkedPoIds.add(po.getId());
            }
        }
        List<Payable> payables = payableMapper.selectList(new LambdaQueryWrapper<Payable>()
                .eq(Payable::getStatus, "待付"));
        for (Payable p : payables) {
            if (p.getPurchaseInId() != null && pcLinkedPoIds.contains(p.getPurchaseInId())) continue;
            if (nz(p.getAmount()).signum() <= 0) continue;
            out.add(new UnpaidOutflow(p.getId(), p.getPurchaseInId(), "采购入库单#" + p.getPurchaseInId(),
                    "PO#" + p.getPurchaseInId(), p.getStage(), p.getDueDate(), scale2(p.getAmount())));
        }
        out.sort(Comparator.comparing(o -> o.dueDate, Comparator.nullsLast(Comparator.naturalOrder())));
        return out;
    }

    private Map<Long, Contract> liveContractMap(List<RentSchedule> schedules) {
        Set<Long> ids = new HashSet<>();
        for (RentSchedule s : schedules) {
            if (s.getContractId() != null) ids.add(s.getContractId());
        }
        Map<Long, Contract> map = new HashMap<>();
        if (ids.isEmpty()) return map;
        for (Contract c : contractMapper.selectList(new LambdaQueryWrapper<Contract>()
                .in(Contract::getId, ids)
                .ne(Contract::getStatus, "已作废"))) {
            map.put(c.getId(), c);
        }
        return map;
    }

    private Map<Long, String> loadCustomerNames(Map<Long, Contract> ctMap) {
        Map<Long, String> res = new HashMap<>();
        if (customerMapper == null || ctMap.isEmpty()) return res;
        Set<Long> cids = new HashSet<>();
        for (Contract c : ctMap.values()) {
            if (c.getCustomerId() != null) cids.add(c.getCustomerId());
        }
        if (cids.isEmpty()) return res;
        for (Customer cu : customerMapper.selectBatchIds(cids)) {
            res.put(cu.getId(), cu.getName());
        }
        return res;
    }

    private Map<Long, String> loadSupplierNames() {
        Map<Long, String> res = new HashMap<>();
        if (supplierMapper == null) return res;
        for (Supplier s : supplierMapper.selectList(null)) {
            res.put(s.getId(), s.getName());
        }
        return res;
    }

    private BigDecimal computeTotalPurchasePrincipal() {
        if (pcMapper == null) return ZERO;
        BigDecimal sum = ZERO;
        for (PurchaseContract pc : pcMapper.selectList(new LambdaQueryWrapper<PurchaseContract>()
                .ne(PurchaseContract::getStatus, "作废"))) {
            sum = sum.add(nz(pc.getTotalAmount()));
        }
        return sum;
    }

    private BigDecimal computeTotalRentCollected() {
        BigDecimal sum = ZERO;
        for (RentBill b : rentBillMapper.selectList(new LambdaQueryWrapper<RentBill>()
                .eq(RentBill::getIsDeleted, 0)
                .eq(RentBill::getBillKind, "正常")
                .ne(RentBill::getStatus, "红冲"))) {
            sum = sum.add(nz(b.getReceivedAmount()));
        }
        return sum;
    }

    // ---------- 分层 ----------

    private CashflowDtos.Bucket receivableBucket(List<Uncollected> rs, LocalDate asOf) {
        LocalDate oneYear = asOf.plusYears(1);
        BigDecimal within = ZERO, beyond = ZERO;
        for (Uncollected u : rs) {
            if (u.dueDate != null && u.dueDate.isAfter(oneYear)) beyond = beyond.add(u.amount);
            else within = within.add(u.amount);
        }
        return bucket(within, beyond, rs.size());
    }

    private CashflowDtos.Bucket payableBucket(List<UnpaidOutflow> ps, LocalDate asOf) {
        LocalDate oneYear = asOf.plusYears(1);
        BigDecimal within = ZERO, beyond = ZERO;
        for (UnpaidOutflow p : ps) {
            if (p.dueDate != null && p.dueDate.isAfter(oneYear)) beyond = beyond.add(p.amount);
            else within = within.add(p.amount);
        }
        return bucket(within, beyond, ps.size());
    }

    private CashflowDtos.Bucket bucket(BigDecimal within, BigDecimal beyond, int count) {
        CashflowDtos.Bucket b = new CashflowDtos.Bucket();
        b.setWithin1Year(scale2(within));
        b.setBeyond1Year(scale2(beyond));
        b.setTotal(scale2(within.add(beyond)));
        b.setCount(count);
        return b;
    }

    // ---------- 未来 N 月真实银行余额预测曲线 ----------

    private List<CashflowDtos.MonthFlow> forecast(List<Uncollected> rs, List<UnpaidOutflow> ps,
                                                  BigDecimal openingCash, BigDecimal monthlyExpOut,
                                                  LocalDate asOf, int n) {
        YearMonth startYm = YearMonth.from(asOf);
        Map<String, BigDecimal> inflow = new HashMap<>();
        Map<String, BigDecimal> outflow = new HashMap<>();
        BigDecimal overdueOutflowBeforeStart = ZERO;

        for (Uncollected u : rs) {
            if (u.dueDate != null) {
                inflow.merge(u.dueDate.format(YM), u.amount, BigDecimal::add);
            }
        }
        for (UnpaidOutflow p : ps) {
            if (p.dueDate != null) {
                YearMonth ym = YearMonth.from(p.dueDate);
                if (ym.isBefore(startYm)) {
                    overdueOutflowBeforeStart = overdueOutflowBeforeStart.add(p.amount);
                } else {
                    outflow.merge(p.dueDate.format(YM), p.amount, BigDecimal::add);
                }
            }
        }
        List<CashflowDtos.MonthFlow> out = new ArrayList<>();
        YearMonth cur = startYm;
        BigDecimal cumulative = ZERO;
        BigDecimal runningBal = openingCash.subtract(overdueOutflowBeforeStart);
        for (int i = 0; i < n; i++) {
            String key = cur.format(YM);
            BigDecimal in = inflow.getOrDefault(key, ZERO);
            BigDecimal out2 = outflow.getOrDefault(key, ZERO).add(monthlyExpOut);
            BigDecimal net = in.subtract(out2);
            cumulative = cumulative.add(net);
            runningBal = runningBal.add(net);
            CashflowDtos.MonthFlow mf = new CashflowDtos.MonthFlow();
            mf.setPeriod(key);
            mf.setInflow(scale2(in));
            mf.setOutflow(scale2(out2));
            mf.setNet(scale2(net));
            mf.setCumulative(scale2(cumulative));
            mf.setEndingBalance(scale2(runningBal));
            out.add(mf);
            cur = cur.plusMonths(1);
        }
        return out;
    }

    private CashflowDtos.Leverage leverage(List<UnpaidOutflow> ps) {
        BigDecimal own = ZERO;
        for (Investor iv : investorMapper.selectList(new LambdaQueryWrapper<Investor>().eq(Investor::getActive, 1))) {
            own = own.add(nz(iv.getAmount()));
        }
        BigDecimal supplier = ZERO;
        for (UnpaidOutflow p : ps) supplier = supplier.add(nz(p.amount));
        CashflowDtos.Leverage l = new CashflowDtos.Leverage();
        l.setOwnCapital(scale2(own));
        l.setSupplierCredit(scale2(supplier.max(ZERO)));
        l.setFinancing(ZERO);
        l.setTotal(scale2(own.add(supplier.max(ZERO))));
        l.setNote("自有实缴出资 + 供应商月结应付账期");
        return l;
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? ZERO : v;
    }

    private static BigDecimal scale2(BigDecimal v) {
        return nz(v).setScale(2, RoundingMode.HALF_UP);
    }
}
