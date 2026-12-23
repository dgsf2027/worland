package top.aole.rent.modules.finance.interfaces;

import io.swagger.annotations.Api;
import io.swagger.annotations.ApiOperation;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import top.aole.rent.common.auth.RequireRole;
import top.aole.rent.common.result.PageResult;
import top.aole.rent.common.result.R;
import top.aole.rent.modules.billing.service.RentBillService;
import top.aole.rent.modules.finance.dto.VoucherDtos;
import top.aole.rent.modules.finance.service.DepreciationScheduler;
import top.aole.rent.modules.finance.service.DepreciationService;
import top.aole.rent.modules.finance.service.TaxComplianceService;
import top.aole.rent.modules.finance.service.TaxThresholdService;
import top.aole.rent.modules.finance.service.VoucherExcelService;
import top.aole.rent.modules.finance.service.VoucherService;

import java.nio.charset.StandardCharsets;

/**
 * 凭证中心 · 双账凭证查询/详情/红冲 + 折旧计提 + 500万营收红线(M3-01/02/08/11)。
 */
@Api(tags = "凭证中心·双账/折旧/500万红线")
@RestController
@RequestMapping("/rent")
@RequiredArgsConstructor
public class VoucherController {

    private final VoucherService voucherService;
    private final DepreciationService depreciationService;
    private final DepreciationScheduler depreciationScheduler;
    private final TaxThresholdService taxThresholdService;
    private final TaxComplianceService taxComplianceService;
    private final RentBillService rentBillService;
    private final VoucherExcelService voucherExcelService;

    // ============ M3-11 凭证查询/详情/红冲 ============

    @ApiOperation("凭证列表:按账套(tax/ops)/来源单据/记账期/是否红冲 筛选 + 分页")
    @GetMapping("/vouchers")
    public R<PageResult<VoucherDtos.VoucherItem>> list(
            @RequestParam(required = false) String book,
            @RequestParam(required = false) String sourceDocType,
            @RequestParam(required = false) String period,
            @RequestParam(required = false) Boolean isReversal,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return R.ok(voucherService.list(book, sourceDocType, period, isReversal, page, size));
    }

    @ApiOperation("导出凭证 Excel(凭证/凭证分录/折旧明细/营收红线四张表;筛选口径同列表)")
    @GetMapping("/vouchers/export")
    public ResponseEntity<ByteArrayResource> export(
            @RequestParam(required = false) String book,
            @RequestParam(required = false) String sourceDocType,
            @RequestParam(required = false) String period,
            @RequestParam(required = false) Boolean isReversal) {
        byte[] data = voucherExcelService.export(book, sourceDocType, period, isReversal);
        return xlsx(data, voucherExcelService.fileName(book, period));
    }

    @ApiOperation("凭证详情:分录借贷 + 借贷平衡校验 + 双账对家凭证对照 + 红冲指向")
    @GetMapping("/vouchers/{id}")
    public R<VoucherDtos.VoucherDetail> detail(@PathVariable Long id) {
        return R.ok(voucherService.detail(id));
    }

    @ApiOperation("通用凭证红冲(敏感·财务+老板·P0-F 原子+幂等+锁账守卫·返回影响清单)")
    @RequireRole(value = {"财务", "老板"}, action = "凭证红冲", targetType = "voucher")
    @PostMapping("/vouchers/{id}/reverse")
    public R<VoucherDtos.VoucherReverseImpact> reverse(@PathVariable Long id,
                                                       @RequestBody(required = false) VoucherDtos.ReverseRequest req) {
        return R.ok(voucherService.reverse(id, req));
    }

    @ApiOperation("【M3-01】回填历史已核销单收入凭证(消稽核 matchedNoVoucher)")
    @RequireRole(value = {"财务", "老板"}, action = "凭证回填", targetType = "rent_bill")
    @PostMapping("/vouchers/backfill-rent-income")
    public R<VoucherDtos.BackfillResult> backfill() {
        return R.ok(rentBillService.backfillRentIncomeVouchers());
    }

    // ============ M3-08 500万营收红线(取税务账) ============

    @ApiOperation("500万营收红线:连续12个月滚动累计 + 本年税务账已确认收入/剩余额度/预警档")
    @GetMapping("/tax/threshold")
    public R<VoucherDtos.TaxThreshold> taxThreshold(@RequestParam(required = false) Integer year) {
        return R.ok(taxThresholdService.threshold(year));
    }

    @ApiOperation("V134 税务合规总览：3%销项票 + 13%进项票 + 双账税会差异 + 在折资产概览")
    @GetMapping("/tax/overview")
    public R<VoucherDtos.TaxComplianceOverview> taxOverview(@RequestParam(required = false) Integer year) {
        return R.ok(taxComplianceService.overview(year));
    }

    // ============ M3-02 折旧计提/查询 ============

    @ApiOperation("某设备折旧行(经营口径·逐月 book_value 递减)")
    @GetMapping("/assets/{assetId}/depreciation")
    public R<java.util.List<VoucherDtos.DepreciationLineItem>> depreciationLines(@PathVariable Long assetId) {
        return R.ok(depreciationService.linesOf(assetId));
    }

    @ApiOperation("【运维/测试】手动触发月度折旧计提(bizDate 缺省=今天;可指定记账月补提)")
    @PostMapping("/depreciation/run")
    public R<VoucherDtos.DepreciationRunResult> runDepreciation(
            @RequestParam(required = false) String bizDate) {
        if (bizDate != null && !bizDate.isEmpty()) {
            return R.ok(depreciationService.runMonthlyDepreciation(java.time.LocalDate.parse(bizDate)));
        }
        return R.ok(depreciationScheduler.runDepreciationCron());
    }

    @ApiOperation("一键补提历史漏提月度折旧（从资产最早投放月逐月幂等补齐至指定月份，缺省=本月 · V140）")
    @RequireRole(value = {"财务", "老板"}, action = "月度折旧一键补提", targetType = "depreciation")
    @PostMapping("/depreciation/backfill")
    public R<VoucherDtos.DepreciationBackfillResult> backfillDepreciation(
            @RequestParam(required = false) String upToPeriod) {
        java.time.LocalDate cutoff;
        if (upToPeriod != null && !upToPeriod.trim().isEmpty()) {
            java.time.YearMonth ym = java.time.YearMonth.parse(upToPeriod.trim());
            java.time.YearMonth nowYm = java.time.YearMonth.now();
            cutoff = ym.equals(nowYm) ? java.time.LocalDate.now() : ym.atEndOfMonth();
        } else {
            cutoff = java.time.LocalDate.now();
        }
        return R.ok(depreciationService.backfillMonthlyDepreciation(cutoff));
    }

    private ResponseEntity<ByteArrayResource> xlsx(byte[] data, String fileName) {
        ContentDisposition cd = ContentDisposition.attachment().filename(fileName, StandardCharsets.UTF_8).build();
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, cd.toString())
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .contentLength(data.length)
                .body(new ByteArrayResource(data));
    }
}
