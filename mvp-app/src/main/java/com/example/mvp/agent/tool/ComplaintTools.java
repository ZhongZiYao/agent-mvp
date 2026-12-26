package com.example.mvp.agent.tool;

import com.example.mvp.core.common.ErrorCode;
import com.example.mvp.business.entity.ComplaintDO;
import com.example.mvp.core.exception.AbstractException;
import com.example.mvp.core.exception.ClientException;
import com.example.mvp.business.complaint.ComplaintService;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;

/**
 * 投诉域工具（建单 / 查单），对齐生产级客服系统的 {@code ComplaintTools}。
 *
 * <p><b>只建单，不解决</b>：{@code file_complaint} 写一张工单就结束，
 * 不承诺处理时限、不承诺「马上解决」；{@code query_complaint} 只读当前状态。</p>
 *
 * <p><b>⚠️ 为什么建单工具也要写「不承诺什么」</b>：
 * 用户投诉时最需要的是「有人管」，模型一句「已为您登记，马上就好」造成的落差最伤。
 * 所以描述里写死：<b>工单已登记 ≠ 已受理 ≠ 已解决</b>。</p>
 */
public class ComplaintTools {

    private final ComplaintService complaintService;

    public ComplaintTools(ComplaintService complaintService) {
        this.complaintService = complaintService;
    }

    @Tool(
            name = "file_complaint",
            description = "为用户创建投诉工单并返回工单号（只建单，不解决）。"
                    + "当用户明确投诉（服务/质量/物流等）需要登记跟进时调用；"
                    + "complaintType 填 服务 / 质量 / 物流 这类类型，content 写用户的原话。"
                    + "⚠️ 工单【不代表已受理或已解决】，也不承诺处理时限 —— 向用户复述时不要承诺「马上解决」。"
                    + "⚠️ 同样的投诉内容已有未结工单时，本工具会【拒绝建单】，"
                    + "此时应把已有工单号告诉用户，不要重复建单。")
    public String fileComplaint(
            @ToolParam(name = "complaintType", description = "投诉类型，如 服务 / 质量 / 物流")
            String complaintType,
            @ToolParam(name = "content", description = "投诉内容（用户原话）")
            String content,
            RuntimeContext context) {

        String userId = context == null ? null : context.getUserId();
        if (userId == null || userId.isBlank()) {
            return "无法确认当前用户身份，不能登记投诉工单。请提示用户重新登录后再试。";
        }
        if (complaintService == null) {
            return "当前未接入投诉数据源，无法登记投诉工单。请提示用户稍后再试，或转人工处理。";
        }
        try {
            String safeType = ToolParamValidator.requireText(complaintType, "投诉类型", 32);
            String safeContent = ToolParamValidator.requireText(content, "投诉内容", 1000);
            ComplaintDO row = complaintService.file(userId, safeType, safeContent);
            return "投诉工单已登记：工单号 " + row.getComplaintNo() + "，类型 " + row.getComplaintType()
                    + "，" + complaintService.describeStatus(row);
        } catch (AbstractException e) {
            return "未登记：" + e.getMessage();
        }
    }

    @Tool(
            name = "query_complaint",
            description = "查询投诉工单的处理状态（只读）。"
                    + "当用户问「我的投诉处理得怎么样了」时调用；complaintNo 形如 CP202611250001。"
                    + "⚠️ 返回的是工单当前状态：状态为处理中【不代表已解决】，"
                    + "不得向用户承诺已解决或给出处理时限。"
                    + "⚠️ 工单号不属于当前用户时查不到（表现为工单不存在），不要据此断言工单是否存在。")
    public String queryComplaint(
            @ToolParam(name = "complaintNo", description = "投诉工单号，形如 CP202611250001")
            String complaintNo,
            RuntimeContext context) {

        String userId = context == null ? null : context.getUserId();
        if (userId == null || userId.isBlank()) {
            return "无法确认当前用户身份，无法查询投诉工单。请提示用户重新登录后再试。";
        }
        if (complaintService == null) {
            return "当前未接入投诉数据源，无法查询投诉工单。请提示用户稍后再试，或转人工处理。";
        }
        try {
            String safeNo = requireComplaintNo(complaintNo);
            ComplaintDO row = complaintService.queryByNo(safeNo, userId);
            return "投诉工单 " + row.getComplaintNo() + "（类型 " + row.getComplaintType() + "），"
                    + complaintService.describeStatus(row);
        } catch (AbstractException e) {
            return "未查到：" + e.getMessage();
        }
    }

    /**
     * 投诉工单号：必填 + 长度上限 + 前缀校验。
     *
     * <p>⚠️ 为什么不在这里写正则：{@code ToolParamValidator} 里已有订单号/退款单号的形状，
     * 但<b>没有</b>工单号的形状（而 {@code ToolParamValidator} 不在本批次的可改文件里）——
     * 宁可在这里做一次前缀判断，也不要在别的类里另起一套正则。</p>
     */
    private static String requireComplaintNo(String raw) {
        String v = ToolParamValidator.requireText(raw, "投诉工单号", 32);
        if (!v.startsWith("CP")) {
            throw new ClientException(ErrorCode.INVALID_PARAM,
                    "投诉工单号格式不对：「" + v + "」。投诉工单号形如 CP202611250001（CP 开头 + 数字），请向用户确认后重试");
        }
        return v;
    }
}
