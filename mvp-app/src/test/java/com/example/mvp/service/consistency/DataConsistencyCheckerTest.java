package com.example.mvp.service.consistency;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 62：<b>启动自检的覆盖面与结论正确性</b>。
 *
 * <p>不连库（项目纪律：不联网、零外部依赖）——
 * 计数走 {@code DataConsistencyChecker.RowCounter} 窄接口的假实现。</p>
 *
 * <p>★ 这里守的是两个洞：
 * <b>① 少查了一张表</b>（覆盖面）—— 只断言「跑起来不报错」拦不住它；
 * <b>② 查不成却报「通过」</b>（结论）—— 没查过的东西不能算干净。</p>
 */
class DataConsistencyCheckerTest {

    @Test
    @DisplayName("覆盖面：三张申请表 + 物流轨迹都在孤儿行检查里，审批位/矛盾两类覆盖三张申请表")
    void coversEveryRequestTable() {
        String orphan = DataConsistencyChecker.CHECKS[0];
        assertTrue(orphan.contains("cs_refund"), "退款表未被孤儿行检查覆盖");
        assertTrue(orphan.contains("cs_after_sale_request"), "售后申请表未被孤儿行检查覆盖");
        assertTrue(orphan.contains("cs_invoice_request"), "发票申请表未被孤儿行检查覆盖");
        assertTrue(orphan.contains("cs_logistics_trace"), "物流轨迹未被孤儿行检查覆盖");

        String approver = DataConsistencyChecker.CHECKS[1];
        String conflict = DataConsistencyChecker.CHECKS[2];
        for (String table : new String[]{"cs_refund", "cs_after_sale_request", "cs_invoice_request"}) {
            assertTrue(approver.contains(table), table + " 未被审批位检查覆盖");
            assertTrue(conflict.contains(table), table + " 未被状态矛盾检查覆盖");
        }
        assertEquals(DataConsistencyChecker.CHECKS.length, DataConsistencyChecker.LABELS.length,
                "检查项与标签必须一一对应，否则报错行会指错类别");
    }

    @Test
    @DisplayName("全 0 ⇒ 结论是「通过」，且 total 为 0")
    void cleanDataPasses() {
        DataConsistencyChecker checker = new DataConsistencyChecker(sql -> 0);
        DataConsistencyChecker.Verdict verdict = checker.inspect();
        assertEquals(0, verdict.total);
        assertTrue(verdict.ok(), "没有脏数据、没有查不了的项 ⇒ 应判为通过");
    }

    @Test
    @DisplayName("★ 有脏数据 ⇒ 不通过，且行数按类累加")
    void dirtyDataFails() {
        Map<String, Integer> counts = new HashMap<>();
        counts.put(DataConsistencyChecker.CHECKS[0], 2); // 孤儿行 2
        counts.put(DataConsistencyChecker.CHECKS[1], 1); // 缺审批位 1
        DataConsistencyChecker checker = new DataConsistencyChecker(sql -> counts.getOrDefault(sql, 0));

        DataConsistencyChecker.Verdict verdict = checker.inspect();
        assertEquals(3, verdict.total, "两类脏数据的行数应累加");
        assertFalse(verdict.ok(), "有脏数据 ⇒ 不能判为通过");
    }

    @Test
    @DisplayName("★ 某一项查不了（表不存在）⇒ 不算通过，其余项照查")
    void failedCheckIsNotSilence() {
        Map<String, Integer> counts = new HashMap<>();
        counts.put(DataConsistencyChecker.CHECKS[1], 4); // 第二项查得到 ⇒ 4 行缺审批位
        DataConsistencyChecker checker = new DataConsistencyChecker(sql -> {
            if (sql.equals(DataConsistencyChecker.CHECKS[0])) {
                throw new SQLException("relation \"cs_logistics_trace\" does not exist");
            }
            return counts.getOrDefault(sql, 0);
        });

        DataConsistencyChecker.Verdict verdict = checker.inspect();
        assertEquals(4, verdict.total, "查得了的那一项照常计数");
        assertEquals(1, verdict.failures.size(), "查不了的那一项要记成失败");
        assertTrue(verdict.failures.get(0).contains("孤儿行"), "失败项要指明是哪一类查不了");
        assertFalse(verdict.ok(), "★ 有一项没查成 ⇒ 不能判为通过（没查过的东西不能算干净）");
    }

    @Test
    @DisplayName("★ 库不可达 ⇒ 不抛异常（只报不拦，不拖挂启动）")
    void databaseDownDoesNotBreakStartup() {
        DataConsistencyChecker checker = new DataConsistencyChecker(sql -> {
            throw new SQLException("connection refused");
        });
        // 不抛异常即通过：自检失败不该拖挂启动
        checker.run(null);
        DataConsistencyChecker.Verdict verdict = checker.inspect();
        assertFalse(verdict.ok());
        assertEquals(3, verdict.failures.size(), "三项都查不了 ⇒ 三项都记失败");
    }
}
