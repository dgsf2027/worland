package top.aole.rent.modules.finance.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import top.aole.rent.modules.asset.domain.Asset;
import top.aole.rent.modules.asset.domain.AssetDepreciationLine;
import top.aole.rent.modules.asset.mapper.AssetDepreciationLineMapper;
import top.aole.rent.modules.asset.mapper.AssetMapper;
import top.aole.rent.modules.billing.domain.RentBill;
import top.aole.rent.modules.billing.mapper.RentBillMapper;
import top.aole.rent.modules.expense.domain.OperatingExpense;
import top.aole.rent.modules.expense.mapper.OperatingExpenseMapper;
import top.aole.rent.modules.finance.domain.LedgerBook;
import top.aole.rent.modules.finance.dto.VoucherDtos;
import top.aole.rent.modules.finance.mapper.LedgerBookMapper;
import top.aole.rent.modules.pcontract.domain.PurchaseInvoice;
import top.aole.rent.modules.pcontract.domain.SupplierPayment;
import top.aole.rent.modules.pcontract.mapper.PurchaseInvoiceMapper;
import top.aole.rent.modules.pcontract.mapper.SupplierPaymentMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;

/**
 * V134 税务合规、票税台账（3%销项 + 13%进项）、双账税会差异与在折资产概览服务。
 */
@Service
@RequiredArgsConstructor
public class TaxComplianceService {

    private static final BigDecimal ZERO = BigDecimal.ZERO;
    private static final BigDecimal VAT_3_DIVISOR = new BigDecimal("1.03");
    private static final BigDecimal VAT_3_RATE = new BigDecimal("0.03");

    private final RentBillMapper rentBillMapper;
    private final SupplierPaymentMapper supplierPaymentMapper;
    private final PurchaseInvoiceMapper purchaseInvoiceMapper;
    private final LedgerBookMapper ledgerBookMapper;
    private final OperatingExpenseMapper expenseMapper;
    private final AssetMapper assetMapper;
    private final AssetDepreciationLineMapper depreciationLineMapper;

