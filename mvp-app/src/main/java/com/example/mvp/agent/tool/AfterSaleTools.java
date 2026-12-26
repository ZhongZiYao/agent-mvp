package com.example.mvp.agent.tool;

import com.example.mvp.business.entity.AfterSaleRequestDO;
import com.example.mvp.business.entity.InvoiceRequestDO;
import com.example.mvp.core.exception.AbstractException;
import com.example.mvp.business.aftersale.AfterSaleService;
import com.example.mvp.business.invoice.InvoiceService;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;

import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * 售后域工具（退货 / 换货 / 价保 / 发票），对齐生产级客服系统的 {@code AfterSalesTools}。
 *
 * <p><b>四个工具的口径是一致的：</b></p>
 * <ul>
 *   <li><b>写</b>（退货 / 换货 / 发票）：<b>只登记，不执行</b> ——
 *       不回寄、不换货、不发货、不开票、不补差；</li>
 *   <li><b>读</b>（价保）：<b>只返回订单金额</b>，不判定资格、不算补差金额。</li>
 * </ul>
 *
 * <p><b>⚠️ 为什么每个 description 都要写「不承诺什么」</b>：
 * 工具返回值会直接进模型上下文，模型随后要向用户复述。
 * 描述里不写清「受理 ≠ 获批 ≠ 到账」，模型就会把「已登记」说成「已办妥」——
 * 这是客服场景里最贵的一种幻觉。<b>描述是给模型看的，闸门在代码里</b>，两者都要。</p>
 *
 * <p><b>⚠️ 为什么每个 description 都要写「调用顺序」</b>：
 * 登记类工具的前置校验（订单存在且属于当前用户）由代码强制，
 * 但模型先查一下状态更省一次失败往返 —— 顺序写进描述里，别指望模型自己猜。</p>
 */
public class AfterSaleTools {

    /** 时间展示格式（与退款工具同一口径）。 */
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final AfterSaleService afterSaleService;
    private final InvoiceService invoiceService;

    public AfterSaleTools(AfterSaleService afterSaleService, InvoiceService invoiceService) {
        this.afterSaleService = afterSaleService;
        this.invoiceService = invoiceService;
    }

    @Tool(
            name = "submit_return_request",
            description = "★ 当用户明确要退货时，调用本工具登记退货申请"
                    + "（只写申请单，不回寄、不退款）—— 申请被受理不代表退货获批。"
                    + "登记前应先用 query_order_status 确认订单存在且属于当前用户，"
                    + "orderNo 形如 SO202611250001，reason 写用户的退货原因（原话即可）。"
                    + "⚠️ 本工具【不执行回寄、不退款、不发通知】：回寄地址、运费规则与寄回期限需另行核实；"
                    + "申请被受理不代表退货获批，更不代表退款到账 —— 向用户复述时必须说清这一点。"
                    + "⚠️ 订单未支付或已退款、或该订单已有退货申请时，本工具会【拒绝登记】，"
                    + "此时应把拒绝原因如实转述，不要改写参数重试。")
    public String submitReturnRequest(
            @ToolParam(name = "orderNo", description = "订单号，形如 SO202611250001")
            String orderNo,
            @ToolParam(name = "reason", description = "退货原因（用户自己的说法，如「拍错了」「质量问题」）")
            String reason,
            RuntimeContext context) {

        String userId = context == null ? null : context.getUserId();
        if (userId == null || userId.isBlank()) {
            return "无法确认当前用户身份，不能登记退货申请。请提示用户重新登录后再试。";
        }
        if (afterSaleService == null) {
            return "当前未接入售后数据源，无法登记退货申请。请提示用户稍后再试，或转人工处理。";
        }
        try {
            String safeOrderNo = ToolParamValidator.requireOrderNo(orderNo);
            String safeReason = ToolParamValidator.requireText(reason, "退货原因", 512);
            AfterSaleRequestDO row = afterSaleService.submitReturn(safeOrderNo, userId, safeReason);
            return "退货申请已登记：订单 " + row.getOrderNo() + "，" + afterSaleService.describeStatus(row);
        } catch (AbstractException e) {
            return "未登记：" + e.getMessage();
        }
    }

