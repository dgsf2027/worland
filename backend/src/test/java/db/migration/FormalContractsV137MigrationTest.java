package db.migration;

import org.flywaydb.core.api.migration.Context;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.sql.Connection;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FormalContractsV137MigrationTest {

    JdbcDataSource ds;
    JdbcTemplate db;

    @BeforeEach
    void setupSchemaAndProductionSnapshot() {
        ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:v137_" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        db = new JdbcTemplate(ds);

        db.execute("CREATE TABLE yc_rent_customer(id bigint AUTO_INCREMENT PRIMARY KEY, name varchar(128), is_deleted int DEFAULT 0)");
        db.execute("CREATE TABLE yc_rent_supplier(id bigint AUTO_INCREMENT PRIMARY KEY, name varchar(128), is_deleted int DEFAULT 0)");
        db.execute("CREATE TABLE yc_rent_supplier_inspection(id bigint AUTO_INCREMENT PRIMARY KEY, company_name varchar(128), is_deleted int DEFAULT 0)");
        db.execute("CREATE TABLE yc_rent_contract(id bigint AUTO_INCREMENT PRIMARY KEY, no varchar(64), customer_id bigint, nature varchar(32), status varchar(16),"
                + " term_months int, month_rent decimal(18,2), deposit decimal(18,2), end_transfer_price decimal(18,2),"
                + " target_irr decimal(18,8), lease_annual_rate decimal(10,2), interest_mode varchar(8), tax_rate decimal(10,6),"
                + " equipment_total decimal(18,2), boq_discount_amount decimal(18,2), final_deal_price decimal(18,2),"
                + " sign_date date, start_date date, first_pay_date date, pay_day_of_month int,"
                + " invoice_tax_rate decimal(10,6), invoice_deadline_days int, overdue_daily_rate decimal(10,6), remark varchar(500), is_deleted int DEFAULT 0)");
        db.execute("CREATE TABLE yc_rent_asset(id bigint AUTO_INCREMENT PRIMARY KEY, serial_no varchar(64), contract_no varchar(64), category varchar(32),"
                + " asset_mode varchar(16), model varchar(128), market_price decimal(18,2), purchase_price decimal(18,2), deal_price_override decimal(18,2),"
                + " supplier_id bigint, status varchar(16), current_holder_customer_id bigint, contract_id bigint,"
                + " warranty_years int, warranty_start_date date, warranty_end_date date, pallet_slots int, warehouse_zone varchar(128), delivery_address varchar(255),"
                + " remark varchar(255), is_deleted int DEFAULT 0)");
        db.execute("CREATE TABLE yc_rent_contract_asset(id bigint AUTO_INCREMENT PRIMARY KEY, contract_id bigint, asset_id bigint, alloc_rent decimal(18,2), is_deleted int DEFAULT 0)");
        db.execute("CREATE TABLE yc_rent_contract_boq(id bigint AUTO_INCREMENT PRIMARY KEY, contract_id bigint, seq int, name varchar(128), model varchar(128), spec varchar(255),"
                + " unit varchar(16), qty decimal(18,4), unit_price decimal(18,2), amount decimal(18,2), amount_manual int DEFAULT 0,"
                + " asset_category varchar(16), item_kind varchar(32), generated_count int DEFAULT 0, remark varchar(500), is_deleted int DEFAULT 0)");
        db.execute("CREATE TABLE yc_rent_contract_change(id bigint AUTO_INCREMENT PRIMARY KEY, contract_id bigint, is_deleted int DEFAULT 0)");
        db.execute("CREATE TABLE yc_rent_deposit_ledger(id bigint AUTO_INCREMENT PRIMARY KEY, contract_id bigint, is_deleted int DEFAULT 0)");
        db.execute("CREATE TABLE yc_rent_repossess_order(id bigint AUTO_INCREMENT PRIMARY KEY, contract_id bigint, is_deleted int DEFAULT 0)");
        db.execute("CREATE TABLE yc_rent_rent_schedule(id bigint AUTO_INCREMENT PRIMARY KEY, contract_id bigint, period_no int, due_date date, amount decimal(18,2),"
                + " opening_principal decimal(18,2), interest_amount decimal(18,2), principal_amount decimal(18,2), closing_principal decimal(18,2),"
                + " rent_bill_id bigint, plan_status varchar(16), is_deleted int DEFAULT 0)");
        db.execute("CREATE TABLE yc_rent_rent_bill(id bigint AUTO_INCREMENT PRIMARY KEY, bill_no varchar(64), contract_id bigint, period_no int, due_date date,"
                + " amount decimal(18,2), received_amount decimal(18,2) DEFAULT 0, status varchar(16), bill_kind varchar(16),"
                + " invoice_status varchar(16), invoice_tax_rate decimal(10,6), remark varchar(255), is_deleted int DEFAULT 0)");
        db.execute("CREATE TABLE yc_rent_overdue_case(id bigint AUTO_INCREMENT PRIMARY KEY, contract_id bigint, rent_bill_id bigint, is_deleted int DEFAULT 0)");
        db.execute("CREATE TABLE yc_rent_purchase_contract(id bigint AUTO_INCREMENT PRIMARY KEY, contract_no varchar(64), supplier_id bigint, rent_contract_id bigint,"
                + " total_amount decimal(14,2), detail_subtotal decimal(14,2), discount_amount decimal(14,2), tax_rate decimal(6,4), signed_date date,"
                + " warranty_years int, delivery_address varchar(255), acceptance_date date, status varchar(16), remark varchar(500), create_by_name varchar(64), is_deleted int DEFAULT 0)");
        db.execute("CREATE TABLE yc_rent_purchase_contract_term(id bigint AUTO_INCREMENT PRIMARY KEY, pc_id bigint, sort_no int, stage_name varchar(32),"
                + " ratio decimal(6,4), amount decimal(14,2), condition_text varchar(200))");
        db.execute("CREATE TABLE yc_rent_supplier_payment(id bigint AUTO_INCREMENT PRIMARY KEY, pc_id bigint, status varchar(8), voucher_id bigint)");
        db.execute("CREATE TABLE yc_rent_supplier_payment_alloc(id bigint AUTO_INCREMENT PRIMARY KEY, payment_id bigint)");
        db.execute("CREATE TABLE yc_rent_purchase_invoice(id bigint AUTO_INCREMENT PRIMARY KEY, pc_id bigint, status varchar(8))");
        db.execute("CREATE TABLE yc_rent_project(id bigint AUTO_INCREMENT PRIMARY KEY, project_no varchar(64), name varchar(128), asset_mode varchar(16),"
                + " customer_id bigint, supplier_id bigint, rent_contract_id bigint, purchase_contract_id bigint, primary_asset_id bigint, stage varchar(24),"
                + " pallet_slots int, warehouse_zone varchar(128), delivery_address varchar(255), acceptance_date date, warranty_years int, warranty_end_date date,"
                + " quote_principal decimal(14,2), quote_annual_rate decimal(8,4), quote_term_months int, quote_month_rent decimal(14,2), quote_buyout_price decimal(14,2),"
                + " create_by_name varchar(64), is_deleted int DEFAULT 0)");
        db.execute("CREATE TABLE yc_rent_bank_statement(id bigint AUTO_INCREMENT PRIMARY KEY, counterparty_name varchar(128), memo varchar(255), bank_serial varchar(64), match_type varchar(32), matched_biz_id bigint, is_deleted int DEFAULT 0)");
        db.execute("CREATE TABLE yc_rent_voucher(id bigint AUTO_INCREMENT PRIMARY KEY, source_doc_type varchar(32), source_doc_id bigint, summary varchar(255), is_deleted int DEFAULT 0)");
        db.execute("CREATE TABLE yc_rent_voucher_line(id bigint AUTO_INCREMENT PRIMARY KEY, voucher_id bigint, is_deleted int DEFAULT 0)");
        db.execute("CREATE TABLE yc_rent_ledger_book(id bigint AUTO_INCREMENT PRIMARY KEY, voucher_id bigint)");
        db.execute("CREATE TABLE yc_rent_asset_depreciation_line(id bigint AUTO_INCREMENT PRIMARY KEY, asset_id bigint, voucher_id bigint, is_deleted int DEFAULT 0)");
        db.execute("CREATE TABLE yc_rent_asset_event(id bigint AUTO_INCREMENT PRIMARY KEY, asset_id bigint, event_type varchar(16), ref_doc_type varchar(32), ref_doc_id bigint, biz_time varchar(32), remark varchar(255), is_deleted int DEFAULT 0)");
        db.execute("CREATE TABLE yc_rent_asset_bom(id bigint AUTO_INCREMENT PRIMARY KEY, asset_id bigint, is_deleted int DEFAULT 0)");
        db.execute("CREATE TABLE yc_rent_task(id bigint AUTO_INCREMENT PRIMARY KEY, title varchar(255), biz_type varchar(32), biz_id bigint, is_deleted int DEFAULT 0)");
        db.execute("CREATE TABLE yc_rent_audit_log(id bigint AUTO_INCREMENT PRIMARY KEY, action varchar(64), target_type varchar(32), target_id bigint, result varchar(16), operator_name varchar(64), operator_role varchar(32), detail varchar(500))");

        // 模拟线上真实快照
        db.update("INSERT INTO yc_rent_customer(id,name) VALUES(7,'广东云山供应链科技有限公司'),(16,'【自测演练】星海云仓科技有限公司')");
        db.update("INSERT INTO yc_rent_supplier(id,name) VALUES(6,'广州金铁牛货架有限公司'),(7,'深圳市蚂蚁动力技术有限公司'),(12,'【自测演练】宏达货架测试厂')");
        db.update("INSERT INTO yc_rent_supplier_inspection(id,company_name) VALUES(2,'深圳市蚂蚁动力技术有限公司'),(8,'广州金铁牛货架有限公司'),(11,'【自测演练】宏达货架测试厂')");

        // 线上原有货架合同（旧口径：7,418.29 / 1元留购）+ 自测演练合同
        db.update("INSERT INTO yc_rent_contract(id,no,customer_id,nature,status,term_months,month_rent,deposit,end_transfer_price,equipment_total,final_deal_price,start_date) VALUES"
                + "(6,'YAOSHI-货架租赁-2026001',7,'设备融资租赁','生效',60,7418.29,0,1.00,280000,280000,'2026-10-15'),"
                + "(7,'CT-DEMO-B1-20261128',16,'设备融资租赁','生效',12,10000.00,0,1.00,100000,100000,'2026-10-01')");
        db.update("INSERT INTO yc_rent_asset(id,serial_no,category,asset_mode,model,market_price,purchase_price,supplier_id,status,current_holder_customer_id,contract_id) VALUES"
                + "(10,'AS20261126001','货架','工程套装','9600H重型货架',284838.00,280000.00,6,'在租',7,6),"
                + "(11,'AS20261128001','货架','工程套装','【自测演练】货架套件',100000.00,100000.00,12,'在租',16,7)");
        db.update("INSERT INTO yc_rent_contract_asset(id,contract_id,asset_id,alloc_rent) VALUES(1,6,10,7418.29),(2,7,11,10000.00)");
        db.update("INSERT INTO yc_rent_purchase_contract(id,contract_no,supplier_id,rent_contract_id,total_amount,status) VALUES"
                + "(2,'GZJTN20260820LGY01',6,6,280000.00,'执行中'),"
                + "(3,'PC-DEMO-B1-20261128',12,7,100000.00,'执行中')");
        db.update("INSERT INTO yc_rent_purchase_contract_term(id,pc_id,sort_no,stage_name,ratio,amount) VALUES(1,2,1,'一期40%',0.40,112000),(2,3,1,'演练首付',0.40,40000)");
        db.update("INSERT INTO yc_rent_supplier_payment(id,pc_id,status,voucher_id) VALUES(1,3,'有效',501)");
        db.update("INSERT INTO yc_rent_purchase_invoice(id,pc_id,status) VALUES(1,3,'有效')");
        db.update("INSERT INTO yc_rent_project(id,project_no,name,asset_mode,customer_id,supplier_id,rent_contract_id,purchase_contract_id,primary_asset_id,stage) VALUES"
                + "(1,'PRJ-YAOSHI-货架租赁-2026001','云山快仓·茶塘B区2279货位重型货架项目','工程套装',7,6,6,2,10,'收租运营'),"
                + "(2,'PRJ-CT-DEMO-B1-20261128','【自测演练】星海云仓','工程套装',16,12,7,3,11,'收租运营')");
        db.update("INSERT INTO yc_rent_rent_bill(id,bill_no,contract_id,period_no,due_date,amount,received_amount,status,bill_kind,invoice_status) VALUES"
                + "(16,'RB-YAOSHI-货架租赁-2026001-P01',6,1,'2026-11-15',7418.29,0,'逾期','正常','未开票'),"
                + "(21,'RB-YAOSHI-货架租赁-2026001-P02',6,2,'2026-12-15',7418.29,0,'逾期','正常','未开票'),"
                + "(18,'RB-CT-DEMO-B1-20261128-P01',7,1,'2026-10-01',10000,10000,'已核销','正常','已开票')");
        db.update("INSERT INTO yc_rent_bank_statement(id,counterparty_name,memo,bank_serial,match_type,matched_biz_id) VALUES(1,'【自测演练】星海云仓科技有限公司','DEMO收租','DEMO-01','RENT_BILL',18)");
        db.update("INSERT INTO yc_rent_voucher(id,source_doc_type,source_doc_id,summary) VALUES(501,'supplier_payment',1,'【自测演练】付款'),(502,'rent_bill',18,'【自测演练】收租'),(503,'expense',1,'真实关联公司代理记账费')");
        db.update("INSERT INTO yc_rent_voucher_line(id,voucher_id) VALUES(1,501),(2,502),(3,503)");
        db.update("INSERT INTO yc_rent_ledger_book(id,voucher_id) VALUES(1,501),(2,502),(3,503)");
    }

    private void runMigration() throws Exception {
        try (Connection conn = ds.getConnection()) {
            Context ctx = mock(Context.class);
            when(ctx.getConnection()).thenReturn(conn);
            new V137__clean_demo_and_sync_formal_contracts().migrate(ctx);
        }
    }

    @Test
    void cleansAllDemoDataPreservesRealSuppliersAndRunsThroughBothFormalContractsIdempotently() throws Exception {
        runMigration();
        // 验证二次执行完全幂等
        runMigration();

        // 1. 自测演练数据清零
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM yc_rent_customer WHERE is_deleted=0 AND name LIKE '%【自测演练】%'", Integer.class));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM yc_rent_supplier WHERE is_deleted=0 AND name LIKE '%【自测演练】%'", Integer.class));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM yc_rent_contract WHERE is_deleted=0 AND UPPER(no) LIKE '%DEMO%'", Integer.class));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM yc_rent_purchase_contract WHERE is_deleted=0 AND UPPER(contract_no) LIKE '%DEMO%'", Integer.class));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM yc_rent_project WHERE is_deleted=0 AND name LIKE '%【自测演练】%'", Integer.class));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM yc_rent_asset WHERE is_deleted=0 AND model LIKE '%【自测演练】%'", Integer.class));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM yc_rent_bank_statement WHERE is_deleted=0", Integer.class));
        assertEquals("撤销", db.queryForObject("SELECT status FROM yc_rent_supplier_payment WHERE id=1", String.class));
        assertEquals("作废", db.queryForObject("SELECT status FROM yc_rent_purchase_invoice WHERE id=1", String.class));

        // 真实运营费用凭证和真实考察单完好保留
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM yc_rent_voucher WHERE is_deleted=0 AND id=503", Integer.class));
        assertEquals(2, db.queryForObject("SELECT COUNT(*) FROM yc_rent_supplier_inspection WHERE is_deleted=0", Integer.class));

        // 2. 金铁牛采购合同完整保留，蚂蚁动力采购合同按 222,662.47 建档并关联
        assertEquals(2, db.queryForObject("SELECT COUNT(*) FROM yc_rent_purchase_contract WHERE is_deleted=0", Integer.class));
        assertEquals(0, new BigDecimal("280000.00").compareTo(
                db.queryForObject("SELECT total_amount FROM yc_rent_purchase_contract WHERE id=2 AND is_deleted=0", BigDecimal.class)));
        assertEquals(0, new BigDecimal("222662.47").compareTo(
                db.queryForObject("SELECT total_amount FROM yc_rent_purchase_contract WHERE supplier_id=7 AND is_deleted=0", BigDecimal.class)));

        // 3. 货架正式合同（id=6）精确校准
        assertEquals(0, new BigDecimal("7184.95").compareTo(
                db.queryForObject("SELECT month_rent FROM yc_rent_contract WHERE id=6", BigDecimal.class)));
        assertEquals(0, new BigDecimal("14000.00").compareTo(
                db.queryForObject("SELECT end_transfer_price FROM yc_rent_contract WHERE id=6", BigDecimal.class)));
        assertEquals("有形动产经营租赁", db.queryForObject("SELECT nature FROM yc_rent_contract WHERE id=6", String.class));
        assertEquals("YS-HJ-20260001", db.queryForObject("SELECT serial_no FROM yc_rent_asset WHERE id=10", String.class));
        assertEquals(60, db.queryForObject("SELECT COUNT(*) FROM yc_rent_rent_schedule WHERE contract_id=6", Integer.class));
        assertEquals(0, new BigDecimal("431097.00").compareTo(
                db.queryForObject("SELECT SUM(amount) FROM yc_rent_rent_schedule WHERE contract_id=6", BigDecimal.class)));
        assertEquals(0, BigDecimal.ZERO.compareTo(
                db.queryForObject("SELECT closing_principal FROM yc_rent_rent_schedule WHERE contract_id=6 AND period_no=60", BigDecimal.class)));
        // 货架 P01/P02 未收账单已更新为 7,184.95
        assertEquals(0, new BigDecimal("14369.90").compareTo(
                db.queryForObject("SELECT SUM(amount) FROM yc_rent_rent_bill WHERE is_deleted=0 AND contract_id=6", BigDecimal.class)));

        // 4. 播种墙正式合同全链路建档与勾稽
        Long sorterContractId = db.queryForObject("SELECT id FROM yc_rent_contract WHERE is_deleted=0 AND no='YAOSHI-播种墙租赁-2026001'", Long.class);
        assertNotNull(sorterContractId);
        assertEquals(0, new BigDecimal("9251.23").compareTo(
                db.queryForObject("SELECT month_rent FROM yc_rent_contract WHERE id=?", BigDecimal.class, sorterContractId)));
        assertEquals(0, new BigDecimal("12929.87").compareTo(
                db.queryForObject("SELECT end_transfer_price FROM yc_rent_contract WHERE id=?", BigDecimal.class, sorterContractId)));
        assertEquals(36, db.queryForObject("SELECT COUNT(*) FROM yc_rent_rent_schedule WHERE contract_id=?", Integer.class, sorterContractId));
        assertEquals(0, new BigDecimal("333044.28").compareTo(
                db.queryForObject("SELECT SUM(amount) FROM yc_rent_rent_schedule WHERE contract_id=?", BigDecimal.class, sorterContractId)));
        assertEquals(0, BigDecimal.ZERO.compareTo(
                db.queryForObject("SELECT closing_principal FROM yc_rent_rent_schedule WHERE contract_id=? AND period_no=36", BigDecimal.class, sorterContractId)));
        // 播种墙已到期 P01/P02 收租单已自动生成（2 × 9,251.23 = 18,502.46）
        assertEquals(2, db.queryForObject("SELECT COUNT(*) FROM yc_rent_rent_bill WHERE is_deleted=0 AND contract_id=?", Integer.class, sorterContractId));
        assertEquals(0, new BigDecimal("18502.46").compareTo(
                db.queryForObject("SELECT SUM(amount) FROM yc_rent_rent_bill WHERE is_deleted=0 AND contract_id=?", BigDecimal.class, sorterContractId)));
        // 播种墙资产：实采 222,662.47 / 评估 258,597.33 / 1 年质保 / 有投放事件
        assertEquals(0, new BigDecimal("222662.47").compareTo(
                db.queryForObject("SELECT purchase_price FROM yc_rent_asset WHERE serial_no='YS-BZ-20260001' AND is_deleted=0", BigDecimal.class)));
        assertEquals(0, new BigDecimal("258597.33").compareTo(
                db.queryForObject("SELECT market_price FROM yc_rent_asset WHERE serial_no='YS-BZ-20260001' AND is_deleted=0", BigDecimal.class)));
        assertEquals(3, db.queryForObject("SELECT COUNT(*) FROM yc_rent_asset_event WHERE asset_id=(SELECT id FROM yc_rent_asset WHERE serial_no='YS-BZ-20260001')", Integer.class));
        // 项目中心恰好 2 个真实项目
        assertEquals(2, db.queryForObject("SELECT COUNT(*) FROM yc_rent_project WHERE is_deleted=0", Integer.class));
    }
}
