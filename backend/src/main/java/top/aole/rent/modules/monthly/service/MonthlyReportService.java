package top.aole.rent.modules.monthly.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import top.aole.rent.common.auth.CurrentUser;
import top.aole.rent.common.auth.UserContext;
import top.aole.rent.modules.analytics.dto.CashflowDtos;
import top.aole.rent.modules.analytics.service.CashflowService;
import top.aole.rent.modules.asset.domain.Asset;
import top.aole.rent.modules.asset.domain.AssetDepreciationLine;
import top.aole.rent.modules.asset.mapper.AssetDepreciationLineMapper;
import top.aole.rent.modules.asset.mapper.AssetMapper;
import top.aole.rent.modules.billing.domain.AccountingPeriod;
import top.aole.rent.modules.billing.domain.RentBill;
import top.aole.rent.modules.billing.mapper.AccountingPeriodMapper;
import top.aole.rent.modules.billing.mapper.RentBillMapper;
import top.aole.rent.modules.contract.domain.Contract;
import top.aole.rent.modules.contract.mapper.ContractMapper;
import top.aole.rent.modules.customer.domain.Customer;
import top.aole.rent.modules.customer.mapper.CustomerMapper;
import top.aole.rent.modules.distribution.dto.DistributionDtos;
import top.aole.rent.modules.distribution.service.DistributionService;
import top.aole.rent.modules.expense.dto.ExpenseDtos;
import top.aole.rent.modules.expense.service.OperatingExpenseService;
import top.aole.rent.modules.finance.domain.LedgerBook;
import top.aole.rent.modules.finance.domain.Voucher;
import top.aole.rent.modules.finance.domain.VoucherLine;
import top.aole.rent.modules.finance.dto.VoucherDtos;
import top.aole.rent.modules.finance.mapper.LedgerBookMapper;
import top.aole.rent.modules.finance.mapper.VoucherLineMapper;
import top.aole.rent.modules.finance.mapper.VoucherMapper;
import top.aole.rent.modules.finance.service.TaxComplianceService;
import top.aole.rent.modules.monthly.dto.MonthlyDtos;
import top.aole.rent.modules.project.domain.Project;
import top.aole.rent.modules.project.mapper.ProjectMapper;
import top.aole.rent.modules.purchase.mapper.PayableMapper;
import top.aole.rent.modules.workbench.service.WorkbenchCashWaterlineService;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * 月度经营与财务报表聚合服务（M3-07 / V134 重构为三主表 + 三附表）。
 * 单一真相源：利润取 ops 经营账、资金收支含租金实收与供应商货架付款、往来合并采购合同月结应付与 2241 关联挂账、
 * 家底表整合银行存款 + 应收 + 设备净值 vs 供应商应付 + 关联挂账 + 实缴出资。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MonthlyReportService {

    private final RentBillMapper rentBillMapper;
    private final AccountingPeriodMapper accountingPeriodMapper;
    private final LedgerBookMapper ledgerBookMapper;
    private final VoucherMapper voucherMapper;
    private final VoucherLineMapper voucherLineMapper;
    private final CashflowService cashflowService;
    private final PayableMapper payableMapper;
    private final AssetMapper assetMapper;
    private final AssetDepreciationLineMapper depreciationLineMapper;
    private final DistributionService distributionService;

    @Autowired(required = false) private OperatingExpenseService operatingExpenseService;
    @Autowired(required = false) private ContractMapper contractMapper;
    @Autowired(required = false) private CustomerMapper customerMapper;
    @Autowired(required = false) private ProjectMapper projectMapper;
    @Autowired(required = false) private WorkbenchCashWaterlineService waterlineService;
    @Autowired(required = false) private TaxComplianceService taxComplianceService;

    private static final BigDecimal ZERO = BigDecimal.ZERO;
    private static final String ACC_BANK = "1002";
    private static final List<String> DIST_VISIBLE_ROLES =
            java.util.Arrays.asList("老板", "财务", "GP", "LP");

    // ============================== 报表包总览 ==============================

    public MonthlyDtos.PackageResp buildPackage(String period) {
        List<String> periods = availablePeriods();
        String p = resolvePeriod(period, periods);

        MonthlyDtos.PackageResp resp = new MonthlyDtos.PackageResp();
        resp.setPeriod(p);
        resp.setPeriods(periods);
        resp.setDataAsOf(java.time.LocalDateTime.now());
        resp.setLocked(isOpsLocked(p));

        MonthlyDtos.RentLedger rl = rentLedger(p);
        MonthlyDtos.ProfitStatement pl = profitStatement(p);
        MonthlyDtos.CashflowSheet cs = cashflowSheet(p);
        MonthlyDtos.DueSheet ds = dueSheet();
        MonthlyDtos.AssetSnapshot as = assetSnapshot(p);

        resp.setRentLedger(rl);
        resp.setProfit(pl);
        resp.setCashflow(cs);
        resp.setDueSheet(ds);
        resp.setAsset(as);
        resp.setBalanceSheet(balanceSnapshot(cs, ds, as));
        applyDistribution(resp, p);
        return resp;
    }

    public List<String> availablePeriods() {
        TreeSet<String> set = new TreeSet<>(Comparator.reverseOrder());
        for (LedgerBook lb : ledgerBookMapper.selectList(new LambdaQueryWrapper<LedgerBook>()
                .eq(LedgerBook::getBook, "ops").select(LedgerBook::getPeriod))) {
            if (lb.getPeriod() != null) set.add(lb.getPeriod());
        }
        for (RentBill b : rentBillMapper.selectList(new LambdaQueryWrapper<RentBill>()
                .eq(RentBill::getIsDeleted, 0).isNotNull(RentBill::getAccountPeriod)
                .select(RentBill::getAccountPeriod))) {
            if (b.getAccountPeriod() != null && !b.getAccountPeriod().isEmpty()) {
                set.add(b.getAccountPeriod());
            }
        }
        if (set.isEmpty()) {
            set.add(LocalDate.now().toString().substring(0, 7));
        }
        return new ArrayList<>(set);
    }

    private String resolvePeriod(String period, List<String> periods) {
        if (period != null && !period.isEmpty()) return period;
        return periods.get(0);
    }

    private boolean isOpsLocked(String period) {
        AccountingPeriod ap = accountingPeriodMapper.selectOne(new LambdaQueryWrapper<AccountingPeriod>()
                .eq(AccountingPeriod::getPeriod, period)
                .eq(AccountingPeriod::getBook, "ops")
                .last("LIMIT 1"));
        return ap != null && Integer.valueOf(1).equals(ap.getIsLocked());
    }

    // ============================== ① 客户应收与账龄台账 ==============================

    public MonthlyDtos.RentLedger rentLedger(String period) {
        MonthlyDtos.RentLedger led = new MonthlyDtos.RentLedger();
        led.setPeriod(period);
        List<RentBill> bills = rentBillMapper.selectList(new LambdaQueryWrapper<RentBill>()
                .eq(RentBill::getIsDeleted, 0)
                .eq(RentBill::getAccountPeriod, period)
                .orderByAsc(RentBill::getDueDate));

        Map<Long, Contract> ctMap = loadContractMap(bills);
        Map<Long, String> custMap = loadCustomerMap(ctMap);

        BigDecimal receivable = ZERO, received = ZERO;
        BigDecimal agingNormal = ZERO, aging1to7 = ZERO, aging8to15 = ZERO, agingOver15 = ZERO;
        int matched = 0, overdue = 0;
        LocalDate today = LocalDate.now();
        for (RentBill b : bills) {
            Contract c = b.getContractId() == null ? null : ctMap.get(b.getContractId());
            MonthlyDtos.RentLedgerRow row = new MonthlyDtos.RentLedgerRow();
            row.setBillId(b.getId());
            row.setBillNo(b.getBillNo());
            row.setContractNo(c != null && c.getNo() != null ? c.getNo()
                    : (b.getContractId() == null ? null : "合同#" + b.getContractId()));
            row.setCustomerName(c != null && c.getCustomerId() != null ? custMap.get(c.getCustomerId()) : null);
            row.setPeriodNo(b.getPeriodNo());
            row.setDueDate(b.getDueDate());
            row.setAmount(nz(b.getAmount()));
            row.setReceivedAmount(nz(b.getReceivedAmount()));
            row.setStatus(b.getStatus());
            row.setBillKind(b.getBillKind());
            BigDecimal unpaid = nz(b.getAmount()).subtract(nz(b.getReceivedAmount())).max(ZERO);
            boolean isOverdue = !"已核销".equals(b.getStatus()) && !"红冲".equals(b.getStatus())
                    && b.getDueDate() != null && b.getDueDate().isBefore(today) && unpaid.signum() > 0;
            long odDays = isOverdue ? ChronoUnit.DAYS.between(b.getDueDate(), today) : 0L;
            row.setOverdue(isOverdue);
            row.setOverdueDays(odDays);
            led.getRows().add(row);

            receivable = receivable.add(nz(b.getAmount()));
            received = received.add(nz(b.getReceivedAmount()));
            if ("已核销".equals(b.getStatus())) matched++;
            if (isOverdue) {
                overdue++;
                if (odDays <= 7) aging1to7 = aging1to7.add(unpaid);
                else if (odDays <= 15) aging8to15 = aging8to15.add(unpaid);
                else agingOver15 = agingOver15.add(unpaid);
            } else if (unpaid.signum() > 0 && !"红冲".equals(b.getStatus())) {
                agingNormal = agingNormal.add(unpaid);
            }
        }
        led.setBillCount(bills.size());
        led.setMatchedCount(matched);
        led.setOverdueCount(overdue);
        led.setTotalReceivable(scale2(receivable));
        led.setTotalReceived(scale2(received));
        led.setTotalOutstanding(scale2(receivable.subtract(received)));
        led.setCollectionRate(receivable.signum() == 0 ? ZERO
                : received.multiply(BigDecimal.valueOf(100)).divide(receivable, 1, RoundingMode.HALF_UP));
        led.setAgingNormal(scale2(agingNormal));
        led.setAging1to7(scale2(aging1to7));
        led.setAging8to15(scale2(aging8to15));
        led.setAgingOver15(scale2(agingOver15));
        return led;
    }

    // ============================== ② 三层结构经营利润表 + 项目月度贡献 ==============================

    public MonthlyDtos.ProfitStatement profitStatement(String period) {
        MonthlyDtos.ProfitStatement pl = new MonthlyDtos.ProfitStatement();
        pl.setPeriod(period);
        pl.setLocked(isOpsLocked(period));

        Map<String, BigDecimal> byType = new LinkedHashMap<>();
        for (LedgerBook lb : ledgerBookMapper.selectList(new LambdaQueryWrapper<LedgerBook>()
                .eq(LedgerBook::getBook, "ops")
                .eq(LedgerBook::getPeriod, period))) {
            byType.merge(lb.getEntryType() == null ? "other" : lb.getEntryType(), nz(lb.getAmount()), BigDecimal::add);
        }
        BigDecimal revenue = byType.getOrDefault("revenue", ZERO);
        BigDecimal cost = byType.getOrDefault("cost", ZERO);
        BigDecimal gross = revenue.subtract(cost);
        BigDecimal expense = byType.getOrDefault("expense", ZERO);
        BigDecimal residual = byType.getOrDefault("residual", ZERO);
        BigDecimal op = gross.subtract(expense).add(residual);

        String marginTxt = revenue.signum() > 0
                ? " · 租赁毛利率 " + gross.multiply(BigDecimal.valueOf(100)).divide(revenue, 1, RoundingMode.HALF_UP) + "%"
                : "";

        pl.getRows().add(new MonthlyDtos.PlRow("leaseRevenue", "一、租赁业务收入", scale2(revenue), false,
                "经营账 ops 确认租金收入（6051·净红冲）"));
        pl.getRows().add(new MonthlyDtos.PlRow("depreciation", "减：租赁设备折旧成本", scale2(cost.negate()), false,
                "经营账 ops 设备月折旧（6602）"));
        pl.getRows().add(new MonthlyDtos.PlRow("leaseGrossProfit", "二、租赁业务毛利", scale2(gross), true,
                "= 租赁收入 − 设备折旧" + marginTxt));

        ExpenseDtos.SummaryResp expSum = operatingExpenseService == null ? null : operatingExpenseService.summary(period);
        String expNote = "经营账 ops 管理与服务费用（6602.01~99）";
        if (expSum != null) {
            pl.setBookTaxDiff(scale2(expSum.getPeriodBookTaxDiff()));
            if (expense.signum() != 0) {
                expNote = "其中：老板关联分摊(无票仅ops) ¥" + scale2(expSum.getPeriodRelatedAlloc())
                        + " · 本司对公实付 ¥" + scale2(expSum.getPeriodCompanyPaid());
            }
        }
        pl.getRows().add(new MonthlyDtos.PlRow("operatingExpense", "减：公司管理与服务费用", scale2(expense.negate()), false, expNote));
        if (expSum != null && expSum.getByCategory() != null) {
            for (ExpenseDtos.CategoryTotal ct : expSum.getByCategory()) {
                if (ct.getTotalAmount() != null && ct.getTotalAmount().signum() > 0) {
                    String catNote = ct.getAccountCode() + " · 关联分摊 ¥" + scale2(ct.getRelatedAllocAmount())
                            + " / 实付 ¥" + scale2(ct.getCompanyPaidAmount());
                    pl.getRows().add(new MonthlyDtos.PlRow("expense_" + ct.getAccountCode(),
                            "  └ " + ct.getCategory(), scale2(ct.getTotalAmount().negate()), false, catNote));
                }
            }
        }
        if (residual.signum() != 0) {
            pl.getRows().add(new MonthlyDtos.PlRow("residual", "加/减：资产处置与残值损益", scale2(residual), false,
                    "经营账 ops 转让处置损益（6301）"));
        }
        pl.getRows().add(new MonthlyDtos.PlRow("operatingProfit", "三、项目公司经营净利润", scale2(op), true,
                "= 租赁业务毛利 − 公司管理与服务费用 ± 残值损益"));
        pl.setOperatingProfit(scale2(op));
        pl.setProjectContributions(buildProjectContributions(period));
        return pl;
    }

    private List<MonthlyDtos.ProjectProfitRow> buildProjectContributions(String period) {
        List<MonthlyDtos.ProjectProfitRow> out = new ArrayList<>();
        if (projectMapper == null) return out;
        List<Project> projects = projectMapper.selectList(new LambdaQueryWrapper<Project>()
                .eq(Project::getIsDeleted, 0)
                .orderByDesc(Project::getId));
        if (projects.isEmpty()) return out;

        Map<Long, String> custMap = new HashMap<>();
        if (customerMapper != null) {
            for (Customer c : customerMapper.selectList(null)) custMap.put(c.getId(), c.getName());
        }
        // 本期已收/确认租金按合同汇总
        Map<Long, BigDecimal> rentByContract = new HashMap<>();
        for (RentBill b : rentBillMapper.selectList(new LambdaQueryWrapper<RentBill>()
                .eq(RentBill::getIsDeleted, 0)
                .eq(RentBill::getAccountPeriod, period)
                .ne(RentBill::getStatus, "红冲"))) {
            if (b.getContractId() != null) {
                rentByContract.merge(b.getContractId(), nz(b.getReceivedAmount()), BigDecimal::add);
            }
        }
        // 本期折旧按资产汇总
        Map<Long, BigDecimal> deprByAsset = new HashMap<>();
        for (AssetDepreciationLine dl : depreciationLineMapper.selectList(new LambdaQueryWrapper<AssetDepreciationLine>()
                .eq(AssetDepreciationLine::getIsDeleted, 0)
                .eq(AssetDepreciationLine::getPeriod, period))) {
            if (dl.getAssetId() != null) {
                deprByAsset.merge(dl.getAssetId(), nz(dl.getDeprAmount()), BigDecimal::add);
            }
        }

        for (Project p : projects) {
            MonthlyDtos.ProjectProfitRow row = new MonthlyDtos.ProjectProfitRow();
            row.setProjectId(p.getId());
            row.setProjectNo(p.getProjectNo());
            row.setProjectName(p.getName());
            row.setCustomerName(p.getCustomerId() != null ? custMap.get(p.getCustomerId()) : null);
            BigDecimal rent = p.getRentContractId() != null ? rentByContract.getOrDefault(p.getRentContractId(), ZERO) : ZERO;
            BigDecimal depr = p.getPrimaryAssetId() != null ? deprByAsset.getOrDefault(p.getPrimaryAssetId(), ZERO) : ZERO;
            BigDecimal gp = rent.subtract(depr);
            row.setPeriodRent(scale2(rent));
            row.setPeriodDepr(scale2(depr));
            row.setGrossProfit(scale2(gp));
            row.setGrossMarginPct(rent.signum() > 0
                    ? gp.multiply(BigDecimal.valueOf(100)).divide(rent, 1, RoundingMode.HALF_UP) : ZERO);
            out.add(row);
        }
        return out;
    }

    // ============================== ③ 真实资金收支明细表 ==============================

    public MonthlyDtos.CashflowSheet cashflowSheet(String period) {
        MonthlyDtos.CashflowSheet cs = new MonthlyDtos.CashflowSheet();
        cs.setPeriod(period);

        List<Voucher> opsVouchers = voucherMapper.selectList(new LambdaQueryWrapper<Voucher>()
                .eq(Voucher::getBook, "ops")
                .eq(Voucher::getPeriod, period)
                .eq(Voucher::getIsDeleted, 0)
                .orderByAsc(Voucher::getBizDate)
                .orderByAsc(Voucher::getId));

        Set<Long> opsSupplierPayIds = new HashSet<>();
        Map<Long, Voucher> vMap = new LinkedHashMap<>();
        for (Voucher v : opsVouchers) {
            vMap.put(v.getId(), v);
            if ("supplier_payment".equals(v.getSourceDocType()) && v.getSourceDocId() != null) {
                opsSupplierPayIds.add(v.getSourceDocId());
            }
        }
        // 兼容历史仅记在 tax 账的供应商付款，避免历史采购付款漏出资金收支表
        for (Voucher tv : voucherMapper.selectList(new LambdaQueryWrapper<Voucher>()
                .eq(Voucher::getBook, "tax")
                .eq(Voucher::getSourceDocType, "supplier_payment")
                .eq(Voucher::getPeriod, period)
                .eq(Voucher::getIsDeleted, 0))) {
            if (tv.getSourceDocId() == null || !opsSupplierPayIds.contains(tv.getSourceDocId())) {
                vMap.put(tv.getId(), tv);
            }
        }

        List<Long> vids = new ArrayList<>(vMap.keySet());
        BigDecimal in = ZERO, out = ZERO;
        int inCount = 0, outCount = 0;
        List<MonthlyDtos.CashflowLineRow> lines = new ArrayList<>();
        if (!vids.isEmpty()) {
            for (VoucherLine ln : voucherLineMapper.selectList(new LambdaQueryWrapper<VoucherLine>()
                    .in(VoucherLine::getVoucherId, vids)
                    .eq(VoucherLine::getAccountCode, ACC_BANK))) {
                BigDecimal amt = nz(ln.getAmount());
                Voucher v = vMap.get(ln.getVoucherId());
                boolean isIn = "dr".equals(ln.getDirection());
                if (isIn) {
                    in = in.add(amt);
                    inCount++;
                } else {
                    out = out.add(amt);
                    outCount++;
                }
                if (v != null) {
                    MonthlyDtos.CashflowLineRow r = new MonthlyDtos.CashflowLineRow();
                    r.setBizDate(v.getBizDate());
                    r.setVoucherNo(v.getVoucherNo());
                    r.setDirection(isIn ? "IN" : "OUT");
                    r.setSourceType(v.getSourceDocType());
                    r.setSummary(v.getSummary());
                    r.setAmount(scale2(amt));
                    lines.add(r);
                }
            }
        }
        lines.sort(Comparator.comparing(MonthlyDtos.CashflowLineRow::getBizDate, Comparator.nullsLast(Comparator.naturalOrder())));
        cs.setInflow(scale2(in));
        cs.setOutflow(scale2(out));
        cs.setNet(scale2(in.subtract(out)));
        cs.setInCount(inCount);
        cs.setOutCount(outCount);
        cs.setLines(lines);
        cs.setCurrentBankBalance(waterlineService != null ? scale2(waterlineService.savedCashBalance()) : ZERO);

        CashflowDtos.Cashflow cf = cashflowService.cashflow(12);
        cs.setNetPosition(nz(cf.getNetPosition()));
        if (cf.getLeverage() != null) {
            cs.setOwnCapital(nz(cf.getLeverage().getOwnCapital()));
            cs.setSupplierCredit(nz(cf.getLeverage().getSupplierCredit()));
            cs.setFinancing(nz(cf.getLeverage().getFinancing()));
        }
        return cs;
    }

    // ============================== ④ 供应商应付（含采购合同月结）与关联往来 ==============================

    public MonthlyDtos.DueSheet dueSheet() {
        MonthlyDtos.DueSheet ds = new MonthlyDtos.DueSheet();
        CashflowDtos.Cashflow cf = cashflowService.cashflow(12);
        ds.setAsOf(cf.getAsOf());
        if (cf.getReceivable() != null) {
            ds.setReceivableWithin1Y(nz(cf.getReceivable().getWithin1Year()));
            ds.setReceivableBeyond1Y(nz(cf.getReceivable().getBeyond1Year()));
            ds.setReceivableTotal(nz(cf.getReceivable().getTotal()));
            ds.setReceivableCount(cf.getReceivable().getCount());
        }
        if (cf.getPayable() != null) {
            ds.setPayableWithin1Y(nz(cf.getPayable().getWithin1Year()));
            ds.setPayableBeyond1Y(nz(cf.getPayable().getBeyond1Year()));
            ds.setPayableTotal(nz(cf.getPayable().getTotal()));
            ds.setPayableCount(cf.getPayable().getCount());
        }
        LocalDate today = LocalDate.now();
        for (CashflowService.UnpaidOutflow pay : cashflowService.unifiedUnpaidPayables()) {
            MonthlyDtos.PayableRow row = new MonthlyDtos.PayableRow();
            row.setPayableId(pay.id);
            row.setPurchaseInId(pay.purchaseInId);
            row.setSupplierName(pay.supplierName);
            row.setContractNo(pay.contractNo);
            row.setStage(pay.stage);
            row.setDueDate(pay.dueDate);
            row.setAmount(scale2(pay.amount));
            row.setOverdue(pay.dueDate != null && pay.dueDate.isBefore(today));
            ds.getPayables().add(row);
        }
        if (operatingExpenseService != null) {
            ExpenseDtos.SummaryResp expSum = operatingExpenseService.summary(null);
            ds.setRelatedPartyPayableTotal(scale2(expSum.getRelatedPartyBalanceTotal()));
            int openCnt = 0;
            if (expSum.getRelatedBalances() != null) {
                for (ExpenseDtos.RelatedPartyBalance rb : expSum.getRelatedBalances()) {
                    openCnt += rb.getOpenItemCount();
                }
            }
            ds.setRelatedPartyOpenCount(openCnt);
        }
        if (taxComplianceService != null) {
            VoucherDtos.TaxComplianceOverview ov = taxComplianceService.overview(null);
            ds.setPaidWithoutInvoiceTotal(scale2(ov.getPaidWithoutInvoiceAmount()));
        }
        return ds;
    }

    // ============================== ⑤ 资产快照 & 期末家底表 ==============================

    public MonthlyDtos.AssetSnapshot assetSnapshot(String period) {
        MonthlyDtos.AssetSnapshot snap = new MonthlyDtos.AssetSnapshot();
        snap.setPeriod(period);
        List<Asset> assets = assetMapper.selectList(new LambdaQueryWrapper<Asset>()
                .eq(Asset::getIsDeleted, 0));

        Map<String, Integer> byStatus = new LinkedHashMap<>();
        BigDecimal marketTotal = ZERO, bookTotal = ZERO;
        int rented = 0, idle = 0, pending = 0;
        for (Asset a : assets) {
            String st = a.getStatus() == null ? "未知" : a.getStatus();
            byStatus.merge(st, 1, Integer::sum);
            if (st.contains("在租")) rented++;
            else if (st.contains("投放")) idle++;
            else if (st.contains("待处置") || st.contains("收回")) pending++;
            marketTotal = marketTotal.add(nz(a.getMarketPrice()));
            bookTotal = bookTotal.add(netBookValue(a));
        }
        snap.setTotal(assets.size());
        snap.setRentedCount(rented);
        snap.setIdleCount(idle);
        snap.setPendingDisposal(pending);
        snap.setRentedRatio(assets.isEmpty() ? ZERO
                : BigDecimal.valueOf(rented).multiply(BigDecimal.valueOf(100))
                .divide(BigDecimal.valueOf(assets.size()), 1, RoundingMode.HALF_UP));
        snap.setMarketPriceTotal(scale2(marketTotal));
        snap.setBookValueTotal(scale2(bookTotal));
        for (Map.Entry<String, Integer> e : byStatus.entrySet()) {
            snap.getByStatus().add(new MonthlyDtos.StatusCount(e.getKey(), e.getValue()));
        }
        return snap;
    }

    private MonthlyDtos.BalanceSnapshot balanceSnapshot(MonthlyDtos.CashflowSheet cs,
                                                        MonthlyDtos.DueSheet ds,
                                                        MonthlyDtos.AssetSnapshot as) {
        MonthlyDtos.BalanceSnapshot bs = new MonthlyDtos.BalanceSnapshot();
        bs.setAsOf(LocalDate.now());
        BigDecimal bank = nz(cs.getCurrentBankBalance());
        BigDecimal rec = nz(ds.getReceivableTotal());
        BigDecimal assetBv = nz(as.getBookValueTotal());
        BigDecimal totalAssets = bank.add(rec).add(assetBv);

        BigDecimal supPay = nz(ds.getPayableTotal());
        BigDecimal relPay = nz(ds.getRelatedPartyPayableTotal());
        BigDecimal totalLiab = supPay.add(relPay);
        BigDecimal paidIn = nz(cs.getOwnCapital());
        BigDecimal retained = totalAssets.subtract(totalLiab).subtract(paidIn);

        bs.setBankBalance(scale2(bank));
        bs.setReceivableTotal(scale2(rec));
        bs.setAssetBookValue(scale2(assetBv));
        bs.setTotalAssets(scale2(totalAssets));
        bs.setSupplierPayableTotal(scale2(supPay));
        bs.setRelatedPartyPayable(scale2(relPay));
        bs.setTotalLiabilities(scale2(totalLiab));
        bs.setPaidInCapital(scale2(paidIn));
        bs.setRetainedEquity(scale2(retained));
        bs.setTotalLiabilitiesAndEquity(scale2(totalLiab.add(paidIn).add(retained)));
        return bs;
    }

    private BigDecimal netBookValue(Asset a) {
        AssetDepreciationLine last = depreciationLineMapper.selectOne(new LambdaQueryWrapper<AssetDepreciationLine>()
                .eq(AssetDepreciationLine::getAssetId, a.getId())
                .eq(AssetDepreciationLine::getIsDeleted, 0)
                .orderByDesc(AssetDepreciationLine::getPeriodNo)
                .last("LIMIT 1"));
        if (last != null && last.getBookValueAfter() != null) return last.getBookValueAfter();
        return nz(a.getPurchasePrice());
    }

    // ============================== ⑥ 分配表(角色可见) ==============================

    private void applyDistribution(MonthlyDtos.PackageResp resp, String period) {
        CurrentUser cu = UserContext.get();
        String role = cu == null ? null : cu.getRole();
        if (role == null || !DIST_VISIBLE_ROLES.contains(role)) {
            resp.setDistributionVisible(false);
            resp.setDistribution(null);
            resp.setDistributionMaskNote("分配表按角色可见:当前角色「" + (role == null ? "未登录" : role)
                    + "」无分配明细可见权限,本表已隐藏");
            return;
        }
        resp.setDistributionVisible(true);
        MonthlyDtos.DistributionSheet sheet = new MonthlyDtos.DistributionSheet();
        sheet.setPeriod(period);

        List<DistributionDtos.DistributionItem> items = distributionService.list(period, true);
        if (items.isEmpty()) {
            sheet.setPresent(false);
            sheet.setScopeNote("本期暂无生效分配单");
            resp.setDistribution(sheet);
            return;
        }
        DistributionDtos.DistributionItem head = items.get(0);
        sheet.setPresent(true);
        sheet.setDistributable(nz(head.getDistributable()));
        sheet.setMgmtFee(nz(head.getMgmtFee()));
        sheet.setCash50(nz(head.getCash50()));
        sheet.setRoll50(nz(head.getRoll50()));
        sheet.setReserveAfter(nz(head.getReserveAfter()));
        DistributionDtos.DistributionDetail det = distributionService.detail(head.getId());
        boolean full = "老板".equals(role) || "财务".equals(role);
        for (DistributionDtos.ShareItem s : det.getShares()) {
            MonthlyDtos.ShareRow r = new MonthlyDtos.ShareRow();
            r.setName(s.getName());
            r.setRole(s.getRole());
            r.setRatio(nz(s.getRatio()));
            r.setCashShare(nz(s.getCashShare()));
            r.setRollShare(nz(s.getRollShare()));
            r.setMgmtFee(nz(s.getMgmtFee()));
            r.setTotalGain(nz(s.getTotalGain()));
            r.setSelf(Boolean.TRUE.equals(s.getSelf()));
            sheet.getShares().add(r);
        }
        sheet.setScopeNote(full ? "全表可见(老板/财务)" : "仅本人份额可见(GP/LP 只读)");
        resp.setDistribution(sheet);
    }

    private Map<Long, Contract> loadContractMap(List<RentBill> bills) {
        Map<Long, Contract> map = new HashMap<>();
        if (contractMapper == null) return map;
        Set<Long> ids = bills.stream().map(RentBill::getContractId)
                .filter(java.util.Objects::nonNull).collect(Collectors.toSet());
        if (ids.isEmpty()) return map;
        for (Contract c : contractMapper.selectBatchIds(ids)) map.put(c.getId(), c);
        return map;
    }

    private Map<Long, String> loadCustomerMap(Map<Long, Contract> ctMap) {
        Map<Long, String> map = new HashMap<>();
        if (customerMapper == null || ctMap.isEmpty()) return map;
        Set<Long> ids = ctMap.values().stream().map(Contract::getCustomerId)
                .filter(java.util.Objects::nonNull).collect(Collectors.toSet());
        if (ids.isEmpty()) return map;
        for (Customer c : customerMapper.selectBatchIds(ids)) map.put(c.getId(), c.getName());
        return map;
    }

    static BigDecimal nz(BigDecimal v) {
        return v == null ? ZERO : v;
    }

    static BigDecimal scale2(BigDecimal v) {
        return nz(v).setScale(2, RoundingMode.HALF_UP);
    }
}
