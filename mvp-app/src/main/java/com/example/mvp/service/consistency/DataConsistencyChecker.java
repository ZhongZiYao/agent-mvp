package com.example.mvp.service.consistency;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/**
 * ★ 站 62：<b>启动时的数据一致性自检</b>。
 *
 * <h3>为什么要有它</h3>
 * <p>站 62 给申请类表加了外键（订单没了 ⇒ 申请连带删），<b>结构上</b>不再可能产生悬挂行。
 * 但「结构保证」只对<b>走这条路的写入</b>有效 —— 手工改库、导数据、关掉约束，
 * 都能绕过它 ⇒ 所以还要一道<b>读侧</b>的自检：<b>启动时数一遍</b>，有问题就打出来。</p>
 *
 * <p>★ 同一思路见站 61：「跑的是哪个模型」必须<b>启动即知</b>，
 * 「数据是否自洽」同理 —— 不该靠人记得去查。</p>
 *
 * <h3>只报不拦</h3>
 * <p>数据脏是<b>运维问题</b>，不该拖挂应用启动 ⇒ 打 ERROR 行 + 计数，不抛异常。</p>
 *
 * <h3>★ 某一项检查跑不了 ≠ 自检通过</h3>
 * <p>第一版把三项检查塞进一个 try：任何一项 SQL 失败（比如某个表还没建），
 * 整个自检就「跑不动」，只剩一行 WARN —— <b>看起来像没发现问题，其实是没查</b>。
 * 这正是本项目反复记的那类洞（"能力只接在了被测试的那条路上"的反面：
 * <b>查不出来不等于没有</b>）。</p>
 * <p>现在改成<b>逐项独立</b>：一项失败只记该项失败，其余照查；
 * 只要有<b>任何一项没跑成</b>，结论就不是「通过」——
 * 没查过的东西不能算干净。</p>
 */
