package top.aole.rent.modules.expense.interfaces;

import io.swagger.annotations.Api;
import io.swagger.annotations.ApiOperation;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import top.aole.rent.common.auth.RequireRole;
import top.aole.rent.common.result.R;
import top.aole.rent.modules.expense.domain.ExpenseTemplate;
import top.aole.rent.modules.expense.domain.OperatingExpense;
import top.aole.rent.modules.expense.domain.RelatedSettlement;
import top.aole.rent.modules.expense.dto.ExpenseDtos;
import top.aole.rent.modules.expense.service.OperatingExpenseService;

import java.util.List;

/**
 * 运营服务费、人员报销与关联公司分摊控制器（V133）。
 * 严禁 LP 角色访问内部费用与关联分摊明细。
 */
@Api(tags = "运营费用与关联分摊（双账隔离·2241往来台账）")
@RestController
@RequestMapping("/rent/expenses")
@RequiredArgsConstructor
public class OperatingExpenseController {

    private final OperatingExpenseService service;

    @ApiOperation("查询运营费用与关联分摊列表")
    @RequireRole({"老板", "财务", "供应链", "销售", "业务"})
    @GetMapping
    public R<List<OperatingExpense>> list(@RequestParam(required = false) String period,
                                          @RequestParam(required = false) String category,
                                          @RequestParam(required = false) String bearMode,
                                          @RequestParam(required = false) String status) {
        return R.ok(service.list(period, category, bearMode, status));
    }

    @ApiOperation("期间汇总 + 税会差异 + 关联公司往来余额（2241）")
    @RequireRole({"老板", "财务", "供应链", "销售", "业务"})
    @GetMapping("/summary")
    public R<ExpenseDtos.SummaryResp> summary(@RequestParam(required = false) String period) {
        return R.ok(service.summary(period));
    }

    @ApiOperation("新增或编辑费用单/报销单（支持免票免合同、可选立即入账）")
    @RequireRole({"老板", "财务", "业务", "销售", "供应链"})
    @PostMapping
    public R<OperatingExpense> save(@RequestBody ExpenseDtos.SaveRequest req) {
        return R.ok(service.save(req));
    }

    @ApiOperation("草稿确认入账（关联分摊仅入 ops 经营账挂 2241，绝不染税账）")
    @RequireRole({"老板", "财务"})
    @PostMapping("/{id}/confirm")
    public R<OperatingExpense> confirm(@PathVariable Long id,
                                       @RequestBody(required = false) ExpenseDtos.ConfirmRequest req) {
        return R.ok(service.confirmPost(id, req));
    }

    @ApiOperation("作废并自动红冲关联凭证")
    @RequireRole({"老板", "财务"})
    @PostMapping("/{id}/void")
    public R<OperatingExpense> voidExpense(@PathVariable Long id,
                                           @RequestBody(required = false) ExpenseDtos.VoidRequest req) {
        return R.ok(service.voidExpense(id, req == null ? null : req.getReason()));
    }

    @ApiOperation("一键删除费用单（支持草稿/已入账/已作废，已入账自动红冲凭证）")
    @RequireRole({"老板", "财务"})
    @DeleteMapping("/{id}")
    public R<Void> delete(@PathVariable Long id) {
        service.deleteDraft(id);
        return R.ok(null);
    }

    @ApiOperation("批量一键删除费用单（已入账自动红冲凭证）")
    @RequireRole({"老板", "财务"})
    @PostMapping("/batch-delete")
    public R<Integer> batchDelete(@RequestBody ExpenseDtos.BatchDeleteRequest req) {
        return R.ok(service.batchDelete(req == null ? null : req.getIds()));
    }

    @ApiOperation("一键清理同月同分类重复记录（保留最新 1 笔，其余自动红冲删除）")
    @RequireRole({"老板", "财务"})
    @PostMapping("/dedupe")
    public R<ExpenseDtos.DedupeResult> dedupe(@RequestParam(required = false) Integer year) {
        return R.ok(service.dedupeDuplicates(year));
    }

    @ApiOperation("关联公司分摊往来清账/分红抵扣记录")
    @RequireRole({"老板", "财务"})
    @GetMapping("/settlements")
    public R<List<RelatedSettlement>> settlements() {
        return R.ok(service.listSettlements());
    }

    @ApiOperation("登记关联公司往来清账/股东分红抵扣（FIFO 自动冲减挂账余额）")
    @RequireRole({"老板", "财务"})
    @PostMapping("/settlements")
    public R<RelatedSettlement> settle(@RequestBody ExpenseDtos.SettlementRequest req) {
        return R.ok(service.settleRelatedParty(req));
    }

    @ApiOperation("月度分摊预设模板列表")
    @RequireRole({"老板", "财务"})
    @GetMapping("/templates")
    public R<List<ExpenseTemplate>> templates() {
        return R.ok(service.listTemplates());
    }

    @ApiOperation("新增或修改月度分摊模板")
    @RequireRole({"老板", "财务"})
    @PostMapping("/templates")
    public R<ExpenseTemplate> saveTemplate(@RequestBody ExpenseDtos.TemplateSaveRequest req) {
        return R.ok(service.saveTemplate(req));
    }

    @ApiOperation("按模板一键生成指定月份的关联分摊草稿")
    @RequireRole({"老板", "财务"})
    @PostMapping("/generate-drafts")
    public R<ExpenseDtos.GenerateDraftsResult> generateDrafts(@RequestParam(required = false) String period) {
        return R.ok(service.generateMonthlyDrafts(period));
    }

    @ApiOperation("V135 按月四项费用一键快录（选归属月份一次填完代理记账/IT/律师/报销）")
    @RequireRole({"老板", "财务"})
    @PostMapping("/batch-month")
    public R<ExpenseDtos.BatchCreateResult> batchMonth(@RequestBody ExpenseDtos.BatchMonthRequest req) {
        return R.ok(service.batchCreateForMonth(req));
    }

    @ApiOperation("V135 跨月一次性费用自动按月均摊（如季度/年度顾问费按月拆单入对应月份）")
    @RequireRole({"老板", "财务"})
    @PostMapping("/spread")
    public R<ExpenseDtos.BatchCreateResult> spread(@RequestBody ExpenseDtos.SpreadRequest req) {
        return R.ok(service.spreadAcrossMonths(req));
    }

    @ApiOperation("V135 年度 1~12 月费用横向矩阵与按月关联挂账明细")
    @RequireRole({"老板", "财务", "供应链", "销售", "业务"})
    @GetMapping("/annual-matrix")
    public R<ExpenseDtos.AnnualMatrixResp> annualMatrix(@RequestParam(required = false) Integer year,
                                                        @RequestParam(required = false) String bearMode) {
        return R.ok(service.annualMatrix(year, bearMode));
    }
}