    public VoucherDtos.TaxComplianceOverview overview(Integer year) {
        int y = year != null ? year : LocalDate.now().getYear();
        LocalDate from = LocalDate.of(y, 1, 1);
        LocalDate to = LocalDate.of(y, 12, 31);
        LocalDate today = LocalDate.now();

        VoucherDtos.TaxComplianceOverview out = new VoucherDtos.TaxComplianceOverview();

        // 1. 3% 销项票台账（基于正常收租单）
        BigDecimal totalReceived = ZERO, invoiced = ZERO, pendingAmt = ZERO;
        int pendingCnt = 0, overdueCnt = 0;
        for (RentBill b : rentBillMapper.selectList(new LambdaQueryWrapper<RentBill>()
                .eq(RentBill::getIsDeleted, 0)
                .eq(RentBill::getBillKind, "正常")
                .ne(RentBill::getStatus, "红冲"))) {
            BigDecimal rec = nz(b.getReceivedAmount());
            if (rec.signum() <= 0) continue;
            totalReceived = totalReceived.add(rec);
            if ("已开票".equals(b.getInvoiceStatus())) {
                invoiced = invoiced.add(rec);
            } else if ("待开票".equals(b.getInvoiceStatus())) {
                pendingCnt++;
                pendingAmt = pendingAmt.add(rec);
                if (b.getInvoiceDueDate() != null && b.getInvoiceDueDate().isBefore(today)) {
                    overdueCnt++;
                }
            }
        }
        out.setTotalRentReceived(scale2(totalReceived));
        out.setSalesInvoicedAmount(scale2(invoiced));
        out.setSalesPendingInvoiceAmount(scale2(pendingAmt));
        out.setSalesPendingInvoiceCount(pendingCnt);
        out.setSalesOverdueInvoiceCount(overdueCnt);
        // 含税价按 3% 简易征收估算增值税 = 实收 / 1.03 * 0.03
        out.setEstimatedOutputVat3Pct(totalReceived.divide(VAT_3_DIVISOR, 6, RoundingMode.HALF_UP)
                .multiply(VAT_3_RATE).setScale(2, RoundingMode.HALF_UP));

        // 2. 13% 采购进项票台账
        BigDecimal totalPaid = ZERO, inputInvoiced = ZERO;
        for (SupplierPayment sp : supplierPaymentMapper.selectList(new LambdaQueryWrapper<SupplierPayment>()
                .eq(SupplierPayment::getStatus, "有效"))) {
            totalPaid = totalPaid.add(nz(sp.getAmount()));
        }
        for (PurchaseInvoice inv : purchaseInvoiceMapper.selectList(new LambdaQueryWrapper<PurchaseInvoice>()
                .eq(PurchaseInvoice::getStatus, "有效"))) {
            inputInvoiced = inputInvoiced.add(nz(inv.getTotalAmount()));
        }
        out.setTotalSupplierPaid(scale2(totalPaid));
        out.setInputInvoicedAmount(scale2(inputInvoiced));
        out.setPaidWithoutInvoiceAmount(scale2(totalPaid.subtract(inputInvoiced).max(ZERO)));

        // 3. 双账税会差异（本年 ops 独有折旧 + 老板关联公司无票分摊费用）
        BigDecimal opsDepr = ZERO;
        for (LedgerBook lb : ledgerBookMapper.selectList(new LambdaQueryWrapper<LedgerBook>()
                .eq(LedgerBook::getBook, VoucherService.BOOK_OPS)
                .eq(LedgerBook::getEntryType, "cost")
                .ge(LedgerBook::getBizDate, from).le(LedgerBook::getBizDate, to))) {
            opsDepr = opsDepr.add(nz(lb.getAmount()));
        }
        BigDecimal opsRelatedAlloc = ZERO;
        for (OperatingExpense ex : expenseMapper.selectList(new LambdaQueryWrapper<OperatingExpense>()
                .eq(OperatingExpense::getIsDeleted, 0)
                .eq(OperatingExpense::getBearMode, "RELATED_ALLOC")
                .in(OperatingExpense::getStatus, "已入账", "已结清")
                .ge(OperatingExpense::getBizDate, from).le(OperatingExpense::getBizDate, to))) {
            opsRelatedAlloc = opsRelatedAlloc.add(nz(ex.getAmount()));
        }
        out.setOpsYearDepreciation(scale2(opsDepr));
        out.setOpsYearRelatedAlloc(scale2(opsRelatedAlloc));
        out.setTotalBookTaxDiff(scale2(opsDepr.add(opsRelatedAlloc)));

        // 4. 在折资产概览
        List<Asset> assets = assetMapper.selectList(new LambdaQueryWrapper<Asset>()
                .eq(Asset::getIsDeleted, 0));
        BigDecimal origSum = ZERO, bookSum = ZERO, monthlyDeprEst = ZERO;
        int depCnt = 0;
        for (Asset a : assets) {
            BigDecimal orig = nz(a.getPurchasePrice());
            if (orig.signum() <= 0) continue;
            depCnt++;
            origSum = origSum.add(orig);
            AssetDepreciationLine last = depreciationLineMapper.selectOne(new LambdaQueryWrapper<AssetDepreciationLine>()
                    .eq(AssetDepreciationLine::getAssetId, a.getId())
                    .eq(AssetDepreciationLine::getIsDeleted, 0)
                    .orderByDesc(AssetDepreciationLine::getPeriodNo)
                    .last("LIMIT 1"));
            BigDecimal bv = last != null && last.getBookValueAfter() != null ? last.getBookValueAfter() : orig;
            bookSum = bookSum.add(bv);
            // 默认按 60 期 1 元残值估算月折旧（或按折旧行历史值）
            if (last != null && last.getDeprAmount() != null && last.getDeprAmount().signum() > 0) {
                monthlyDeprEst = monthlyDeprEst.add(last.getDeprAmount());
            } else {
                monthlyDeprEst = monthlyDeprEst.add(orig.subtract(BigDecimal.ONE).max(ZERO)
                        .divide(BigDecimal.valueOf(60), 2, RoundingMode.HALF_UP));
            }
        }
        out.setDepreciableAssetCount(depCnt);
        out.setTotalAssetOriginalValue(scale2(origSum));
        out.setTotalAssetBookValue(scale2(bookSum));
        out.setTotalAccumulatedDepr(scale2(origSum.subtract(bookSum).max(ZERO)));
        out.setEstimatedMonthlyDepr(scale2(monthlyDeprEst));
        return out;
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? ZERO : v;
    }

    private static BigDecimal scale2(BigDecimal v) {
        return nz(v).setScale(2, RoundingMode.HALF_UP);
    }
}
