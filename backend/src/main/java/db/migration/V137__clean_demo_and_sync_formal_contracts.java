package db.migration;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * V137: 按用户确认清理全部【自测演练】/DEMO 测试合同与测试数据，
 * 严格保留广州金铁牛与深圳市蚂蚁动力采购合同及所有真实客户/供应商/考察/运营费用记录，
 * 并依据两份正式履约合同全链路跑通数据：
 * 1. YAOSHI-货架租赁-2026001（茶塘园区1楼B区重型货架，280,000元，60期，月租7,184.95元，期末5%优先购买价14,000.00元，YS-HJ-20260001）；
 * 2. YAOSHI-播种墙租赁-2026001（112格口立体智能播种墙，评估原值258,597.33元，实际采购单价222,662.47元，36期，月租9,251.23元，期末5%优先购买价12,929.87元，YS-BZ-20260001）。
 */
public class V137__clean_demo_and_sync_formal_contracts extends BaseJavaMigration {

    private static final String CUSTOMER_YUNSHAN = "广东云山供应链科技有限公司";
    private static final String SUPPLIER_JINTIENIU = "广州金铁牛货架有限公司";
    private static final String SUPPLIER_MAYIDONGLI = "深圳市蚂蚁动力技术有限公司";

    private static final String RACK_CONTRACT_NO = "YAOSHI-货架租赁-2026001";
    private static final String SORTER_CONTRACT_NO = "YAOSHI-播种墙租赁-2026001";
    private static final String RACK_SERIAL_NO = "YS-HJ-20260001";
    private static final String SORTER_SERIAL_NO = "YS-BZ-20260001";

    @Override
    public Integer getChecksum() {
        return 13701;
    }

    @Override
    public void migrate(Context context) throws Exception {
        Connection connection = context.getConnection();
        boolean ownTx = connection.getAutoCommit();
        if (ownTx) {
            connection.setAutoCommit(false);
        }
        try {
            JdbcTemplate db = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
            int demoCleaned = cleanDemoData(db);
            String syncSummary = syncFormalContracts(db);
            db.update("INSERT INTO yc_rent_audit_log(action,target_type,target_id,result,operator_name,operator_role,detail) VALUES(?,?,?,?,?,?,?)",
                    "清理自测数据并跑通正式履约合同", "system", 0L, "EXECUTED", "V137 数据迁移", "系统",
                    "清理自测演练核心对象 " + demoCleaned + " 条（完整保留金铁牛/蚂蚁动力采购合同及真实客户/供应商/运营费用）；" + syncSummary);
            if (ownTx) {
                connection.commit();
            }
        } catch (Exception e) {
            if (ownTx) {
                connection.rollback();
            }
            throw e;
        } finally {
            if (ownTx) {
                connection.setAutoCommit(true);
            }
        }
    }

    // ============ 1. 严格隔离清理【自测演练】与 DEMO 测试数据 ============