    @Tool(
            name = "submit_exchange_request",
            description = "★ 当用户明确要换货时，调用本工具登记换货申请"
                    + "（只写申请单，不换货、不发货）—— 申请被受理不代表换货获批。"
                    + "登记前应先用 query_order_status 确认订单存在且属于当前用户，"
                    + "orderNo 形如 SO202611250001，reason 写用户的换货原因，"
                    + "targetSpec 可选，填要换成的规格/颜色/尺码（如「白色 / 标准版」）。"
                    + "⚠️ 本工具【不换货、不发货、不回寄】：库存、换货资格与发货安排需另行核实；"
                    + "申请被受理不代表换货获批，更不代表新货已发出 —— 向用户复述时必须说清这一点。"
                    + "⚠️ 订单未支付或已退款、或该订单已有换货申请时，本工具会【拒绝登记】，"
                    + "此时应把拒绝原因如实转述，不要改写参数重试。")
    public String submitExchangeRequest(
            @ToolParam(name = "orderNo", description = "订单号，形如 SO202611250001")
            String orderNo,
            @ToolParam(name = "reason", description = "换货原因（用户自己的说法，如「颜色不喜欢」）")
            String reason,
            @ToolParam(name = "targetSpec", description = "要换成的规格/颜色/尺码，可选；不填表示由人工确认", required = false)
            String targetSpec,
            RuntimeContext context) {

        String userId = context == null ? null : context.getUserId();
        if (userId == null || userId.isBlank()) {
            return "无法确认当前用户身份，不能登记换货申请。请提示用户重新登录后再试。";
        }
        if (afterSaleService == null) {
            return "当前未接入售后数据源，无法登记换货申请。请提示用户稍后再试，或转人工处理。";
        }
        try {
            String safeOrderNo = ToolParamValidator.requireOrderNo(orderNo);
            String safeReason = ToolParamValidator.requireText(reason, "换货原因", 512);
            String safeSpec = targetSpec == null || targetSpec.isBlank()
                    ? null : targetSpec.trim();
            if (safeSpec != null && safeSpec.length() > 128) {
                safeSpec = safeSpec.substring(0, 128);
            }
            AfterSaleRequestDO row = afterSaleService.submitExchange(safeOrderNo, userId, safeReason, safeSpec);
            return "换货申请已登记：订单 " + row.getOrderNo()
                    + (row.getTargetSpec() == null ? "" : "，目标规格 " + row.getTargetSpec())
                    + "，" + afterSaleService.describeStatus(row);
        } catch (AbstractException e) {
            return "未登记：" + e.getMessage();
        }
    }

    @Tool(
            name = "check_price_protection",
            description = "查询订单金额，供核实价保诉求时参考（只读，不登记任何申请）。"
                    + "当用户说「买完就降价了能补差价吗」「价保怎么算」时调用；"
                    + "orderNo 形如 SO202611250001。"
                    + "⚠️ 本工具【只返回订单金额】：价格变动与适用规则尚未核实，"
                    + "不能据此确认价保资格或补差金额 —— 不得据此对用户说「可以补差价 X 元」。"
                    + "⚠️ 订单号不属于当前用户时查不到（表现为订单不存在），不要据此断言订单是否存在。")
    public String checkPriceProtection(
            @ToolParam(name = "orderNo", description = "订单号，形如 SO202611250001")
            String orderNo,
            RuntimeContext context) {

        String userId = context == null ? null : context.getUserId();
        if (userId == null || userId.isBlank()) {
            return "无法确认当前用户身份，无法查询价保参考。请提示用户重新登录后再试。";
        }
        if (afterSaleService == null) {
            return "当前未接入售后数据源，无法查询订单金额。请提示用户稍后再试，或转人工处理。";
        }
        try {
            String safeOrderNo = ToolParamValidator.requireOrderNo(orderNo);
            AfterSaleService.PriceReference ref = afterSaleService.checkPriceProtection(safeOrderNo, userId);
            return "订单 " + ref.orderNo() + " 的下单金额为 " + ref.amount() + " 元"
                    + "（订单当前状态：" + ref.orderStatusText() + "）。"
                    + "⚠️ 该金额仅供核实价保诉求时参考：价格变动与适用规则尚未核实，"
                    + "不能据此确认价保资格或补差金额。";
        } catch (AbstractException e) {
            return "未查到：" + e.getMessage();
        }
    }

