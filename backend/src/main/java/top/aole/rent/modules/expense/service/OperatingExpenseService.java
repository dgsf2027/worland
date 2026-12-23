package top.aole.rent.modules.expense.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import top.aole.rent.common.audit.AuditLogService;
import top.aole.rent.common.auth.CurrentUser;
import top.aole.rent.common.auth.UserContext;
import top.aole.rent.common.exception.BizException;
import top.aole.rent.modules.expense.domain.ExpenseTemplate;
import top.aole.rent.modules.expense.domain.OperatingExpense;
import top.aole.rent.modules.expense.domain.RelatedSettlement;
import top.aole.rent.modules.expense.dto.ExpenseDtos;
import top.aole.rent.modules.expense.mapper.ExpenseTemplateMapper;
import top.aole.rent.modules.expense.mapper.OperatingExpenseMapper;
import top.aole.rent.modules.expense.mapper.RelatedSettlementMapper;
import top.aole.rent.modules.finance.service.VoucherService;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 运营服务费、人员报销与关联公司分摊服务（V133）。
 * <p>核心特性：双账严格隔离（关联分摊无票无合同仅入 ops 经营账、不染 tax 报税账）、
 * 2241 关联往来挂账与清账/分红抵扣、月度模板一键生成分摊草稿。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OperatingExpenseService {

    public static final String MODE_RELATED = "RELATED_ALLOC";
    public static final String MODE_COMPANY = "COMPANY_PAID";

    private static final BigDecimal ZERO = BigDecimal.ZERO;
    private static final DateTimeFormatter YM = DateTimeFormatter.ofPattern("yyyy-MM");
    private static final DateTimeFormatter YM_COMPACT = DateTimeFormatter.ofPattern("yyyyMM");

    private static final Map<String, String> CATEGORY_ACCOUNT = new LinkedHashMap<>();
    static {
        CATEGORY_ACCOUNT.put("财务代理记账费", "6602.01");
        CATEGORY_ACCOUNT.put("IT技术咨询费", "6602.02");
        CATEGORY_ACCOUNT.put("律师费", "6602.03");
        CATEGORY_ACCOUNT.put("人员报销", "6602.04");
        CATEGORY_ACCOUNT.put("其他运营费", "6602.99");
    }

    private final OperatingExpenseMapper expenseMapper;
    private final ExpenseTemplateMapper templateMapper;
    private final RelatedSettlementMapper settlementMapper;
    private final VoucherService voucherService;
    private final AuditLogService auditLogService;

    // ==================== 费用单查询与汇总 ====================

    public List<OperatingExpense> list(String period, String category, String bearMode, String status) {
        return expenseMapper.selectList(new LambdaQueryWrapper<OperatingExpense>()
                .eq(OperatingExpense::getIsDeleted, 0)
                .eq(period != null && !period.isEmpty(), OperatingExpense::getPeriod, period)
                .eq(category != null && !category.isEmpty(), OperatingExpense::getCategory, category)
                .eq(bearMode != null && !bearMode.isEmpty(), OperatingExpense::getBearMode, bearMode)
                .eq(status != null && !status.isEmpty(), OperatingExpense::getStatus, status)
                .orderByDesc(OperatingExpense::getBizDate)
                .orderByDesc(OperatingExpense::getId));
    }

    /** 期间汇总 + 税会差异 + 关联公司往来余额（2241）。 */
    public ExpenseDtos.SummaryResp summary(String period) {
        String p = (period == null || period.trim().isEmpty()) ? LocalDate.now().format(YM) : period.trim();
        ExpenseDtos.SummaryResp resp = new ExpenseDtos.SummaryResp();
        resp.setPeriod(p);

        List<OperatingExpense> all = expenseMapper.selectList(new LambdaQueryWrapper<OperatingExpense>()
                .eq(OperatingExpense::getIsDeleted, 0)
                .ne(OperatingExpense::getStatus, "已作废"));

        Map<String, ExpenseDtos.CategoryTotal> catMap = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : CATEGORY_ACCOUNT.entrySet()) {
            ExpenseDtos.CategoryTotal ct = new ExpenseDtos.CategoryTotal();
            ct.setCategory(e.getKey());
            ct.setAccountCode(e.getValue());
            catMap.put(e.getKey(), ct);
        }
        Map<String, ExpenseDtos.RelatedPartyBalance> partyMap = new LinkedHashMap<>();

        BigDecimal periodTotal = ZERO;
        BigDecimal periodRelated = ZERO;
        BigDecimal periodCompany = ZERO;
        int draftCount = 0;
        BigDecimal draftAmount = ZERO;
        BigDecimal relatedBalanceTotal = ZERO;

        for (OperatingExpense ex : all) {
            BigDecimal amt = nz(ex.getAmount());
            boolean posted = "已入账".equals(ex.getStatus()) || "已结清".equals(ex.getStatus());
            boolean isRelated = MODE_RELATED.equalsIgnoreCase(ex.getBearMode());

            if (p.equals(ex.getPeriod())) {
                if ("草稿".equals(ex.getStatus())) {
                    draftCount++;
                    draftAmount = draftAmount.add(amt);
                } else if (posted) {
                    periodTotal = periodTotal.add(amt);
                    if (isRelated) {
                        periodRelated = periodRelated.add(amt);
                    } else {
                        periodCompany = periodCompany.add(amt);
                    }
                    ExpenseDtos.CategoryTotal ct = catMap.computeIfAbsent(ex.getCategory(), k -> {
                        ExpenseDtos.CategoryTotal c = new ExpenseDtos.CategoryTotal();
                        c.setCategory(k);
                        c.setAccountCode(resolveAccountCode(k));
                        return c;
                    });
                    ct.setTotalAmount(scale2(ct.getTotalAmount().add(amt)));
                    if (isRelated) {
                        ct.setRelatedAllocAmount(scale2(ct.getRelatedAllocAmount().add(amt)));
                    } else {
                        ct.setCompanyPaidAmount(scale2(ct.getCompanyPaidAmount().add(amt)));
                    }
                    ct.setCount(ct.getCount() + 1);
                }
            }

            if (posted && isRelated) {
                String party = (ex.getSourceParty() == null || ex.getSourceParty().trim().isEmpty())
                        ? "老板关联公司" : ex.getSourceParty().trim();
                BigDecimal settled = nz(ex.getSettledAmount()).min(amt);
                BigDecimal open = amt.subtract(settled).max(ZERO);
                ExpenseDtos.RelatedPartyBalance pb = partyMap.computeIfAbsent(party, k -> {
                    ExpenseDtos.RelatedPartyBalance b = new ExpenseDtos.RelatedPartyBalance();
                    b.setSourceParty(k);
                    return b;
                });
                pb.setTotalAllocated(scale2(pb.getTotalAllocated().add(amt)));
                pb.setTotalSettled(scale2(pb.getTotalSettled().add(settled)));
                pb.setBalance(scale2(pb.getBalance().add(open)));
                if (open.signum() > 0) {
                    pb.setOpenItemCount(pb.getOpenItemCount() + 1);
                }
                relatedBalanceTotal = relatedBalanceTotal.add(open);
            }
        }

        resp.setPeriodTotal(scale2(periodTotal));
        resp.setPeriodRelatedAlloc(scale2(periodRelated));
        resp.setPeriodCompanyPaid(scale2(periodCompany));
        resp.setPeriodBookTaxDiff(scale2(periodRelated)); // 关联分摊仅进 ops 账，税会差异 = 本期关联分摊额
        resp.setDraftCount(draftCount);
        resp.setDraftAmount(scale2(draftAmount));
        resp.setRelatedPartyBalanceTotal(scale2(relatedBalanceTotal));
        resp.setByCategory(new ArrayList<>(catMap.values()));
        resp.setRelatedBalances(new ArrayList<>(partyMap.values()));
        return resp;
    }

    // ==================== 费用单新增 / 确认入账 / 作废红冲 ====================

    @Transactional(rollbackFor = Exception.class)
    public OperatingExpense save(ExpenseDtos.SaveRequest req) {
        if (req == null || req.getCategory() == null || req.getCategory().trim().isEmpty()) {
            throw new BizException(400, "费用分类必填");
        }
        String category = req.getCategory().trim();
        String bearMode = MODE_COMPANY.equalsIgnoreCase(req.getBearMode()) ? MODE_COMPANY : MODE_RELATED;
        String period;
        LocalDate bizDate;
        if (req.getPeriod() != null && req.getPeriod().matches("\\d{4}-\\d{2}")) {
            period = req.getPeriod();
            bizDate = alignDateToPeriod(req.getBizDate(), period);
        } else {
            bizDate = req.getBizDate() != null ? req.getBizDate() : LocalDate.now();
            period = bizDate.format(YM);
        }
        BigDecimal amt = req.getAmount() == null ? ZERO : scale2(req.getAmount());
        boolean confirmNow = Boolean.TRUE.equals(req.getConfirmNow());
        if (amt.signum() < 0 || (confirmNow && amt.signum() <= 0)) {
            throw new BizException(400, confirmNow ? "立即入账的费用金额必须大于 0" : "费用金额不能为负");
        }

        OperatingExpense ex;
        if (req.getId() != null) {
            ex = require(req.getId());
            if (!"草稿".equals(ex.getStatus())) {
                throw new BizException(400, "仅「草稿」状态的费用单可直接编辑；已入账单据请先作废红冲或直接覆盖录入");
            }
        } else {
            // 默认防重复计算：若同归属月份 + 同费用分类 + 同入账口径已存在未结清记录，自动红冲并覆盖合并
            boolean overwrite = !Boolean.FALSE.equals(req.getOverwriteExisting());
            if (overwrite) {
                replaceExistingInSlot(period, category, bearMode, "新录入覆盖防重");
            }
            ex = new OperatingExpense();
            ex.setExpenseNo(genExpenseNo(bizDate));
            ex.setStatus("草稿");
            ex.setSettledAmount(ZERO);
            ex.setIsDeleted(0);
        }
        ex.setCategory(category);
        ex.setAccountCode(resolveAccountCode(category));
        ex.setBearMode(bearMode);
        ex.setSourceParty(req.getSourceParty() == null || req.getSourceParty().trim().isEmpty()
                ? (MODE_RELATED.equals(bearMode) ? "老板关联公司" : "本司对公支付")
                : req.getSourceParty().trim());
        ex.setPeriod(period);
        ex.setBizDate(bizDate);
        ex.setAmount(amt);
        ex.setProjectId(req.getProjectId());
        // 关联分摊免票免合同：不校验发票
        ex.setHasInvoice(Boolean.TRUE.equals(req.getHasInvoice()) ? 1 : 0);
        ex.setInvoiceNo(req.getInvoiceNo() == null ? null : req.getInvoiceNo().trim());
        ex.setAllocBasis(req.getAllocBasis() == null ? null : req.getAllocBasis().trim());
        ex.setProofFileId(req.getProofFileId());
        ex.setOperatorName(currentOperator());
        ex.setRemark(req.getRemark() == null ? null : req.getRemark().trim());

        if (ex.getId() == null) {
            expenseMapper.insert(ex);
        } else {
            expenseMapper.updateById(ex);
        }
        if (confirmNow) {
            return confirmPost(ex.getId(), null);
        }
        return ex;
    }

    /** 确认入账：过账双账隔离凭证（关联分摊仅入 ops 挂 2241 往来；本司实付双账入 1002）。 */
    @Transactional(rollbackFor = Exception.class)
    public OperatingExpense confirmPost(Long id, ExpenseDtos.ConfirmRequest req) {
        OperatingExpense ex = require(id);
        if (!"草稿".equals(ex.getStatus())) {
            throw new BizException(400, "费用单当前状态为「" + ex.getStatus() + "」，不可重复入账");
        }
        if (req != null) {
            if (req.getAmount() != null) ex.setAmount(scale2(req.getAmount()));
            if (req.getPeriod() != null && req.getPeriod().matches("\\d{4}-\\d{2}")) {
                ex.setPeriod(req.getPeriod());
                ex.setBizDate(alignDateToPeriod(req.getBizDate() != null ? req.getBizDate() : ex.getBizDate(), req.getPeriod()));
            } else if (req.getBizDate() != null) {
                ex.setBizDate(req.getBizDate());
                ex.setPeriod(req.getBizDate().format(YM));
            }
            if (req.getAllocBasis() != null) ex.setAllocBasis(req.getAllocBasis().trim());
            if (req.getRemark() != null) ex.setRemark(req.getRemark().trim());
        }
        // 确保凭证过账日期严格落入归属月份 period，杜绝补录历史月份时串账到当前月
        if (ex.getPeriod() != null && ex.getPeriod().matches("\\d{4}-\\d{2}")) {
            ex.setBizDate(alignDateToPeriod(ex.getBizDate(), ex.getPeriod()));
        }
        if (ex.getAmount() == null || ex.getAmount().signum() <= 0) {
            throw new BizException(400, "确认入账前请填写大于 0 的实际金额");
        }

        String accName = "管理费用-" + ex.getCategory();
        String modeLabel = MODE_RELATED.equalsIgnoreCase(ex.getBearMode()) ? "关联分摊·无票" : "对公实付";
        String summary = ex.getExpenseNo() + " " + ex.getCategory() + "(" + modeLabel + "·" + ex.getSourceParty() + ") ¥" + ex.getAmount();
        Long[] vids = voucherService.postOperatingExpense(
                ex.getId(), ex.getBearMode(), ex.getAccountCode(), accName, ex.getAmount(), ex.getBizDate(), summary);
        ex.setOpsVoucherId(vids[0]);
        ex.setTaxVoucherId(vids[1]);
        if (MODE_COMPANY.equalsIgnoreCase(ex.getBearMode())) {
            ex.setSettledAmount(ex.getAmount());
            ex.setStatus("已结清");
        } else {
            ex.setSettledAmount(ZERO);
            ex.setStatus("已入账");
        }
        ex.setOperatorName(currentOperator());
        expenseMapper.updateById(ex);
        auditLogService.record("运营费用入账", "operating_expense", ex.getId(), AuditLogService.EXECUTED,
                summary + " · ops凭证#" + vids[0] + (vids[1] == null ? "（税务账已隔离）" : " · tax凭证#" + vids[1]));
        return ex;
    }

    /** 作废费用单（已入账自动红冲凭证；草稿直接作废）。 */
    @Transactional(rollbackFor = Exception.class)
    public OperatingExpense voidExpense(Long id, String reason) {
        OperatingExpense ex = require(id);
        if ("已作废".equals(ex.getStatus())) {
            return ex;
        }
        if (MODE_RELATED.equalsIgnoreCase(ex.getBearMode()) && nz(ex.getSettledAmount()).signum() > 0) {
            throw new BizException(400, "该笔关联分摊已做过清账抵扣（已清 ¥" + ex.getSettledAmount() + "），不可直接作废");
        }
        String r = (reason == null || reason.trim().isEmpty()) ? "费用单作废" : reason.trim();
        if ("已入账".equals(ex.getStatus()) || "已结清".equals(ex.getStatus())) {
            voucherService.reverseBySource("operating_expense", ex.getId(), r);
        }
        ex.setStatus("已作废");
        ex.setRemark((ex.getRemark() == null || ex.getRemark().isEmpty() ? "" : ex.getRemark() + " | ") + "作废：" + r);
        expenseMapper.updateById(ex);
        auditLogService.record("作废运营费用", "operating_expense", ex.getId(), AuditLogService.EXECUTED,
                ex.getExpenseNo() + " · " + r);
        return ex;
    }

    /**
     * 一键安全删除费用单（支持草稿 / 已入账 / 已结清 / 已作废）：
     * 若单据已入账，自动红冲对应凭证并软删，同步回退月报、经营利润与 2241 关联往来余额。
     */
    @Transactional(rollbackFor = Exception.class)
    public void deleteDraft(Long id) {
        OperatingExpense ex = require(id);
        if (MODE_RELATED.equalsIgnoreCase(ex.getBearMode()) && nz(ex.getSettledAmount()).signum() > 0) {
            throw new BizException(400, "费用单 " + ex.getExpenseNo() + " 已做过关联清账抵扣（已清 ¥" + ex.getSettledAmount() + "），不可删除");
        }
        if ("已入账".equals(ex.getStatus()) || "已结清".equals(ex.getStatus())) {
            voucherService.reverseBySource("operating_expense", ex.getId(), "删除费用单自动红冲");
            ex.setStatus("已作废");
            expenseMapper.updateById(ex);
        }
        ex.setIsDeleted(1);
        expenseMapper.deleteById(ex.getId());
        auditLogService.record("删除运营费用", "operating_expense", ex.getId(), AuditLogService.EXECUTED,
                "删除费用单 " + ex.getExpenseNo() + "（" + ex.getPeriod() + " " + ex.getCategory() + " ¥" + ex.getAmount() + "）");
    }

    /** 批量一键删除费用单（已入账自动红冲凭证）。 */
    @Transactional(rollbackFor = Exception.class)
    public int batchDelete(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            throw new BizException(400, "请先勾选需要删除的费用单");
        }
        int cnt = 0;
        for (Long id : ids) {
            if (id == null) continue;
            deleteDraft(id);
            cnt++;
        }
        return cnt;
    }

    /** 一键去重清理：对指定年份中同月同分类同口径超过 1 笔的重复记录，仅保留最新 1 笔，其余自动红冲删除。 */
    @Transactional(rollbackFor = Exception.class)
    public ExpenseDtos.DedupeResult dedupeDuplicates(Integer year) {
        int y = year != null ? year : LocalDate.now().getYear();
        List<OperatingExpense> all = expenseMapper.selectList(new LambdaQueryWrapper<OperatingExpense>()
                .eq(OperatingExpense::getIsDeleted, 0)
                .ne(OperatingExpense::getStatus, "已作废")
                .likeRight(OperatingExpense::getPeriod, y + "-")
                .orderByDesc(OperatingExpense::getId));
        Map<String, List<OperatingExpense>> groups = new LinkedHashMap<>();
        for (OperatingExpense ex : all) {
            String key = ex.getPeriod() + "|" + ex.getCategory() + "|" + ex.getBearMode();
            groups.computeIfAbsent(key, k -> new ArrayList<>()).add(ex);
        }
        ExpenseDtos.DedupeResult res = new ExpenseDtos.DedupeResult();
        for (List<OperatingExpense> list : groups.values()) {
            if (list.size() <= 1) continue;
            res.setGroupsMerged(res.getGroupsMerged() + 1);
            // 保留最新一条（优先已入账），其余全部自动红冲删除
            list.sort((a, b) -> {
                int pa = ("已入账".equals(a.getStatus()) || "已结清".equals(a.getStatus())) ? 1 : 0;
                int pb = ("已入账".equals(b.getStatus()) || "已结清".equals(b.getStatus())) ? 1 : 0;
                if (pa != pb) return Integer.compare(pb, pa);
                return Long.compare(b.getId() == null ? 0 : b.getId(), a.getId() == null ? 0 : a.getId());
            });
            for (int i = 1; i < list.size(); i++) {
                OperatingExpense dup = list.get(i);
                if (MODE_RELATED.equalsIgnoreCase(dup.getBearMode()) && nz(dup.getSettledAmount()).signum() > 0) {
                    continue;
                }
                deleteDraft(dup.getId());
                res.setRemovedCount(res.getRemovedCount() + 1);
                res.setRemovedAmount(scale2(res.getRemovedAmount().add(nz(dup.getAmount()))));
            }
        }
        return res;
    }

    /** 清理同月同分类同口径下尚未清账的旧记录（已入账自动红冲凭证并软删），避免重复计算。 */
    private void replaceExistingInSlot(String period, String category, String bearMode, String reason) {
        List<OperatingExpense> existing = expenseMapper.selectList(new LambdaQueryWrapper<OperatingExpense>()
                .eq(OperatingExpense::getIsDeleted, 0)
                .eq(OperatingExpense::getPeriod, period)
                .eq(OperatingExpense::getCategory, category)
                .eq(OperatingExpense::getBearMode, bearMode)
                .ne(OperatingExpense::getStatus, "已作废"));
        for (OperatingExpense old : existing) {
            if (MODE_RELATED.equalsIgnoreCase(old.getBearMode()) && nz(old.getSettledAmount()).signum() > 0) {
                continue;
            }
            if ("已入账".equals(old.getStatus()) || "已结清".equals(old.getStatus())) {
                voucherService.reverseBySource("operating_expense", old.getId(), reason);
                old.setStatus("已作废");
                expenseMapper.updateById(old);
            }
            old.setIsDeleted(1);
            expenseMapper.deleteById(old.getId());
        }
    }

    // ==================== 关联公司往来清账 / 分红抵扣（2241） ====================

    public List<RelatedSettlement> listSettlements() {
        return settlementMapper.selectList(new LambdaQueryWrapper<RelatedSettlement>()
                .eq(RelatedSettlement::getIsDeleted, 0)
                .orderByDesc(RelatedSettlement::getSettleDate)
                .orderByDesc(RelatedSettlement::getId));
    }

    @Transactional(rollbackFor = Exception.class)
    public RelatedSettlement settleRelatedParty(ExpenseDtos.SettlementRequest req) {
        if (req == null || req.getAmount() == null || req.getAmount().signum() <= 0) {
            throw new BizException(400, "清账/抵扣金额必须大于 0");
        }
        String party = (req.getSourceParty() == null || req.getSourceParty().trim().isEmpty())
                ? "老板关联公司" : req.getSourceParty().trim();
        BigDecimal payAmt = scale2(req.getAmount());
        LocalDate date = req.getSettleDate() != null ? req.getSettleDate() : LocalDate.now();
        String method = (req.getSettleMethod() == null || req.getSettleMethod().trim().isEmpty())
                ? "股东分红抵扣" : req.getSettleMethod().trim();

        // 按 FIFO 匹配该关联公司未结清的分摊单
        List<OperatingExpense> openItems = expenseMapper.selectList(new LambdaQueryWrapper<OperatingExpense>()
                .eq(OperatingExpense::getIsDeleted, 0)
                .eq(OperatingExpense::getBearMode, MODE_RELATED)
                .eq(OperatingExpense::getSourceParty, party)
                .eq(OperatingExpense::getStatus, "已入账")
                .orderByAsc(OperatingExpense::getBizDate)
                .orderByAsc(OperatingExpense::getId));
        BigDecimal totalOpen = ZERO;
        for (OperatingExpense ex : openItems) {
            totalOpen = totalOpen.add(nz(ex.getAmount()).subtract(nz(ex.getSettledAmount())).max(ZERO));
        }
        if (payAmt.compareTo(scale2(totalOpen)) > 0) {
            throw new BizException(400, "清账金额 ¥" + payAmt + " 超过「" + party + "」当前未结关联往来余额 ¥" + scale2(totalOpen));
        }

        RelatedSettlement st = new RelatedSettlement();
        st.setSettlementNo(genSettlementNo(date));
        st.setSourceParty(party);
        st.setSettleDate(date);
        st.setAmount(payAmt);
        st.setSettleMethod(method);
        st.setOperatorName(currentOperator());
        st.setRemark(req.getRemark() == null ? null : req.getRemark().trim());
        st.setIsDeleted(0);
        settlementMapper.insert(st);

        Long opsVid = voucherService.postRelatedPartySettlement(st.getId(), method, payAmt, date,
                st.getSettlementNo() + " " + party + " · " + method + " ¥" + payAmt);
        st.setOpsVoucherId(opsVid);
        settlementMapper.updateById(st);

        // FIFO 冲减各笔关联分摊单的 settled_amount
        BigDecimal remain = payAmt;
        for (OperatingExpense ex : openItems) {
            if (remain.signum() <= 0) break;
            BigDecimal open = nz(ex.getAmount()).subtract(nz(ex.getSettledAmount())).max(ZERO);
            BigDecimal alloc = remain.min(open);
            ex.setSettledAmount(scale2(nz(ex.getSettledAmount()).add(alloc)));
            if (ex.getSettledAmount().compareTo(nz(ex.getAmount())) >= 0) {
                ex.setStatus("已结清");
            }
            expenseMapper.updateById(ex);
            remain = remain.subtract(alloc);
        }

        auditLogService.record("关联往来清账", "related_settlement", st.getId(), AuditLogService.EXECUTED,
                st.getSettlementNo() + " " + party + " " + method + " ¥" + payAmt + " · ops凭证#" + opsVid);
        return st;
    }

    // ==================== 月度分摊模板与一键生成当月草稿 ====================

    public List<ExpenseTemplate> listTemplates() {
        return templateMapper.selectList(new LambdaQueryWrapper<ExpenseTemplate>()
                .eq(ExpenseTemplate::getIsDeleted, 0)
                .orderByAsc(ExpenseTemplate::getId));
    }

    @Transactional(rollbackFor = Exception.class)
    public ExpenseTemplate saveTemplate(ExpenseDtos.TemplateSaveRequest req) {
        if (req == null || req.getName() == null || req.getName().trim().isEmpty()
                || req.getCategory() == null || req.getCategory().trim().isEmpty()) {
            throw new BizException(400, "模板名称与费用分类必填");
        }
        ExpenseTemplate t;
        if (req.getId() != null) {
            t = templateMapper.selectById(req.getId());
            if (t == null || Integer.valueOf(1).equals(t.getIsDeleted())) {
                throw new BizException(404, "模板不存在");
            }
        } else {
            t = new ExpenseTemplate();
            t.setIsDeleted(0);
        }
        t.setName(req.getName().trim());
        t.setCategory(req.getCategory().trim());
        t.setBearMode(MODE_COMPANY.equalsIgnoreCase(req.getBearMode()) ? MODE_COMPANY : MODE_RELATED);
        t.setSourceParty(req.getSourceParty() == null || req.getSourceParty().trim().isEmpty()
                ? "老板关联公司" : req.getSourceParty().trim());
        t.setDefaultAmount(req.getDefaultAmount() == null ? ZERO : scale2(req.getDefaultAmount().max(ZERO)));
        t.setAllocBasis(req.getAllocBasis() == null ? null : req.getAllocBasis().trim());
        t.setDayOfMonth(req.getDayOfMonth() == null ? 25 : Math.max(1, Math.min(28, req.getDayOfMonth())));
        t.setIncludeInWaterline(Boolean.TRUE.equals(req.getIncludeInWaterline()) ? 1 : 0);
        t.setEnabled(req.getEnabled() == null || req.getEnabled() ? 1 : 0);
        if (t.getId() == null) {
            templateMapper.insert(t);
        } else {
            templateMapper.updateById(t);
        }
        return t;
    }

    /** 按启用模板一键生成指定月份的费用/关联分摊草稿（防同月同模板重复生成）。 */
    @Transactional(rollbackFor = Exception.class)
    public ExpenseDtos.GenerateDraftsResult generateMonthlyDrafts(String period) {
        LocalDate now = LocalDate.now();
        String p = (period != null && period.matches("\\d{4}-\\d{2}")) ? period : now.format(YM);
        List<ExpenseTemplate> templates = templateMapper.selectList(new LambdaQueryWrapper<ExpenseTemplate>()
                .eq(ExpenseTemplate::getIsDeleted, 0)
                .eq(ExpenseTemplate::getEnabled, 1)
                .orderByAsc(ExpenseTemplate::getId));

        ExpenseDtos.GenerateDraftsResult res = new ExpenseDtos.GenerateDraftsResult();
        res.setPeriod(p);
        for (ExpenseTemplate t : templates) {
            long exists = expenseMapper.selectCount(new LambdaQueryWrapper<OperatingExpense>()
                    .eq(OperatingExpense::getIsDeleted, 0)
                    .eq(OperatingExpense::getPeriod, p)
                    .eq(OperatingExpense::getTemplateId, t.getId())
                    .ne(OperatingExpense::getStatus, "已作废"));
            if (exists > 0) {
                res.setSkippedCount(res.getSkippedCount() + 1);
                continue;
            }
            int day = t.getDayOfMonth() == null ? 25 : Math.max(1, Math.min(28, t.getDayOfMonth()));
            LocalDate bizDate = LocalDate.parse(p + "-" + String.format("%02d", day));
            OperatingExpense ex = new OperatingExpense();
            ex.setExpenseNo(genExpenseNo(bizDate));
            ex.setCategory(t.getCategory());
            ex.setAccountCode(resolveAccountCode(t.getCategory()));
            ex.setBearMode(t.getBearMode() == null ? MODE_RELATED : t.getBearMode());
            ex.setSourceParty(t.getSourceParty() == null ? "老板关联公司" : t.getSourceParty());
            ex.setPeriod(p);
            ex.setBizDate(bizDate);
            ex.setAmount(scale2(nz(t.getDefaultAmount())));
            ex.setSettledAmount(ZERO);
            ex.setHasInvoice(0);
            ex.setAllocBasis(t.getAllocBasis());
            ex.setStatus("草稿");
            ex.setTemplateId(t.getId());
            ex.setOperatorName(currentOperator());
            ex.setRemark("月度模板自动生成草稿，核对实际分摊金额后点「确认入账」");
            ex.setIsDeleted(0);
            expenseMapper.insert(ex);
            res.setCreatedCount(res.getCreatedCount() + 1);
            res.getCreatedNos().add(ex.getExpenseNo());
        }
        return res;
    }

    /** 供资金水位线调用：仅汇总勾选了「计入未来资金水位流出预测」的启用模板月度金额合计。 */
    public BigDecimal monthlyWaterlineOutflow() {
        List<ExpenseTemplate> templates = templateMapper.selectList(new LambdaQueryWrapper<ExpenseTemplate>()
                .eq(ExpenseTemplate::getIsDeleted, 0)
                .eq(ExpenseTemplate::getEnabled, 1)
                .eq(ExpenseTemplate::getIncludeInWaterline, 1));
        BigDecimal sum = ZERO;
        for (ExpenseTemplate t : templates) {
            if (t.getDefaultAmount() != null && t.getDefaultAmount().signum() > 0) {
                sum = sum.add(t.getDefaultAmount());
            }
        }
        return scale2(sum);
    }

    // ==================== V135 按月四项快录 / 跨月自动均摊 / 年度 1~12 月矩阵 ====================

    /** 选定某归属月份，一次录入 4 类服务费/报销（金额为 0 自动跳过），可选一键全部入经营账。 */
    @Transactional(rollbackFor = Exception.class)
    public ExpenseDtos.BatchCreateResult batchCreateForMonth(ExpenseDtos.BatchMonthRequest req) {
        if (req == null || req.getPeriod() == null || !req.getPeriod().matches("\\d{4}-\\d{2}")) {
            throw new BizException(400, "归属月份必填，格式 YYYY-MM");
        }
        if (req.getItems() == null || req.getItems().isEmpty()) {
            throw new BizException(400, "请至少填写一项金额大于 0 的费用");
        }
        String period = req.getPeriod();
        String bearMode = MODE_COMPANY.equalsIgnoreCase(req.getBearMode()) ? MODE_COMPANY : MODE_RELATED;
        String sourceParty = req.getSourceParty() == null || req.getSourceParty().trim().isEmpty()
                ? (MODE_RELATED.equals(bearMode) ? "老板关联公司" : "本司对公支付")
                : req.getSourceParty().trim();
        boolean confirmNow = Boolean.TRUE.equals(req.getConfirmNow());

        ExpenseDtos.BatchCreateResult res = new ExpenseDtos.BatchCreateResult();
        res.getPeriods().add(period);
        for (ExpenseDtos.BatchMonthItem item : req.getItems()) {
            if (item == null || item.getAmount() == null || item.getAmount().signum() <= 0) continue;
            if (item.getCategory() == null || item.getCategory().trim().isEmpty()) continue;
            ExpenseDtos.SaveRequest sr = new ExpenseDtos.SaveRequest();
            sr.setCategory(item.getCategory().trim());
            sr.setBearMode(bearMode);
            sr.setSourceParty(sourceParty);
            sr.setPeriod(period);
            sr.setBizDate(alignDateToPeriod(null, period));
            sr.setAmount(scale2(item.getAmount()));
            sr.setAllocBasis(item.getAllocBasis());
            sr.setRemark(item.getRemark());
            sr.setConfirmNow(confirmNow);
            sr.setOverwriteExisting(!Boolean.FALSE.equals(req.getOverwriteExisting()));
            OperatingExpense saved = save(sr);
            res.setCreatedCount(res.getCreatedCount() + 1);
            if ("已入账".equals(saved.getStatus()) || "已结清".equals(saved.getStatus())) {
                res.setPostedCount(res.getPostedCount() + 1);
            }
            res.setTotalAmount(scale2(res.getTotalAmount().add(nz(saved.getAmount()))));
            res.getExpenseNos().add(saved.getExpenseNo());
        }
        if (res.getCreatedCount() == 0) {
            throw new BizException(400, "未检测到金额大于 0 的费用项");
        }
        return res;
    }

    /** 跨月一次性费用自动按月均摊（如季度/年度顾问费按月拆单入各自归属月份，尾差调平至最后一月）。 */
    @Transactional(rollbackFor = Exception.class)
    public ExpenseDtos.BatchCreateResult spreadAcrossMonths(ExpenseDtos.SpreadRequest req) {
        if (req == null || req.getCategory() == null || req.getCategory().trim().isEmpty()) {
            throw new BizException(400, "费用分类必填");
        }
        if (req.getStartPeriod() == null || !req.getStartPeriod().matches("\\d{4}-\\d{2}")
                || req.getEndPeriod() == null || !req.getEndPeriod().matches("\\d{4}-\\d{2}")) {
            throw new BizException(400, "起止月份必填，格式 YYYY-MM");
        }
        if (req.getTotalAmount() == null || req.getTotalAmount().signum() <= 0) {
            throw new BizException(400, "均摊总金额必须大于 0");
        }
        YearMonth start = YearMonth.parse(req.getStartPeriod());
        YearMonth end = YearMonth.parse(req.getEndPeriod());
        if (end.isBefore(start)) {
            throw new BizException(400, "结束月份不能早于起始月份");
        }
        List<YearMonth> yms = new ArrayList<>();
        for (YearMonth cur = start; !cur.isAfter(end); cur = cur.plusMonths(1)) {
            yms.add(cur);
            if (yms.size() > 36) {
                throw new BizException(400, "单次跨月均摊最多支持 36 个月");
            }
        }
        int n = yms.size();
        BigDecimal total = scale2(req.getTotalAmount());
        BigDecimal perMonth = total.divide(BigDecimal.valueOf(n), 2, RoundingMode.DOWN);
        BigDecimal lastMonth = total.subtract(perMonth.multiply(BigDecimal.valueOf(n - 1)));

        String bearMode = MODE_COMPANY.equalsIgnoreCase(req.getBearMode()) ? MODE_COMPANY : MODE_RELATED;
        String sourceParty = req.getSourceParty() == null || req.getSourceParty().trim().isEmpty()
                ? (MODE_RELATED.equals(bearMode) ? "老板关联公司" : "本司对公支付")
                : req.getSourceParty().trim();
        String baseBasis = req.getAllocBasis() == null ? "" : req.getAllocBasis().trim();
        String spreadNote = "跨月均摊 " + req.getStartPeriod() + "~" + req.getEndPeriod() + " 共" + n + "个月（总额 ¥" + total + "）";
        String fullBasis = baseBasis.isEmpty() ? spreadNote : baseBasis + " · " + spreadNote;

        ExpenseDtos.BatchCreateResult res = new ExpenseDtos.BatchCreateResult();
        for (int i = 0; i < n; i++) {
            YearMonth ym = yms.get(i);
            String p = ym.toString();
            BigDecimal mAmt = (i == n - 1) ? scale2(lastMonth) : scale2(perMonth);
            ExpenseDtos.SaveRequest sr = new ExpenseDtos.SaveRequest();
            sr.setCategory(req.getCategory().trim());
            sr.setBearMode(bearMode);
            sr.setSourceParty(sourceParty);
            sr.setPeriod(p);
            sr.setBizDate(ym.atEndOfMonth());
            sr.setAmount(mAmt);
            sr.setAllocBasis(fullBasis);
            sr.setRemark(req.getRemark());
            sr.setConfirmNow(Boolean.TRUE.equals(req.getConfirmNow()));
            sr.setOverwriteExisting(!Boolean.FALSE.equals(req.getOverwriteExisting()));
            OperatingExpense saved = save(sr);
            res.setCreatedCount(res.getCreatedCount() + 1);
            if ("已入账".equals(saved.getStatus()) || "已结清".equals(saved.getStatus())) {
                res.setPostedCount(res.getPostedCount() + 1);
            }
            res.setTotalAmount(scale2(res.getTotalAmount().add(mAmt)));
            res.getPeriods().add(p);
            res.getExpenseNos().add(saved.getExpenseNo());
        }
        return res;
    }

    /** 年度 1~12 月费用横向矩阵 + 按月关联公司挂账明细（一眼看清每月金额与漏录月份）。 */
    public ExpenseDtos.AnnualMatrixResp annualMatrix(Integer year, String bearModeFilter) {
        int y = year != null ? year : LocalDate.now().getYear();
        String yearPrefix = y + "-";
        ExpenseDtos.AnnualMatrixResp resp = new ExpenseDtos.AnnualMatrixResp();
        resp.setYear(y);
        resp.setBearMode(bearModeFilter);

        Map<String, ExpenseDtos.AnnualCategoryRow> rowMap = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : CATEGORY_ACCOUNT.entrySet()) {
            rowMap.put(e.getKey(), initAnnualRow(e.getKey(), e.getValue(), y));
        }
        List<ExpenseDtos.MonthCell> colTotals = init12Months(y);

        List<OperatingExpense> list = expenseMapper.selectList(new LambdaQueryWrapper<OperatingExpense>()
                .eq(OperatingExpense::getIsDeleted, 0)
                .ne(OperatingExpense::getStatus, "已作废")
                .likeRight(OperatingExpense::getPeriod, yearPrefix)
                .eq(bearModeFilter != null && !bearModeFilter.isEmpty(), OperatingExpense::getBearMode, bearModeFilter));

        Map<String, ExpenseDtos.RelatedMonthRow> relMonthMap = new LinkedHashMap<>();
        BigDecimal grandTotal = ZERO, grandRelated = ZERO, grandCompany = ZERO;

        for (OperatingExpense ex : list) {
            if (ex.getPeriod() == null || ex.getPeriod().length() < 7) continue;
            int m;
            try { m = Integer.parseInt(ex.getPeriod().substring(5, 7)); } catch (NumberFormatException ignore) { continue; }
            if (m < 1 || m > 12) continue;

            BigDecimal amt = nz(ex.getAmount());
            boolean posted = "已入账".equals(ex.getStatus()) || "已结清".equals(ex.getStatus());
            boolean isRelated = MODE_RELATED.equalsIgnoreCase(ex.getBearMode());

            ExpenseDtos.AnnualCategoryRow row = rowMap.computeIfAbsent(ex.getCategory(),
                    k -> initAnnualRow(k, resolveAccountCode(k), y));
            ExpenseDtos.MonthCell cell = row.getMonths().get(m - 1);
            ExpenseDtos.MonthCell col = colTotals.get(m - 1);

            if ("草稿".equals(ex.getStatus())) {
                cell.setDraftCount(cell.getDraftCount() + 1);
                cell.setDraftAmount(scale2(cell.getDraftAmount().add(amt)));
                col.setDraftCount(col.getDraftCount() + 1);
                col.setDraftAmount(scale2(col.getDraftAmount().add(amt)));
            } else if (posted) {
                cell.setPostedAmount(scale2(cell.getPostedAmount().add(amt)));
                cell.setItemCount(cell.getItemCount() + 1);
                col.setPostedAmount(scale2(col.getPostedAmount().add(amt)));
                col.setItemCount(col.getItemCount() + 1);

                row.setYearTotal(scale2(row.getYearTotal().add(amt)));
                grandTotal = grandTotal.add(amt);
                if (isRelated) {
                    row.setYearRelatedAlloc(scale2(row.getYearRelatedAlloc().add(amt)));
                    grandRelated = grandRelated.add(amt);

                    String party = (ex.getSourceParty() == null || ex.getSourceParty().trim().isEmpty())
                            ? "老板关联公司" : ex.getSourceParty().trim();
                    String rk = ex.getPeriod() + "|" + party;
                    ExpenseDtos.RelatedMonthRow rm = relMonthMap.computeIfAbsent(rk, k -> {
                        ExpenseDtos.RelatedMonthRow r = new ExpenseDtos.RelatedMonthRow();
                        r.setPeriod(ex.getPeriod());
                        r.setSourceParty(party);
                        return r;
                    });
                    BigDecimal settled = nz(ex.getSettledAmount()).min(amt);
                    rm.setAllocated(scale2(rm.getAllocated().add(amt)));
                    rm.setSettled(scale2(rm.getSettled().add(settled)));
                    rm.setBalance(scale2(rm.getAllocated().subtract(rm.getSettled()).max(ZERO)));
                    rm.setCount(rm.getCount() + 1);
                } else {
                    row.setYearCompanyPaid(scale2(row.getYearCompanyPaid().add(amt)));
                    grandCompany = grandCompany.add(amt);
                }
            }
        }

        List<ExpenseDtos.RelatedMonthRow> relRows = new ArrayList<>(relMonthMap.values());
        relRows.sort(Comparator.comparing(ExpenseDtos.RelatedMonthRow::getPeriod).reversed()
                .thenComparing(ExpenseDtos.RelatedMonthRow::getSourceParty));

        resp.setRows(new ArrayList<>(rowMap.values()));
        resp.setMonthTotals(colTotals);
        resp.setGrandTotal(scale2(grandTotal));
        resp.setGrandRelatedAlloc(scale2(grandRelated));
        resp.setGrandCompanyPaid(scale2(grandCompany));
        resp.setGrandBookTaxDiff(scale2(grandRelated));
        resp.setRelatedByMonth(relRows);
        return resp;
    }

    private static ExpenseDtos.AnnualCategoryRow initAnnualRow(String category, String accountCode, int year) {
        ExpenseDtos.AnnualCategoryRow r = new ExpenseDtos.AnnualCategoryRow();
        r.setCategory(category);
        r.setAccountCode(accountCode);
        r.setMonths(init12Months(year));
        return r;
    }

    private static List<ExpenseDtos.MonthCell> init12Months(int year) {
        List<ExpenseDtos.MonthCell> list = new ArrayList<>(12);
        for (int m = 1; m <= 12; m++) {
            ExpenseDtos.MonthCell c = new ExpenseDtos.MonthCell();
            c.setMonth(m);
            c.setPeriod(String.format("%04d-%02d", year, m));
            list.add(c);
        }
        return list;
    }

    /** 若日期为空或不在目标归属月份内，自动对齐至归属月份月末（当月则取今天），确保凭证账期绝对不串月。 */
    public static LocalDate alignDateToPeriod(LocalDate date, String period) {
        YearMonth ym = YearMonth.parse(period);
        if (date != null && YearMonth.from(date).equals(ym)) {
            return date;
        }
        LocalDate today = LocalDate.now();
        return YearMonth.from(today).equals(ym) ? today : ym.atEndOfMonth();
    }

    // ==================== 辅助工具 ====================

    public static String resolveAccountCode(String category) {
        if (category == null) return "6602.99";
        return CATEGORY_ACCOUNT.getOrDefault(category.trim(), "6602.99");
    }

    private OperatingExpense require(Long id) {
        OperatingExpense ex = expenseMapper.selectById(id);
        if (ex == null || Integer.valueOf(1).equals(ex.getIsDeleted())) {
            throw new BizException(404, "运营费用单不存在: #" + id);
        }
        return ex;
    }

    private String genExpenseNo(LocalDate bizDate) {
        String ym = bizDate.format(YM_COMPACT);
        long cnt = expenseMapper.selectCount(new LambdaQueryWrapper<OperatingExpense>()
                .likeRight(OperatingExpense::getExpenseNo, "FY-" + ym + "-"));
        for (int i = 1; i <= 9999; i++) {
            String no = "FY-" + ym + "-" + String.format("%04d", cnt + i);
            long dup = expenseMapper.selectCount(new LambdaQueryWrapper<OperatingExpense>()
                    .eq(OperatingExpense::getExpenseNo, no));
            if (dup == 0) return no;
        }
        return "FY-" + ym + "-" + System.currentTimeMillis() % 100000;
    }

    private String genSettlementNo(LocalDate date) {
        String ym = date.format(YM_COMPACT);
        long cnt = settlementMapper.selectCount(new LambdaQueryWrapper<RelatedSettlement>()
                .likeRight(RelatedSettlement::getSettlementNo, "JS-" + ym + "-"));
        for (int i = 1; i <= 9999; i++) {
            String no = "JS-" + ym + "-" + String.format("%04d", cnt + i);
            long dup = settlementMapper.selectCount(new LambdaQueryWrapper<RelatedSettlement>()
                    .eq(RelatedSettlement::getSettlementNo, no));
            if (dup == 0) return no;
        }
        return "JS-" + ym + "-" + System.currentTimeMillis() % 100000;
    }

    private static String currentOperator() {
        CurrentUser cu = UserContext.get();
        return cu != null && cu.getUserName() != null ? cu.getUserName() : "系统";
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? ZERO : v;
    }

    private static BigDecimal scale2(BigDecimal v) {
        return nz(v).setScale(2, RoundingMode.HALF_UP);
    }
}