    private int cleanDemoData(JdbcTemplate db) {
        Set<Long> demoCusts = ids(db, "SELECT id FROM yc_rent_customer WHERE is_deleted=0 AND name LIKE '%【自测演练】%'");
        Set<Long> demoSups = ids(db, "SELECT id FROM yc_rent_supplier WHERE is_deleted=0 AND name LIKE '%【自测演练】%'");

        // 硬护栏：绝不允许任何含「金铁牛」或「蚂蚁动力」的供应商进入待删集合
        Set<Long> protectedSups = ids(db, "SELECT id FROM yc_rent_supplier WHERE name LIKE '%金铁牛%' OR name LIKE '%蚂蚁动力%'");
        demoSups.removeAll(protectedSups);

        Set<Long> demoContracts = ids(db, "SELECT id FROM yc_rent_contract WHERE is_deleted=0 AND ("
                + "customer_id IN " + in(demoCusts)
                + " OR UPPER(no) LIKE '%DEMO-B1%' OR UPPER(no) LIKE '%CT-DEMO%' OR remark LIKE '%【自测演练】%')");
        // 绝不删正式 YAOSHI 合同
        Set<Long> protectedContracts = ids(db, "SELECT id FROM yc_rent_contract WHERE no IN ('" + RACK_CONTRACT_NO + "','" + SORTER_CONTRACT_NO + "')");
        demoContracts.removeAll(protectedContracts);

        Set<Long> demoPcs = ids(db, "SELECT id FROM yc_rent_purchase_contract WHERE is_deleted=0 AND ("
                + "supplier_id IN " + in(demoSups)
                + " OR rent_contract_id IN " + in(demoContracts)
                + " OR UPPER(contract_no) LIKE '%DEMO-B1%' OR UPPER(contract_no) LIKE '%PC-DEMO%')");
        // 硬护栏：绝不删金铁牛或蚂蚁动力的任何采购合同
        if (!protectedSups.isEmpty()) {
            Set<Long> protectedPcs = ids(db, "SELECT id FROM yc_rent_purchase_contract WHERE supplier_id IN " + in(protectedSups));
            demoPcs.removeAll(protectedPcs);
        }

        Set<Long> demoProjects = ids(db, "SELECT id FROM yc_rent_project WHERE is_deleted=0 AND ("
                + "name LIKE '%【自测演练】%' OR UPPER(project_no) LIKE '%DEMO%'"
                + " OR rent_contract_id IN " + in(demoContracts)
                + " OR purchase_contract_id IN " + in(demoPcs) + ")");

        Set<Long> demoAssets = ids(db, "SELECT id FROM yc_rent_asset WHERE is_deleted=0 AND ("
                + "contract_id IN " + in(demoContracts)
                + " OR current_holder_customer_id IN " + in(demoCusts)
                + " OR supplier_id IN " + in(demoSups)
                + " OR model LIKE '%【自测演练】%' OR remark LIKE '%【自测演练】%' OR UPPER(serial_no) LIKE '%DEMO%')");

        Set<Long> demoBills = ids(db, "SELECT id FROM yc_rent_rent_bill WHERE is_deleted=0 AND contract_id IN " + in(demoContracts));
        Set<Long> demoPays = ids(db, "SELECT id FROM yc_rent_supplier_payment WHERE pc_id IN " + in(demoPcs));

        Set<Long> demoStmts = ids(db, "SELECT id FROM yc_rent_bank_statement WHERE is_deleted=0 AND ("
                + "counterparty_name LIKE '%【自测演练】%' OR UPPER(memo) LIKE '%DEMO%' OR UPPER(bank_serial) LIKE '%DEMO%'"
                + " OR (match_type='RENT_BILL' AND matched_biz_id IN " + in(demoBills) + "))");

        Set<Long> demoVouchers = ids(db, "SELECT id FROM yc_rent_voucher WHERE is_deleted=0 AND ("
                + "(source_doc_type='rent_bill' AND source_doc_id IN " + in(demoBills) + ")"
                + " OR (source_doc_type='supplier_payment' AND source_doc_id IN " + in(demoPays) + ")"
                + " OR (source_doc_type='depreciation' AND source_doc_id IN " + in(demoAssets) + ")"
                + " OR summary LIKE '%【自测演练】%' OR UPPER(summary) LIKE '%DEMO%')");
        demoVouchers.addAll(ids(db, "SELECT voucher_id FROM yc_rent_supplier_payment WHERE id IN " + in(demoPays)));
        demoVouchers.addAll(ids(db, "SELECT voucher_id FROM yc_rent_asset_depreciation_line WHERE asset_id IN " + in(demoAssets)));

        // 按依赖顺序安全清理
        if (!demoVouchers.isEmpty()) {
            db.update("DELETE FROM yc_rent_ledger_book WHERE voucher_id IN " + in(demoVouchers));
            soft(db, "voucher_line", "voucher_id IN " + in(demoVouchers));
            soft(db, "voucher", "id IN " + in(demoVouchers));
        }
        if (!demoStmts.isEmpty()) {
            soft(db, "bank_statement", "id IN " + in(demoStmts));
        }
        if (!demoContracts.isEmpty() || !demoBills.isEmpty()) {
            db.update("DELETE FROM yc_rent_overdue_case WHERE contract_id IN " + in(demoContracts) + " OR rent_bill_id IN " + in(demoBills));
        }
        if (!demoBills.isEmpty()) {
            db.update("UPDATE yc_rent_rent_bill SET is_deleted=1, bill_no=CONCAT(LEFT(bill_no,32),'#DEL',id) WHERE id IN " + in(demoBills));
        }
        if (!demoContracts.isEmpty()) {
            db.update("DELETE FROM yc_rent_rent_schedule WHERE contract_id IN " + in(demoContracts));
            for (String tbl : Arrays.asList("contract_asset", "contract_boq", "contract_change", "deposit_ledger", "repossess_order")) {
                soft(db, tbl, "contract_id IN " + in(demoContracts));
            }
            db.update("UPDATE yc_rent_contract SET is_deleted=1, status='已作废', no=CONCAT(LEFT(no,32),'#DEL',id) WHERE id IN " + in(demoContracts));
        }
        if (!demoPays.isEmpty()) {
            db.update("UPDATE yc_rent_supplier_payment SET status='撤销' WHERE id IN " + in(demoPays));
            db.update("DELETE FROM yc_rent_supplier_payment_alloc WHERE payment_id IN " + in(demoPays));
        }
        if (!demoPcs.isEmpty()) {
            db.update("UPDATE yc_rent_purchase_invoice SET status='作废' WHERE pc_id IN " + in(demoPcs));
            db.update("DELETE FROM yc_rent_purchase_contract_term WHERE pc_id IN " + in(demoPcs));
            db.update("UPDATE yc_rent_purchase_contract SET is_deleted=1, status='作废', contract_no=CONCAT(LEFT(contract_no,32),'#DEL',id) WHERE id IN " + in(demoPcs));
        }
        if (!demoProjects.isEmpty()) {
            db.update("UPDATE yc_rent_project SET is_deleted=1, project_no=CONCAT(LEFT(project_no,32),'#DEL',id) WHERE id IN " + in(demoProjects));
        }
        if (!demoAssets.isEmpty()) {
            for (String tbl : Arrays.asList("asset_depreciation_line", "asset_event", "asset_bom", "contract_asset")) {
                soft(db, tbl, "asset_id IN " + in(demoAssets));
            }
            db.update("UPDATE yc_rent_asset SET is_deleted=1, serial_no=CONCAT(LEFT(serial_no,32),'#DEL',id) WHERE id IN " + in(demoAssets));
        }
        // 清理带【自测演练】/DEMO 的系统任务与考察单（不影响 9 条真实考察记录）
        soft(db, "task", "title LIKE '%【自测演练】%' OR UPPER(title) LIKE '%DEMO-B1%' OR UPPER(title) LIKE '%CT-DEMO%'"
                + " OR (biz_type='rent_bill' AND biz_id IN " + in(demoBills) + ")");
        soft(db, "supplier_inspection", "company_name LIKE '%【自测演练】%'");
        if (!demoCusts.isEmpty()) {
            soft(db, "customer", "id IN " + in(demoCusts));
        }
        if (!demoSups.isEmpty()) {
            soft(db, "supplier", "id IN " + in(demoSups));
        }

        return demoCusts.size() + demoSups.size() + demoContracts.size() + demoPcs.size()
                + demoProjects.size() + demoAssets.size() + demoBills.size() + demoStmts.size() + demoVouchers.size();
    }

