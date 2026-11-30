package top.aole.rent.modules.analytics.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import top.aole.rent.modules.analytics.dto.CashflowDtos;
import top.aole.rent.modules.distribution.domain.Distribution;
import top.aole.rent.modules.distribution.mapper.DistributionMapper;
import top.aole.rent.modules.purchase.mapper.PayableMapper;
import top.aole.rent.modules.rule.service.RuleConfigService;
import top.aole.rent.modules.workbench.service.WorkbenchCashWaterlineService;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 账期兑付缺口预警（M3-06 / V134 升级）：
 * 统一纳入「采购合同 40/30/30 月结未付节点 + 独立采购单应付」，并叠加真实银行可用余额与可动用留存，
 * 杜绝“漏算金铁牛货架月结款导致假绿灯”的风险。
 */
@Service
@RequiredArgsConstructor
public class CoverageGapService {

    private final CashflowService cashflowService;
    private final PayableMapper payableMapper;
    private final DistributionMapper distributionMapper;
    private final RuleConfigService rules;

    @Autowired(required = false)
    private WorkbenchCashWaterlineService waterlineService;

    private static final String ARBITER = "老板（合伙事务执行人）";
    private static final List<String> FUNDING_SOURCES = Arrays.asList(
            "加速催收已逾期客户租金",
            "与供应商协商月结账期展期",
            "股东过桥垫资或延后当月现金分红");

    public CashflowDtos.CoverageGapReport coverageGap(Integer tMinusDays) {
        int tMinus = tMinusDays != null && tMinusDays > 0 ? tMinusDays : 7;
        LocalDate asOf = LocalDate.now();

        BigDecimal bankCash = waterlineService != null ? nz(waterlineService.savedCashBalance()) : BigDecimal.ZERO;
        BigDecimal usableReserve = bankCash.add(usableReserve());

        List<CashflowService.Uncollected> receivables = cashflowService.uncollectedReceivables();
        List<CashflowService.UnpaidOutflow> payables = cashflowService.unifiedUnpaidPayables();

        CashflowDtos.CoverageGapReport rpt = new CashflowDtos.CoverageGapReport();
        rpt.setAsOf(asOf);
        rpt.setTMinusDays(tMinus);
        rpt.setUsableReserve(usableReserve.setScale(2, RoundingMode.HALF_UP));

        List<CashflowDtos.GapItem> items = new ArrayList<>();
        int redCount = 0;
        for (CashflowService.UnpaidOutflow p : payables) {
            if (p.dueDate == null) continue;
            LocalDate checkpoint = p.dueDate;
            BigDecimal cumInflow = BigDecimal.ZERO;
            for (CashflowService.Uncollected u : receivables) {
                if (u.dueDate != null && !u.dueDate.isAfter(checkpoint)) {
                    cumInflow = cumInflow.add(u.amount);
                }
            }
            BigDecimal cumOutflow = BigDecimal.ZERO;
            for (CashflowService.UnpaidOutflow q : payables) {
                if (q.dueDate != null && !q.dueDate.isAfter(checkpoint)) {
                    cumOutflow = cumOutflow.add(q.amount);
                }
            }
            BigDecimal projected = usableReserve.add(cumInflow).subtract(cumOutflow);
            boolean red = projected.signum() < 0;

            CashflowDtos.GapItem it = new CashflowDtos.GapItem();
            it.setPayableId(p.id);
            it.setPurchaseInId(p.purchaseInId);
            it.setCounterparty(p.supplierName);
            it.setContractNo(p.contractNo);
            it.setStage(p.stage);
            it.setDueDate(p.dueDate);
            it.setDaysToDue(ChronoUnit.DAYS.between(asOf, p.dueDate));
            it.setPayableAmount(p.amount.setScale(2, RoundingMode.HALF_UP));
            it.setCumInflow(cumInflow.setScale(2, RoundingMode.HALF_UP));
            it.setCumOutflow(cumOutflow.setScale(2, RoundingMode.HALF_UP));
            it.setProjectedCash(projected.setScale(2, RoundingMode.HALF_UP));
            it.setGap(projected.signum() < 0 ? projected.setScale(2, RoundingMode.HALF_UP) : BigDecimal.ZERO);
            it.setRed(red);
            if (red) {
                it.setArbiter(ARBITER);
                it.setFundingSources(FUNDING_SOURCES);
                redCount++;
            }
            items.add(it);
        }
        rpt.setItems(items);
        rpt.setRedCount(redCount);
        rpt.setHasRedAlert(redCount > 0);
        return rpt;
    }

    private BigDecimal usableReserve() {
        BigDecimal accumulated = BigDecimal.ZERO;
        for (Distribution d : distributionMapper.selectList(new LambdaQueryWrapper<Distribution>()
                .eq(Distribution::getStatus, "active")
                .eq(Distribution::getIsReversal, 0))) {
            accumulated = accumulated.add(nz(d.getReserveAfter()));
        }
        BigDecimal floor = safe("reserve_floor", new BigDecimal("200000"));
        return accumulated.subtract(floor).max(BigDecimal.ZERO);
    }

    private BigDecimal safe(String key, BigDecimal dft) {
        try {
            return rules.getValue(key, "", LocalDate.now());
        } catch (Exception e) {
            return dft;
        }
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}