    /**
     * ★ 站 60：<b>售后申请状态查询</b>（用户侧）。
     *
     * <p><b>为什么必须有它</b>：站 50 起的写工具只登记，审批在站 59 补上了 ——
     * 但<b>用户问「我那笔退货批了吗」时，模型手里没有任何读工具</b>
     * （退款有 {@code query_refund_status}，售后没有）⇒
     * 模型只能反问用户「您的订单号是多少」，甚至编一个状态。
     * <b>登记 + 审批都通了，缺的是「读」—— 用户问不出结果，闭环就是半截。</b></p>
     *
     * <p>⚠️ 输出里必须带上<b>复核意见 / 驳回理由</b>：
     * 用户被驳回时最想知道的是「为什么」—— 没有理由，客服答不出来，用户也只会被挡回去。</p>
     */
    @Tool(
            name = "query_after_sale_status",
            description = "查询【退货 / 换货申请】本身的审核状态与复核结果（只读）。"
                    + "★ 这不是订单状态：订单本身的物流/发货状态用 query_order_status；"
                    + "**退货/换货申请**批了没有、到哪一步、为什么被驳回，用本工具。"
                    + "当用户提到「退货」「换货」「寄回」「换一台」「申请批了吗」时**调用本工具**；"
                    + "**即使你已经查过订单状态，也还要再调本工具**查申请本身的进度 —— "
                    + "订单状态里没有任何申请进度，只查订单会漏掉申请这一半。"
                    + "问「退款到账没有 / 钱什么时候退 / 退款进度」用 query_refund_status，不要用本工具。"
                    + "orderNo 形如 SO202611250001，kind 可选（RETURN=退货 / EXCHANGE=换货），"
                    + "不填表示该订单下的全部类型。"
                    + "调用顺序：**不必先查订单** —— 本工具自己只返回当前用户名下的申请，"
                    + "订单查不到时也照常调用（申请可能已经登记过，只是订单快照查不到）。"
                    + "⚠️ 本工具【只读】：它不会推进任何流程；"
                    + "「待人工复核」只代表申请已登记，**不代表退货/换货已安排、也不代表退款已到账**；"
                    + "复核通过也只是「人工已同意」，回寄/换货仍需另行确认。")
    public String queryAfterSaleStatus(
            @ToolParam(name = "orderNo", description = "订单号，形如 SO202611250001")
            String orderNo,
            @ToolParam(name = "kind", description = "申请类型，可选：RETURN=退货 / EXCHANGE=换货；不填表示全部类型",
                    required = false)
            String kind,
            RuntimeContext context) {

        String userId = context == null ? null : context.getUserId();
        if (userId == null || userId.isBlank()) {
            return "无法确认当前用户身份，不能查询售后申请。请提示用户重新登录后再试。";
        }
        if (afterSaleService == null) {
            return "当前未接入售后数据源，无法查询售后申请。请提示用户稍后再试，或转人工处理。";
        }
        try {
            String safeOrderNo = ToolParamValidator.requireOrderNo(orderNo);
            List<AfterSaleRequestDO> rows = afterSaleService.listByOrder(safeOrderNo, userId);
            String wantedKind = kind == null || kind.isBlank() ? null : kind.trim().toUpperCase();
            List<AfterSaleRequestDO> matched = new ArrayList<>();
            for (AfterSaleRequestDO row : rows) {
                if (wantedKind == null || wantedKind.equalsIgnoreCase(row.getKind())) {
                    matched.add(row);
                }
            }
            if (matched.isEmpty()) {
                // ★ 站 66：售后没有也要把【发票申请】带上 ——
                //   用户问的是「这个订单的申请批了吗」，发票是其中一条线
                //   ⇒ 不能因为「没有售后申请」就把发票状态一起吞掉。
                StringBuilder empty = new StringBuilder();
                empty.append("订单 ").append(safeOrderNo).append(" 名下没有你提交的")
                        .append(wantedKind == null ? "售后申请" : (wantedKind.equals("RETURN") ? "退货申请" : "换货申请"))
                        .append("。如需申请，请在订单详情页发起或联系人工客服。");
                appendInvoiceRequests(empty, safeOrderNo, userId);
                return empty.toString();
            }
            StringBuilder sb = new StringBuilder();
            sb.append("订单 ").append(safeOrderNo).append(" 名下共有 ").append(matched.size())
                    .append(" 笔售后申请：\n");
            for (AfterSaleRequestDO row : matched) {
                sb.append("- ").append(describe(row)).append('\n');
            }
            // ★ 站 66：发票申请也带上一份（「发票」关键词本来就落在这一组工具里）
            appendInvoiceRequests(sb, safeOrderNo, userId);
            return sb.toString().trim();
        } catch (AbstractException e) {
            return "查询失败：" + e.getMessage();
        }
    }