    // ============ 2. 按两份正式履约合同全链路校准与跑通 ============

    private String syncFormalContracts(JdbcTemplate db) {
        Long customerId = querySingleId(db, "SELECT id FROM yc_rent_customer WHERE is_deleted=0 AND TRIM(name)=? ORDER BY id LIMIT 1", CUSTOMER_YUNSHAN);
        if (customerId == null) {
            return "未检测到客户「" + CUSTOMER_YUNSHAN + "」，跳过正式合同跑通";
        }
        Long rackSupId = querySingleId(db, "SELECT id FROM yc_rent_supplier WHERE is_deleted=0 AND name LIKE '%金铁牛%' ORDER BY id LIMIT 1");
        Long sorterSupId = querySingleId(db, "SELECT id FROM yc_rent_supplier WHERE is_deleted=0 AND name LIKE '%蚂蚁动力%' ORDER BY id LIMIT 1");

        Long rackContractId = syncRackContract(db, customerId, rackSupId);
        Long sorterContractId = syncSorterContract(db, customerId, sorterSupId);

        return "已校准货架合同#" + rackContractId + "（" + RACK_CONTRACT_NO + " · 月租7,184.95×60期 · 5%买断14,000）"
                + "；已跑通播种墙合同#" + sorterContractId + "（" + SORTER_CONTRACT_NO + " · 实采222,662.47/评估258,597.33 · 月租9,251.23×36期 · 5%买断12,929.87）";
    }

