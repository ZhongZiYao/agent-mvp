package com.example.mvp.agent;

import com.example.mvp.common.ErrorCode;
import com.example.mvp.exception.ClientException;

import java.util.Set;
import java.util.regex.Pattern;

/**
 * ★ 站 14：<b>工具入参的第二层校验</b>（格式与取值）。
 *
 * <h3>为什么需要这一层</h3>
 * <p>框架按自动生成的 JSON Schema 只校验 {@code type} + {@code required}
 * （{@code @ToolParam} 只有 name / required / description 三个属性，
 * <b>没有 enum / pattern / 范围</b>）⇒ 挡得住「缺参数、类型错」，<b>挡不住「取值错」</b>。
 * 开源社区的共识也是「参数一定要在函数内部做输入校验，避免脏数据写入数据库」。</p>
 *
 * <h3>为什么不能只写进 description</h3>
 * <p>description 是给模型看的<b>提示</b>，不是约束。模型照样会填错，
 * 而工具拿着错值去查库/写库就是脏数据。所以：<b>description 写清范围（提示）+ 代码里硬校验（约束）</b>，两者都要。</p>
 *
 * <h3>错误措辞要「可自纠」</h3>
 * <p>校验失败的返回值会作为 tool_result 回灌给模型（框架行为，实测有效），
 * 所以措辞要告诉模型<b>怎么改</b>：「订单号格式不对，订单号形如 SO202611250001」，
 * 而不是「查询失败」—— 后者模型只会道歉，不会改参数重试。</p>
 */
public final class ToolParamValidator {

    /** 订单号格式：SO + 12 位数字（与种子数据、演示数据同构）。 */
    public static final Pattern ORDER_NO = Pattern.compile("^SO\\d{12}$");

    /** 退款单号格式：RF + 12 位数字。 */
    public static final Pattern REFUND_NO = Pattern.compile("^RF\\d{12}$");

    /** 订单状态枚举（与 {@code cs_order.status} 一致）。 */
    public static final Set<String> ORDER_STATUSES = Set.of(
            "PENDING_PAYMENT", "PAID", "SHIPPED", "COMPLETED", "REFUNDED");

    /** 知识库分类枚举（与 {@code cs_knowledge.category} 种子一致）。 */
    public static final Set<String> KNOWLEDGE_CATEGORIES = Set.of("退款", "退货", "物流", "换货");

    private ToolParamValidator() {
    }

    /**
     * 订单号：必填 + 格式校验。
     *
     * @return 去掉首尾空白后的订单号
     * @throws ClientException 为空或格式不对（措辞可自纠）
     */
    public static String requireOrderNo(String raw) {
        String v = raw == null ? "" : raw.trim();
        if (v.isEmpty()) {
            throw new ClientException(ErrorCode.INVALID_PARAM,
                    "订单号为空。订单号形如 SO202611250001（SO + 12 位数字），请向用户确认后重试");
        }
        if (!ORDER_NO.matcher(v).matches()) {
            throw new ClientException(ErrorCode.INVALID_PARAM,
                    "订单号格式不对：「" + v + "」。订单号形如 SO202611250001（SO + 12 位数字），请向用户确认后重试");
        }
        return v;
    }

    /** 退款单号：必填 + 格式校验。 */
    public static String requireRefundNo(String raw) {
        String v = raw == null ? "" : raw.trim();
        if (v.isEmpty()) {
            throw new ClientException(ErrorCode.INVALID_PARAM,
                    "退款单号为空。退款单号形如 RF202611250001（RF + 12 位数字）");
        }
        if (!REFUND_NO.matcher(v).matches()) {
            throw new ClientException(ErrorCode.INVALID_PARAM,
                    "退款单号格式不对：「" + v + "」。退款单号形如 RF202611250001（RF + 12 位数字）");
        }
        return v;
    }

    /**
     * 订单状态：可选 + 枚举校验。
     *
     * @return 合法状态；为空时返回 {@code null}（表示「不限状态」）
     */
    public static String optionalOrderStatus(String raw) {
        String v = raw == null ? "" : raw.trim();
        if (v.isEmpty()) {
            return null;
        }
        String upper = v.toUpperCase(java.util.Locale.ROOT);
        if (!ORDER_STATUSES.contains(upper)) {
            throw new ClientException(ErrorCode.INVALID_PARAM,
                    "订单状态取值非法：「" + v + "」。可选值："
                            + String.join(" / ", ORDER_STATUSES)
                            + "（不填表示查全部状态）");
        }
        return upper;
    }

    /** 知识库分类：可选 + 枚举校验。 */
    public static String optionalCategory(String raw) {
        String v = raw == null ? "" : raw.trim();
        if (v.isEmpty()) {
            return null;
        }
        if (!KNOWLEDGE_CATEGORIES.contains(v)) {
            throw new ClientException(ErrorCode.INVALID_PARAM,
                    "政策分类取值非法：「" + v + "」。可选值："
                            + String.join(" / ", KNOWLEDGE_CATEGORIES)
                            + "（不填表示按关键词全部分类检索）");
        }
        return v;
    }

    /**
     * 条数上限：可选 + 范围钳制。
     *
     * <p>模型可能传 0、负数、999 —— 这里<b>钳制</b>而不是拒绝：
     * 「要 999 条」不是恶意输入，夹到上限即可；真正危险的是把非法值拼进 SQL。</p>
     *
     * @param raw   模型给的值（可为 null）
     * @param def   缺省值
     * @param min   下限
     * @param max   上限
     * @return 夹在 [min, max] 内的 int
     */
    public static int clampLimit(Integer raw, int def, int min, int max) {
        int v = raw == null ? def : raw;
        return Math.max(min, Math.min(v, max));
    }

    /**
     * 文本：必填 + 长度上限。
     *
     * @param field  字段名（写进错误信息，让模型知道是哪个参数）
     * @param maxLen 长度上限（超长截断而不是拒绝 —— 用户原话可能很长）
     * @return 去掉首尾空白后的文本（超长时截断）
     */
    public static String requireText(String raw, String field, int maxLen) {
        String v = raw == null ? "" : raw.trim();
        if (v.isEmpty()) {
            throw new ClientException(ErrorCode.INVALID_PARAM, field + "不能为空，请补充后重试");
        }
        return v.length() > maxLen ? v.substring(0, maxLen) : v;
    }
}