@Component
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class DataConsistencyChecker implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DataConsistencyChecker.class);

    /**
     * 三类检查的 SQL。
     *
     * <p>★ <b>包级可见</b>：单测要断言<b>覆盖面</b>（每张申请类表都被查到了）——
     * 只断言「跑起来不报错」的测试，拦不住「少查了一张表」。</p>
     */
    static final String[] CHECKS = {
            // ① 孤儿行：申请/轨迹挂在不存在的订单上（外键在就不该有 ⇒ 有就是被绕过了）
            "SELECT (SELECT count(*) FROM cs_refund r LEFT JOIN cs_order o ON o.order_no = r.order_no "
                    + "WHERE o.order_no IS NULL)"
                    + " + (SELECT count(*) FROM cs_after_sale_request a LEFT JOIN cs_order o "
                    + "ON o.order_no = a.order_no WHERE o.order_no IS NULL)"
                    + " + (SELECT count(*) FROM cs_invoice_request i LEFT JOIN cs_order o "
                    + "ON o.order_no = i.order_no WHERE o.order_no IS NULL)"
                    + " + (SELECT count(*) FROM cs_logistics_trace t LEFT JOIN cs_order o "
                    + "ON o.order_no = t.order_no WHERE o.order_no IS NULL)",
            // ② 人工决定态却没有审批位（决定不可追溯）
            "SELECT (SELECT count(*) FROM cs_refund WHERE status IN ('APPROVED','REJECTED') "
                    + "AND (approver IS NULL OR approve_time IS NULL))"
                    + " + (SELECT count(*) FROM cs_after_sale_request WHERE status IN ('APPROVED','REJECTED') "
                    + "AND (approver IS NULL OR approve_time IS NULL))"
                    // ★ 站 66：发票多了【APPROVED】（复核通过、待人工开具）这个人工决定态
                    //   ⇒ 「决定态缺审批位」要把 APPROVED 一并算上（ISSUED 仍是渠道事实态，不算）
                    + " + (SELECT count(*) FROM cs_invoice_request WHERE status IN ('APPROVED','REJECTED') "
                    + "AND (approver IS NULL OR approve_time IS NULL))",
            // ③ 待审态却带着审批位或审批意见（状态与审批信息矛盾）
            "SELECT (SELECT count(*) FROM cs_refund WHERE status = 'APPLYING' "
                    + "AND (approver IS NOT NULL OR approve_time IS NOT NULL OR approve_note IS NOT NULL))"
                    + " + (SELECT count(*) FROM cs_after_sale_request WHERE status = 'PENDING_REVIEW' "
                    + "AND (approver IS NOT NULL OR approve_time IS NOT NULL OR approve_note IS NOT NULL))"
                    + " + (SELECT count(*) FROM cs_invoice_request WHERE status = 'PENDING_REVIEW' "
                    + "AND (approver IS NOT NULL OR approve_time IS NOT NULL OR approve_note IS NOT NULL))",
    };

    /** 与 {@link #CHECKS} 一一对应的中文标签（报错行里要让人看得懂是哪一类）。 */
    static final String[] LABELS = {
            "申请/轨迹挂在不存在的订单上（孤儿行）",
            "人工决定态缺审批位（决定不可追溯）",
            "待审态却带着审批位或审批意见（状态与审批信息矛盾）",
    };

    /**
     * 计数窄接口 —— <b>单测注入假实现（不连库）</b>。
     *
     * <p>为什么不让本类直接依赖 {@code DataSource}：本项目的测试纪律是
     * 「不联网、不烧 token、零外部依赖」。把「数什么」收成一个窄接口，
     * 测试就能断言<b>「哪一类不一致被数到了、结论是不是通过」</b>。</p>
     */
    interface RowCounter extends AutoCloseable {

        /**
         * 数出某一条检查 SQL 的命中行数。
         *
         * @param sql 检查 SQL
         * @return 命中行数
         * @throws Exception 库不可达 / 表不存在等
         */
        int count(String sql) throws Exception;

        @Override
        default void close() throws Exception {
            // 假实现没有资源可关
        }
    }

    private final RowCounter counter;

    /**
     * Spring 注入用：把 DataSource 包成计数实现。
     *
     * <p>⚠️ <b>必须显式标 {@code @Autowired}</b>：本类有【两个】构造器
     * （这个 + 下面那个给单测用的包级构造），Spring 不会自动选
     * （4.3 之后只有「恰好一个构造器」才自动注入），否则启动直接失败
     * {@code No default constructor found} —— 与 {@code OrderService} 记的是同一个坑。</p>
     */
    @Autowired
    public DataConsistencyChecker(DataSource dataSource) {
        this(new DataSourceRowCounter(dataSource));
    }

    /** 包级构造：单测注入假计数（不连库）。 */
    DataConsistencyChecker(RowCounter counter) {
        this.counter = counter;
    }

    @Override
    public void run(ApplicationArguments args) {
        Verdict verdict = inspect();
        if (verdict.ok()) {
            log.info("[consistency] 数据一致性自检通过（孤儿行 / 审批位 / 状态矛盾 均为 0）");
            return;
        }
        StringBuilder detail = new StringBuilder();
        for (int i = 0; i < LABELS.length; i++) {
            if (verdict.counts[i] > 0) {
                detail.append("；").append(LABELS[i]).append(" ").append(verdict.counts[i]).append(" 行");
            }
        }
        for (String failure : verdict.failures) {
            detail.append("；【查不了】").append(failure);
        }
        log.error("[consistency] ★ 数据不一致共 {} 处{} ⇒ 写一个新迁移（src/main/resources/db/migration/V21__xxx.sql），"
                + "Flyway 会在下次启动时自动应用；并查 scripts/check-data-consistency.sql 的明细", verdict.total, detail);
    }

    /**
     * ★ 自检结论 —— <b>包级可见，单测直接断言</b>（不必去抓日志）。
     *
     * @param counts   三类检查各自的命中行数
     * @param failures 查不了（或查出错）的检查项
     * @param total    命中行数合计
     */
    static final class Verdict {

        final int[] counts;
        final List<String> failures;
        final int total;

        Verdict(int[] counts, List<String> failures, int total) {
            this.counts = counts;
            this.failures = List.copyOf(failures);
            this.total = total;
        }

        /**
         * ★ <b>「通过」= 没查到脏数据 <b>且</b> 每项都查成了</b>。
         *
         * <p>没查成的项一律不算通过 —— 没查过的东西不能算干净。</p>
         */
        boolean ok() {
            return total == 0 && failures.isEmpty();
        }
    }

    /**
     * 跑一遍三类检查。
     *
     * <p>★ <b>逐项独立</b>：一项失败只记该项失败，其余照查；
     * 整个方法<b>不向外抛异常</b>（数据脏 / 库不可达都不该拖挂启动）。</p>
     */
    Verdict inspect() {
        int[] counts = new int[CHECKS.length];
        List<String> failures = new ArrayList<>();
        try (RowCounter c = counter) {
            for (int i = 0; i < CHECKS.length; i++) {
                try {
                    counts[i] = c.count(CHECKS[i]);
                } catch (Exception e) {
                    failures.add(LABELS[i] + "（" + e.getMessage() + "）");
                }
            }
        } catch (Exception e) {
            failures.add("自检整体失败：" + e.getMessage());
        }
        int total = 0;
        for (int count : counts) {
            total += count;
        }
        return new Verdict(counts, failures, total);
    }

    /**
     * 生产实现：一个连接数完三项（不每次 count 都开连接）。
     *
     * <p>★ 连接是<b>惰性</b>开的：第一项就失败（库不可达）时，不会多开一次连接去报同样的错。</p>
     */
    private static final class DataSourceRowCounter implements RowCounter {

        private final DataSource dataSource;
        private Connection connection;
        private Statement statement;

        DataSourceRowCounter(DataSource dataSource) {
            this.dataSource = dataSource;
        }

        @Override
        public int count(String sql) throws Exception {
            if (statement == null) {
                connection = dataSource.getConnection();
                statement = connection.createStatement();
            }
            try (ResultSet rs = statement.executeQuery(sql)) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }

        @Override
        public void close() throws Exception {
            if (statement != null) {
                statement.close();
                statement = null;
            }
            if (connection != null) {
                connection.close();
                connection = null;
            }
        }
    }
}