    /** 合同 1：茶塘园区1楼B区重型货架（YAOSHI-货架租赁-2026001） */
    private Long syncRackContract(JdbcTemplate db, Long customerId, Long supplierId) {
        BigDecimal evalPrice = new BigDecimal("280000.00");
        BigDecimal purchasePrice = new BigDecimal("280000.00");
        BigDecimal monthRent = new BigDecimal("7184.95");
        BigDecimal residual = new BigDecimal("14000.00");
        String remark = "对应采购合同 GZJTN20260820LGY01（广州金铁牛·5年质保）；评估原值280,000.00元；60期月租7,184.95元合计431,097.00元（3%专票），免押金，期末5%优先购买价14,000.00元（二手专票），总支出445,097.00元";

        Long contractId = querySingleId(db, "SELECT id FROM yc_rent_contract WHERE is_deleted=0 AND no=? ORDER BY id LIMIT 1", RACK_CONTRACT_NO);
        if (contractId != null) {
            db.update("UPDATE yc_rent_contract SET customer_id=?, nature='有形动产经营租赁', status='生效',"
                    + " term_months=60, month_rent=?, deposit=0.00, end_transfer_price=?,"
                    + " target_irr=0.21220000, lease_annual_rate=20.00, interest_mode='d',"
                    + " equipment_total=?, boq_discount_amount=4838.00, final_deal_price=?,"
                    + " sign_date='2026-10-01', start_date='2026-10-01', first_pay_date='2026-11-15', pay_day_of_month=15,"
                    + " invoice_tax_rate=0.030000, invoice_deadline_days=10, overdue_daily_rate=0.000500,"
                    + " remark=? WHERE id=?",
                    customerId, monthRent, residual, evalPrice, evalPrice, remark, contractId);
        } else {
            contractId = insertAndReturnId(db,
                    "INSERT INTO yc_rent_contract(no,customer_id,nature,status,term_months,month_rent,deposit,end_transfer_price,"
                            + "target_irr,lease_annual_rate,interest_mode,tax_rate,equipment_total,boq_discount_amount,final_deal_price,"
                            + "sign_date,start_date,first_pay_date,pay_day_of_month,invoice_tax_rate,invoice_deadline_days,overdue_daily_rate,remark,is_deleted)"
                            + " VALUES(?,?,'有形动产经营租赁','生效',60,?,0.00,?,0.21220000,20.00,'d',0.130000,?,4838.00,?,"
                            + "'2026-10-01','2026-10-01','2026-11-15',15,0.030000,10,0.000500,?,0)",
                    RACK_CONTRACT_NO, customerId, monthRent, residual, evalPrice, evalPrice, remark);
        }

        // 查找或建档货架工程套装资产，铭牌号对齐 YS-HJ-20260001
        Long assetId = querySingleId(db, "SELECT id FROM yc_rent_asset WHERE is_deleted=0 AND (contract_id=? OR serial_no=?) ORDER BY id LIMIT 1",
                contractId, RACK_SERIAL_NO);
        if (assetId == null) {
            assetId = querySingleId(db, "SELECT asset_id FROM yc_rent_contract_asset WHERE is_deleted=0 AND contract_id=? ORDER BY id LIMIT 1", contractId);
        }
        if (assetId != null) {
            Long occupiedByOther = querySingleId(db, "SELECT id FROM yc_rent_asset WHERE serial_no=? AND id<>? LIMIT 1", RACK_SERIAL_NO, assetId);
            String targetSerial = occupiedByOther == null ? RACK_SERIAL_NO
                    : db.queryForObject("SELECT serial_no FROM yc_rent_asset WHERE id=?", String.class, assetId);
            db.update("UPDATE yc_rent_asset SET serial_no=?, category='货架', asset_mode='工程套装',"
                    + " model='茶塘园区重型横梁货架整套（Q235B·2279货位·均载2000kg/层）',"
                    + " market_price=?, purchase_price=?, deal_price_override=?, supplier_id=COALESCE(?, supplier_id),"
                    + " status='在租', current_holder_customer_id=?, contract_id=?, contract_no=?,"
                    + " warranty_years=5, warranty_start_date='2026-10-01', warranty_end_date='2031-09-30',"
                    + " pallet_slots=2279, warehouse_zone='茶塘园区1楼B区', delivery_address='广州市花都区炭步镇茶塘园区 1楼B区'"
                    + " WHERE id=?",
                    targetSerial, evalPrice, purchasePrice, evalPrice, supplierId, customerId, contractId, RACK_CONTRACT_NO, assetId);
        } else {
            assetId = insertAndReturnId(db,
                    "INSERT INTO yc_rent_asset(serial_no,contract_no,category,asset_mode,model,market_price,purchase_price,deal_price_override,"
                            + "supplier_id,status,current_holder_customer_id,contract_id,warranty_years,warranty_start_date,warranty_end_date,"
                            + "pallet_slots,warehouse_zone,delivery_address,remark,is_deleted)"
                            + " VALUES(?,?,'货架','工程套装','茶塘园区重型横梁货架整套（Q235B·2279货位·均载2000kg/层）',?,?,?,?,'在租',?,?,5,'2026-10-01','2031-09-30',"
                            + "2279,'茶塘园区1楼B区','广州市花都区炭步镇茶塘园区 1楼B区','广州金铁牛供货·5年原厂免费质保',0)",
                    RACK_SERIAL_NO, RACK_CONTRACT_NO, evalPrice, purchasePrice, evalPrice, supplierId, customerId, contractId);
            insertDeployEvents(db, assetId, contractId, "2026-08-20", "2026-09-28", "2026-10-01", "茶塘园区重型货架（广州金铁牛）");
        }

        // 合同-资产关联单台月租对齐 7,184.95
        Long caId = querySingleId(db, "SELECT id FROM yc_rent_contract_asset WHERE is_deleted=0 AND contract_id=? AND asset_id=? LIMIT 1", contractId, assetId);
        if (caId != null) {
            db.update("UPDATE yc_rent_contract_asset SET alloc_rent=? WHERE id=?", monthRent, caId);
        } else {
            db.update("INSERT INTO yc_rent_contract_asset(contract_id,asset_id,alloc_rent,is_deleted) VALUES(?,?,?,0)",
                    contractId, assetId, monthRent);
        }

        // 重建 60 期模式 D 租金计划，并同步更新未实收的 P01/P02 收租单金额至 7,184.95
        rebuildModeDScheduleAndSyncDueBills(db, contractId, RACK_CONTRACT_NO, evalPrice, residual, monthRent, 60,
                LocalDate.of(2026, 11, 15), 15);

        // 保留金铁牛采购合同并确保关联
        Long pcId = supplierId == null ? null : querySingleId(db,
                "SELECT id FROM yc_rent_purchase_contract WHERE is_deleted=0 AND status<>'作废' AND supplier_id=? ORDER BY id LIMIT 1",
                supplierId);
        if (pcId != null) {
            db.update("UPDATE yc_rent_purchase_contract SET rent_contract_id=? WHERE id=?", contractId, pcId);
        }

        // 对齐货架项目中心记录
        String prjNo = "PRJ-" + RACK_CONTRACT_NO;
        Long prjId = querySingleId(db, "SELECT id FROM yc_rent_project WHERE is_deleted=0 AND (rent_contract_id=? OR project_no=?) ORDER BY id LIMIT 1",
                contractId, prjNo);
        if (prjId != null) {
            db.update("UPDATE yc_rent_project SET customer_id=?, supplier_id=COALESCE(?,supplier_id), rent_contract_id=?,"
                    + " purchase_contract_id=COALESCE(?,purchase_contract_id), primary_asset_id=?, stage='收租运营',"
                    + " pallet_slots=2279, warehouse_zone='茶塘园区1楼B区', delivery_address='广州市花都区炭步镇茶塘园区 1楼B区',"
                    + " warranty_years=5, warranty_end_date='2031-09-30',"
                    + " quote_principal=?, quote_annual_rate=0.2000, quote_term_months=60, quote_month_rent=?, quote_buyout_price=? WHERE id=?",
                    customerId, supplierId, contractId, pcId, assetId, evalPrice, monthRent, residual, prjId);
        } else {
            insertAndReturnId(db,
                    "INSERT INTO yc_rent_project(project_no,name,asset_mode,customer_id,supplier_id,rent_contract_id,purchase_contract_id,primary_asset_id,"
                            + "stage,pallet_slots,warehouse_zone,delivery_address,acceptance_date,warranty_years,warranty_end_date,"
                            + "quote_principal,quote_annual_rate,quote_term_months,quote_month_rent,quote_buyout_price,create_by_name,is_deleted)"
                            + " VALUES(?,'云山快仓·茶塘B区2279货位重型货架项目','工程套装',?,?,?,?,?,'收租运营',2279,'茶塘园区1楼B区',"
                            + "'广州市花都区炭步镇茶塘园区 1楼B区','2026-09-28',5,'2031-09-30',?,0.2000,60,?,?,'系统',0)",
                    prjNo, customerId, supplierId, contractId, pcId, assetId, evalPrice, monthRent, residual);
        }

        return contractId;
    }

