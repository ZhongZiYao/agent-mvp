package com.example.mvp.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;
import java.util.Map;

/**
 * 站 13：<b>治理护栏参数</b> —— 循环守卫（LoopGuard）与工具护栏（ToolGuard）。
 *
 * <p><b>为什么这两个能力要配成参数而不是写死</b>：它们都是<b>会误伤正常业务</b>的护栏 ——
 * 阈值定太低会把「用户连查 5 个订单」误报成循环；破坏性规则定太宽会把正常订单号改写掉。
 * 凡是「有误报可能」的规则，就必须让它可配、可调、可关。</p>
 *
 * <p><b>对照 customer_work</b>：那边对应 {@code HooksProperties.LoopGuard} 与
 * {@code HooksProperties.ToolGuard}（{@code mvp.guard} 这一段对应那边的 {@code customer-work.hooks.*}）。
 * 本项目刻意做小：只保留「循环守卫 + 工具护栏」真正用到的几个旋钮。</p>
 *
 * @param loop 循环守卫参数
 * @param tool 工具护栏参数
 */
@ConfigurationProperties(prefix = "mvp.guard")
public record GuardProperties(Loop loop, Tool tool) {

    /**
     * 循环守卫参数。
     *
     * @param enabled          是否启用（默认开：它只观测、不改写，误报成本极低）
     * @param repeatedThreshold 同一「工具名 + 参数」连续出现几次算循环（默认 3；低于 2 视为非法，按 3 处理）
     * @param exhaustedNotice  轮次用尽时给用户看的说明；<b>留空 = 只记日志不给用户看</b>
     */
    public record Loop(Boolean enabled, Integer repeatedThreshold, String exhaustedNotice) {

        public boolean resolvedEnabled() {
            return enabled == null || enabled;
        }

        /**
         * 重复调用阈值。
         *
         * <p>下限 2：阈值 1 意味着「调一次就报循环」，而任何一次工具调用都可能是正常的。</p>
         */
        public int resolvedRepeatedThreshold() {
            return repeatedThreshold == null || repeatedThreshold < 2 ? 3 : repeatedThreshold;
        }

        /** 给用户看的说明原文；空串表示不追加。 */
        public String resolvedExhaustedNotice() {
            return exhaustedNotice == null ? "" : exhaustedNotice;
        }
    }

    /**
     * 工具护栏参数。
     *
     * @param enabled             是否启用（默认开）
     * @param injectParams        <b>公共参数注入</b>：工具名 → 参数名 → 值。模型没给就补上，给了不动。
     * @param numericCaps         <b>数值上限钳制</b>：参数名 → 上限。超限改写成上限值。
     * @param destructivePatterns  <b>破坏性入参拦截</b>：正则表。命中的字符串入参改写成安全占位符。
     */
    public record Tool(Boolean enabled,
                       Map<String, String> injectParams,
                       Map<String, Double> numericCaps,
                       List<String> destructivePatterns) {

        public boolean resolvedEnabled() {
            return enabled == null || enabled;
        }

        public Map<String, String> resolvedInjectParams() {
            return injectParams == null ? Map.of() : injectParams;
        }

        public Map<String, Double> resolvedNumericCaps() {
            return numericCaps == null ? Map.of() : numericCaps;
        }

        /**
         * 破坏性模式表。
         *
         * <p><b>null 与空列表语义不同</b>：{@code null}（没配）⇒ 用内置默认表；
         * <b>空列表（显式配成 {@code []}）⇒ 一条规则都不启用</b>。
         * 这个区分是刻意的 —— 「配了但想临时全关」和「忘了配」不该是同一件事。</p>
         */
        public List<String> resolvedDestructivePatterns() {
            return destructivePatterns == null ? DEFAULT_DESTRUCTIVE_PATTERNS : destructivePatterns;
        }
    }

    /**
     * 内置的破坏性模式表（没配 {@code destructive-patterns} 时生效）。
     *
     * <p><b>只收「几乎不可能出现在正常业务参数里」的写法</b>：
     * SQL 的 DDL/DML 关键字与 shell 破坏性命令。
     * 宁可漏判也不能误判 —— 误判的代价是用户的正常订单号被改写、工具查不到订单。</p>
     */
    public static final List<String> DEFAULT_DESTRUCTIVE_PATTERNS = List.of(
            "(?i)\\b(drop\\s+table|delete\\s+from|truncate\\s+table)\\b",
            "(?i)\\b(union\\s+select|insert\\s+into|update\\s+\\w+\\s+set)\\b",
            "(?i)\\brm\\s+-rf\\b",
            "(?i)\\b(mkfs|format\\s+/dev|shutdown\\s+-r|reboot)\\b");

    /** 循环守卫参数（配置缺失时的兜底）。 */
    public static Loop defaultLoop() {
        return new Loop(Boolean.TRUE, Integer.valueOf(3), "");
    }

    /** 工具护栏参数（配置缺失时的兜底；破坏性模式用内置默认表）。 */
    public static Tool defaultTool() {
        return new Tool(Boolean.TRUE, Map.of(), Map.of(), null);
    }

    /** 循环守卫参数（配置缺失时给默认值，绝不返回 null）。 */
    public Loop resolvedLoop() {
        return loop == null ? defaultLoop() : loop;
    }

    /** 工具护栏参数（配置缺失时给默认值，绝不返回 null）。 */
    public Tool resolvedTool() {
        return tool == null ? defaultTool() : tool;
    }

    /**
     * 全部用默认值的实例 —— <b>给单测与「裸装配」用</b>。
     *
     * <p>与 Spring 容器里的实例不同：默认的 {@code exhaustedNotice} 是<b>空串</b>，
     * 也就是「轮次用尽只记日志，不往用户答复里塞说明」——
     * 单测里不该被一段系统提示污染断言。</p>
     */
    public static GuardProperties defaults() {
        return new GuardProperties(defaultLoop(), defaultTool());
    }
}