    /**
     * ★ 站 66：把该订单的<b>发票申请</b>状态接在后面。
     *
     * <p>没有申请 ⇒ <b>什么都不加</b>（不写「暂无申请」——
     * 那会让模型把「没查到」说成「确定没有」）。</p>
     */
    private void appendInvoiceRequests(StringBuilder sb, String orderNo, String userId) {
        if (invoiceService == null || orderNo == null || orderNo.isBlank()) {
            return;
        }
        try {
            List<InvoiceRequestDO> requests = invoiceService.listByOrder(orderNo, userId);
            if (requests == null || requests.isEmpty()) {
                return;
            }
            sb.append("\n该订单另有发票申请 ").append(requests.size()).append(" 笔：");
            for (int i = 0; i < requests.size(); i++) {
                if (i > 0) {
                    sb.append('、');
                }
                sb.append(invoiceService.describeRequest(requests.get(i)));
            }
        } catch (RuntimeException e) {
            // 查不到发票申请不该让「售后申请」整个查不出来 ⇒ 降级为不追加
        }
    }

    /** 一笔售后申请的人话描述（含复核意见 / 驳回理由）。 */
    private String describe(AfterSaleRequestDO row) {
        StringBuilder sb = new StringBuilder();
        sb.append(kindLabel(row.getKind()))
                .append("申请（订单 ").append(row.getOrderNo()).append("）")
                .append(" 状态：").append(afterSaleService.describeStatus(row));
        if (row.getReason() != null && !row.getReason().isBlank()) {
            sb.append("；申请原因：").append(row.getReason());
        }
        if (row.getCreateTime() != null) {
            sb.append("；申请时间：").append(row.getCreateTime().format(TIME));
        }
        if (row.getApproveTime() != null) {
            sb.append("；复核时间：").append(row.getApproveTime().format(TIME));
        }
        if (row.getApproveNote() != null && !row.getApproveNote().isBlank()) {
            sb.append("；复核意见：").append(row.getApproveNote());
        }
        return sb.toString();
    }

    /** 申请类型的中文标签（与 {@code AfterSaleService#kindLabel} 同一口径）。 */
    private static String kindLabel(String kind) {
        return AfterSaleService.kindLabel(kind);
    }

    @Tool(
            name = "request_invoice",
            description = "★ 当用户要开发票 / 要发票 / 申请开票时，调用本工具登记发票申请"
                    + "（只写申请单，不开票、不重开、不发送）—— 本平台不开票，但申请可以登记。"
                    + "登记前应先用 query_order_status 确认订单存在且属于当前用户，"
                    + "orderNo 形如 SO202611250001，invoiceTitle 是发票抬头（个人姓名或公司名称），"
                    + "taxNo 可选（纳税人识别号，个人开票可不填）。"
                    + "⚠️ 本工具【只登记申请】：受理不代表发票已开具、重开或发送 —— "
                    + "不能向用户承诺「已开票」「已寄出」。"
                    + "⚠️ 该订单已有待开具的发票申请时，本工具会【拒绝登记】，此时应把拒绝原因如实转述。"
                    // ★ 站 66：真机两次都选了【转人工】而不是本工具 ⇒ 加这句把「入口」讲清楚：
                    //   「只登记、不开票」被模型读成了「平台没有开票入口」⇒ 用户拿不到申请单号。
                    + "★ 用户说「开发票 / 要发票 / 发票怎么开」时，【本工具就是入口】："
                    + "登记后由人工复核并开具；转人工会让用户拿不到申请单号与进度。")
    public String requestInvoice(
            @ToolParam(name = "orderNo", description = "订单号，形如 SO202611250001")
            String orderNo,
            @ToolParam(name = "invoiceTitle", description = "发票抬头（个人姓名或公司名称）")
            String invoiceTitle,
            @ToolParam(name = "taxNo", description = "纳税人识别号，可选；个人开票可不填", required = false)
            String taxNo,
            RuntimeContext context) {

        String userId = context == null ? null : context.getUserId();
        if (userId == null || userId.isBlank()) {
            return "无法确认当前用户身份，不能登记发票申请。请提示用户重新登录后再试。";
        }
        if (invoiceService == null) {
            return "当前未接入发票数据源，无法登记发票申请。请提示用户稍后再试，或转人工处理。";
        }
        try {
            String safeOrderNo = ToolParamValidator.requireOrderNo(orderNo);
            String safeTitle = ToolParamValidator.requireText(invoiceTitle, "发票抬头", 128);
            String safeTaxNo = taxNo == null || taxNo.isBlank() ? null : taxNo.trim();
            if (safeTaxNo != null && safeTaxNo.length() > 64) {
                safeTaxNo = safeTaxNo.substring(0, 64);
            }
            InvoiceRequestDO row = invoiceService.request(safeOrderNo, userId, safeTitle, safeTaxNo);
            return "发票申请已登记：申请单号 " + row.getInvoiceNo() + "，订单 " + row.getOrderNo()
                    + "，" + invoiceService.describeStatus(row);
        } catch (AbstractException e) {
            return "未登记：" + e.getMessage();
        }
    }
}