    /** 合同 2：112格口4层7列立体智能播种墙（YAOSHI-播种墙租赁-2026001） */
    private Long syncSorterContract(JdbcTemplate db, Long customerId, Long supplierId) {
        BigDecimal evalPrice = new BigDecimal("258597.33");
        BigDecimal purchasePrice = new BigDecimal("222662.47");
        BigDecimal monthRent = new BigDecimal("9251.23");
        BigDecimal residual = new BigDecimal("12929.87");
        String remark = "112格口立体智能播种墙（铭牌YS-BZ-20260001）；评估原值258,597.33元，实采价222,662.47元（蚂蚁动力·1年质保）；36期月租9,251.23元合计333,044.28元（3%专票），免押金，期末5%购买价12,929.87元，总支出345,974.15元";

        Long contractId = querySingleId(db, "SELECT id FROM yc_rent_contract WHERE is_deleted=0 AND no=? ORDER BY id LIMIT 1", SORTER_CONTRACT_NO);
        if (contractId != null) {
            db.update("UPDATE yc_rent_contract SET customer_id=?, nature='有形动产经营租赁', status='生效',"
                    + " term_months=36, month_rent=?, deposit=0.00, end_transfer_price=?,"
                    + " target_irr=0.34740000, lease_annual_rate=20.00, interest_mode='d',"
                    + " equipment_total=?, boq_discount_amount=0.00, final_deal_price=?,"
                    + " sign_date='2026-10-01', start_date='2026-10-01', first_pay_date='2026-11-15', pay_day_of_month=15,"
                    + " invoice_tax_rate=0.030000, invoice_deadline_days=10, overdue_daily_rate=0.000500,"
                    + " remark=? WHERE id=?",
                    customerId, monthRent, residual, evalPrice, evalPrice, remark, contractId);
        } else {
            contractId = insertAndReturnId(db,
                    "INSERT INTO yc_rent_contract(no,customer_id,nature,status,term_months,month_rent,deposit,end_transfer_price,"
                            + "target_irr,lease_annual_rate,interest_mode,tax_rate,equipment_total,boq_discount_amount,final_deal_price,"
                            + "sign_date,start_date,first_pay_date,pay_day_of_month,invoice_tax_rate,invoice_deadline_days,overdue_daily_rate,remark,is_deleted)"
                            + " VALUES(?,?,'有形动产经营租赁','生效',36,?,0.00,?,0.34740000,20.00,'d',0.130000,?,0.00,?,"
                            + "'2026-10-01','2026-10-01','2026-11-15',15,0.030000,10,0.000500,?,0)",
                    SORTER_CONTRACT_NO, customerId, monthRent, residual, evalPrice, evalPrice, remark);
        }

        // 建档或校准播种墙单机资产（铭牌 YS-BZ-20260001，实采 222,662.47 / 评估原值 258,597.33）
        Long assetId = querySingleId(db, "SELECT id FROM yc_rent_asset WHERE is_deleted=0 AND (serial_no=? OR contract_id=?) ORDER BY id LIMIT 1",
                SORTER_SERIAL_NO, contractId);
        if (assetId != null) {
            db.update("UPDATE yc_rent_asset SET category='播种墙', asset_mode='单机设备',"
                    + " model='112格口4层7列立体智能播种墙（3入口·3提升机·8水平小车）',"
                    + " market_price=?, purchase_price=?, deal_price_override=?, supplier_id=COALESCE(?, supplier_id),"
                    + " status='在租', current_holder_customer_id=?, contract_id=?, contract_no=?,"
                    + " warranty_years=1, warranty_start_date='2026-10-01', warranty_end_date='2027-09-30',"
                    + " warehouse_zone='茶塘园区', delivery_address='广州市花都区炭步镇茶塘园区'"
                    + " WHERE id=?",
                    evalPrice, purchasePrice, evalPrice, supplierId, customerId, contractId, SORTER_CONTRACT_NO, assetId);
        } else {
            assetId = insertAndReturnId(db,
                    "INSERT INTO yc_rent_asset(serial_no,contract_no,category,asset_mode,model,market_price,purchase_price,deal_price_override,"
                            + "supplier_id,status,current_holder_customer_id,contract_id,warranty_years,warranty_start_date,warranty_end_date,"
                            + "warehouse_zone,delivery_address,remark,is_deleted)"
                            + " VALUES(?,?,'播种墙','单机设备','112格口4层7列立体智能播种墙（3入口·3提升机·8水平小车）',?,?,?,?,'在租',?,?,1,'2026-10-01','2027-09-30',"
                            + "'茶塘园区','广州市花都区炭步镇茶塘园区','深圳市蚂蚁动力供货·实际采购单价222,662.47元/台·原厂免费质保1年',0)",
                    SORTER_SERIAL_NO, SORTER_CONTRACT_NO, evalPrice, purchasePrice, evalPrice, supplierId, customerId, contractId);
            insertDeployEvents(db, assetId, contractId, "2026-09-07", "2026-09-28", "2026-10-01", "112格口立体智能播种墙（蚂蚁动力）");
        }

        // 合同-资产挂载
        Long caId = querySingleId(db, "SELECT id FROM yc_rent_contract_asset WHERE is_deleted=0 AND contract_id=? AND asset_id=? LIMIT 1", contractId, assetId);
        if (caId != null) {
            db.update("UPDATE yc_rent_contract_asset SET alloc_rent=? WHERE id=?", monthRent, caId);
        } else {
            db.update("INSERT INTO yc_rent_contract_asset(contract_id,asset_id,alloc_rent,is_deleted) VALUES(?,?,?,0)",
                    contractId, assetId, monthRent);
        }

        // 附件一《租赁物清单》BOQ
        Integer boqCnt = db.queryForObject("SELECT COUNT(*) FROM yc_rent_contract_boq WHERE is_deleted=0 AND contract_id=?", Integer.class, contractId);
        if (boqCnt == null || boqCnt == 0) {
            db.update("INSERT INTO yc_rent_contract_boq(contract_id,seq,name,model,spec,unit,qty,unit_price,amount,amount_manual,asset_category,item_kind,generated_count,remark,is_deleted)"
                    + " VALUES(?,1,'112格口4层7列立体智能播种墙','立体智能播种墙','3入口、3提升机、8水平小车（含全套配套）','台',1.0000,?,?,0,'播种墙','实物配件',1,'铭牌号 YS-BZ-20260001；评估原值258,597.33元',0)",
                    contractId, evalPrice, evalPrice);
        }

        // 36 期模式 D 租金计划 + 生成已到期 P01(2026-11-15) & P02(2026-12-15) 收租单
        rebuildModeDScheduleAndSyncDueBills(db, contractId, SORTER_CONTRACT_NO, evalPrice, residual, monthRent, 36,
                LocalDate.of(2026, 11, 15), 15);

        // 优先保留并关联已有的蚂蚁动力采购合同；若尚未在采购合同表建档，则按 222,662.47 元建档并关联
        Long pcId = supplierId == null ? null : querySingleId(db,
                "SELECT id FROM yc_rent_purchase_contract WHERE is_deleted=0 AND status<>'作废' AND supplier_id=? ORDER BY id LIMIT 1",
                supplierId);
        if (pcId != null) {
            db.update("UPDATE yc_rent_purchase_contract SET rent_contract_id=COALESCE(rent_contract_id, ?) WHERE id=?", contractId, pcId);
        } else if (supplierId != null) {
            String pcNo = "PC-MYDL-20260907-01";
            pcId = insertAndReturnId(db,
                    "INSERT INTO yc_rent_purchase_contract(contract_no,supplier_id,rent_contract_id,total_amount,detail_subtotal,discount_amount,"
                            + "tax_rate,signed_date,warranty_years,delivery_address,acceptance_date,status,remark,create_by_name,is_deleted)"
                            + " VALUES(?,?,?,?,?,0.00,0.1300,'2026-09-07',1,'广州市花都区炭步镇茶塘园区','2026-09-28','执行中',"
                            + "'112格口4层7列立体智能播种墙采购合同（实际采购单价222,662.47元/台，原厂免费质保1年）','系统',0)",
                    pcNo, supplierId, contractId, purchasePrice, purchasePrice);
            db.update("INSERT INTO yc_rent_purchase_contract_term(pc_id,sort_no,stage_name,ratio,amount,condition_text)"
                    + " VALUES(?,1,'设备采购全款',1.0000,?,'按蚂蚁动力实际采购合同约定付款节点结算')",
                    pcId, purchasePrice);
        }

        // 播种墙项目中心记录
        String prjNo = "PRJ-" + SORTER_CONTRACT_NO;
        Long prjId = querySingleId(db, "SELECT id FROM yc_rent_project WHERE is_deleted=0 AND (rent_contract_id=? OR project_no=?) ORDER BY id LIMIT 1",
                contractId, prjNo);
        if (prjId != null) {
            db.update("UPDATE yc_rent_project SET customer_id=?, supplier_id=COALESCE(?,supplier_id), rent_contract_id=?,"
                    + " purchase_contract_id=COALESCE(?,purchase_contract_id), primary_asset_id=?, stage='收租运营',"
                    + " warehouse_zone='茶塘园区', delivery_address='广州市花都区炭步镇茶塘园区', warranty_years=1, warranty_end_date='2027-09-30',"
                    + " quote_principal=?, quote_annual_rate=0.2000, quote_term_months=36, quote_month_rent=?, quote_buyout_price=? WHERE id=?",
                    customerId, supplierId, contractId, pcId, assetId, evalPrice, monthRent, residual, prjId);
        } else {
            insertAndReturnId(db,
                    "INSERT INTO yc_rent_project(project_no,name,asset_mode,customer_id,supplier_id,rent_contract_id,purchase_contract_id,primary_asset_id,"
                            + "stage,warehouse_zone,delivery_address,acceptance_date,warranty_years,warranty_end_date,"
                            + "quote_principal,quote_annual_rate,quote_term_months,quote_month_rent,quote_buyout_price,create_by_name,is_deleted)"
                            + " VALUES(?,'云山快仓·茶塘园区112格口立体智能播种墙项目','单机设备',?,?,?,?,?,'收租运营','茶塘园区',"
                            + "'广州市花都区炭步镇茶塘园区','2026-09-28',1,'2027-09-30',?,0.2000,36,?,?,'系统',0)",
                    prjNo, customerId, supplierId, contractId, pcId, assetId, evalPrice, monthRent, residual);
        }

        return contractId;
    }

    /** 按模式 D 重建 N 期租金计划，并将已到期（<= 2026-12-23）的未收收租单同步对齐至正式合同月租。 */
    private void rebuildModeDScheduleAndSyncDueBills(
            JdbcTemplate db, Long contractId, String contractNo,
            BigDecimal evalPrice, BigDecimal residual, BigDecimal monthRent,
            int periods, LocalDate firstPayDate, int payDay) {

        // 1. 查询已有未删正常收租单，按期次映射（已到期且未收款的同步更新金额）
        Map<Integer, Long> billByPeriod = new HashMap<>();
        List<Map<String, Object>> existingBills = db.queryForList(
                "SELECT id, period_no, received_amount FROM yc_rent_rent_bill WHERE is_deleted=0 AND contract_id=? AND bill_kind='正常'",
                contractId);
        for (Map<String, Object> row : existingBills) {
            int p = ((Number) row.get("period_no")).intValue();
            long bid = ((Number) row.get("id")).longValue();
            BigDecimal received = row.get("received_amount") == null ? BigDecimal.ZERO : new BigDecimal(row.get("received_amount").toString());
            billByPeriod.put(p, bid);
            if (received.signum() == 0) {
                db.update("UPDATE yc_rent_rent_bill SET amount=? WHERE id=?", monthRent, bid);
            }
        }

        // 2. 重建租金计划（模式 D：摊还本金基数 = 评估原值 - 5% 残值）
        db.update("DELETE FROM yc_rent_rent_schedule WHERE contract_id=?", contractId);
        BigDecimal balance = evalPrice.subtract(residual).setScale(2, RoundingMode.HALF_UP);
        BigDecimal monthlyRate = new BigDecimal("0.20").divide(BigDecimal.valueOf(12), 10, RoundingMode.HALF_UP);
        LocalDate dueHorizon = LocalDate.of(2026, 12, 23);

        for (int p = 1; p <= periods; p++) {
            LocalDate baseDate = firstPayDate.plusMonths(p - 1L);
            LocalDate dueDate = baseDate.withDayOfMonth(Math.min(payDay, baseDate.lengthOfMonth()));
            BigDecimal opening = balance;
            BigDecimal interest;
            BigDecimal principal;
            if (p == periods) {
                principal = balance;
                interest = monthRent.subtract(principal).setScale(2, RoundingMode.HALF_UP);
                balance = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
            } else {
                interest = opening.multiply(monthlyRate).setScale(2, RoundingMode.HALF_UP);
                principal = monthRent.subtract(interest).setScale(2, RoundingMode.HALF_UP);
                balance = opening.subtract(principal).max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
            }

            Long billId = billByPeriod.get(p);
            if (billId == null && !dueDate.isAfter(dueHorizon)) {
                String billNo = "RB-" + contractNo + "-P" + String.format("%02d", p);
                Long dupBill = querySingleId(db, "SELECT id FROM yc_rent_rent_bill WHERE bill_no=? LIMIT 1", billNo);
                if (dupBill != null) {
                    billNo = billNo + "-" + contractId;
                }
                billId = insertAndReturnId(db,
                        "INSERT INTO yc_rent_rent_bill(bill_no,contract_id,period_no,due_date,amount,received_amount,status,bill_kind,"
                                + "invoice_status,invoice_tax_rate,remark,is_deleted)"
                                + " VALUES(?,?,?,?,?,0.00,'逾期','正常','未开票',0.030000,'正式履约合同自动生成',0)",
                        billNo, contractId, p, Date.valueOf(dueDate), monthRent);
                billByPeriod.put(p, billId);
            }

            String planStatus = billId != null ? "已生成单" : "未到期";
            db.update("INSERT INTO yc_rent_rent_schedule(contract_id,period_no,due_date,amount,opening_principal,interest_amount,principal_amount,closing_principal,rent_bill_id,plan_status,is_deleted)"
                    + " VALUES(?,?,?,?,?,?,?,?,?,?,0)",
                    contractId, p, Date.valueOf(dueDate), monthRent, opening, interest, principal, balance, billId, planStatus);
        }
    }

    private void insertDeployEvents(JdbcTemplate db, Long assetId, Long contractId,
                                    String buyDate, String deployDate, String rentDate, String label) {
        Integer cnt = db.queryForObject("SELECT COUNT(*) FROM yc_rent_asset_event WHERE is_deleted=0 AND asset_id=?", Integer.class, assetId);
        if (cnt != null && cnt > 0) {
            return;
        }
        db.update("INSERT INTO yc_rent_asset_event(asset_id,event_type,ref_doc_type,ref_doc_id,biz_time,remark,is_deleted) VALUES(?,'采购','contract',?,?,?,0)",
                assetId, contractId, buyDate + " 10:00:00", label + " 采购建档");
        db.update("INSERT INTO yc_rent_asset_event(asset_id,event_type,ref_doc_type,ref_doc_id,biz_time,remark,is_deleted) VALUES(?,'投放','contract',?,?,?,0)",
                assetId, contractId, deployDate + " 14:00:00", label + " 茶塘园区交付验收合格");
        db.update("INSERT INTO yc_rent_asset_event(asset_id,event_type,ref_doc_type,ref_doc_id,biz_time,remark,is_deleted) VALUES(?,'在租','contract',?,?,?,0)",
                assetId, contractId, rentDate + " 09:00:00", "云山快仓正式起租");
    }

    // ============ 通用 SQL 工具 ============

    private static Set<Long> ids(JdbcTemplate db, String sql) {
        return db.query(sql, (rs, row) -> {
            long id = rs.getLong(1);
            return rs.wasNull() ? null : id;
        }).stream().filter(Objects::nonNull).collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private static Long querySingleId(JdbcTemplate db, String sql, Object... args) {
        List<Long> list = db.query(sql, (rs, row) -> {
            long id = rs.getLong(1);
            return rs.wasNull() ? null : id;
        }, args);
        return list.isEmpty() ? null : list.get(0);
    }

    private static Long insertAndReturnId(JdbcTemplate db, String sql, Object... args) {
        KeyHolder kh = new GeneratedKeyHolder();
        db.update(con -> {
            PreparedStatement ps = con.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            return ps;
        }, kh);
        Number key = kh.getKey();
        if (key == null) {
            throw new IllegalStateException("Insert did not return generated key: " + sql);
        }
        return key.longValue();
    }

    private static String in(Set<Long> ids) {
        return ids.isEmpty() ? "(SELECT 1 WHERE 1=0)" : ids.stream().map(String::valueOf).collect(Collectors.joining(",", "(", ")"));
    }

    private static void soft(JdbcTemplate db, String table, String where) {
        db.update("UPDATE yc_rent_" + table + " SET is_deleted=1 WHERE is_deleted=0 AND (" + where + ")");
    }
}
