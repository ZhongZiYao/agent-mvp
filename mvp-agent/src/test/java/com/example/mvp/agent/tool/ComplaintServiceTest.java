package com.example.mvp.agent.tool;

import com.example.mvp.agent.tool.ComplaintTools;
import com.example.mvp.business.complaint.ComplaintService;
import com.example.mvp.business.entity.ComplaintDO;
import com.example.mvp.core.exception.ClientException;
import com.example.mvp.core.exception.ServiceException;
import io.agentscope.core.agent.RuntimeContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 51：投诉域 —— 建单只建单、查单只查自己的单、「处理中 ≠ 已解决」。
 */
class ComplaintServiceTest {

    private static final String USER = "u-demo";

    private static RuntimeContext ctx(String userId) {
        return RuntimeContext.builder().userId(userId).sessionId(userId + "-s").build();
    }

    private static ComplaintDO complaint(String complaintNo, String userId, String type, String content, String status) {
        ComplaintDO row = new ComplaintDO();
        row.setComplaintNo(complaintNo);
        row.setUserId(userId);
        row.setComplaintType(type);
        row.setContent(content);
        row.setStatus(status);
        return row;
    }

    /** 假后端：记录写入的行；{@code existing} 模拟同内容的未结工单；{@code own} 模拟本人名下的一张单。 */
    private static ComplaintService service(List<ComplaintDO> written,
                                            ComplaintDO existing,
                                            ComplaintDO own) {
        return new ComplaintService(new ComplaintService.ComplaintQuery() {
            @Override
            public Optional<ComplaintDO> findByNo(String complaintNo, String userId) {
                if (own != null && own.getComplaintNo().equals(complaintNo) && own.getUserId().equals(userId)) {
                    return Optional.of(own);
                }
                return Optional.empty();
            }

            @Override
            public Optional<ComplaintDO> findDuplicate(String userId, String complaintType, String content) {
                if (existing != null
                        && existing.getUserId().equals(userId)
                        && existing.getComplaintType().equals(complaintType)
                        && existing.getContent().equals(content)) {
                    return Optional.of(existing);
                }
                return Optional.empty();
            }

            @Override
            public void insert(ComplaintDO row) {
                written.add(row);
            }
        });
    }

    @Test
    @DisplayName("站51-11：建单 ⇒ 返回工单号，状态待处理且没有处理人")
    void filesComplaintTicket() {
        List<ComplaintDO> written = new ArrayList<>();
        ComplaintService svc = service(written, null, null);

        ComplaintDO row = svc.file(USER, "物流", "快递说好两天到，已经四天没动静了");

        assertEquals(1, written.size(), "只该写一张工单");
        assertNotNull(row.getComplaintNo());
        assertTrue(row.getComplaintNo().startsWith("CP"), "工单号应形如 CP…：" + row.getComplaintNo());
        assertEquals(ComplaintService.STATUS_PENDING, row.getStatus(), "新工单必须是待处理态");
        assertNull(row.getHandler(), "还没人接手，不该有处理人");
        assertNull(row.getHandleTime(), "还没人处理，不该有处理时间");
        assertEquals(USER, row.getUserId());
    }

    @Test
    @DisplayName("站51-12：同内容重复投诉 ⇒ 拒绝建单（模型重试一次就多一张工单）")
    void refusesDuplicateComplaint() {
        List<ComplaintDO> written = new ArrayList<>();
        ComplaintDO existing = complaint("CP202612100001", USER, "物流", "快递太慢了", "PENDING");
        ComplaintService svc = service(written, existing, null);

        ClientException e = assertThrows(ClientException.class,
                () -> svc.file(USER, "物流", "快递太慢了"));

        assertTrue(e.getMessage().contains("未重复建单"), "拒绝原因要说清：" + e.getMessage());
        assertEquals(0, written.size(), "重复投诉不该写第二张工单");
    }

    @Test
    @DisplayName("站51-13：查单只认自己的单，别人的单表现为「不存在」")
    void queryOnlySeesOwnComplaint() {
        ComplaintDO own = complaint("CP202612100001", USER, "物流", "快递太慢了", "PROCESSING");
        ComplaintService svc = service(new ArrayList<>(), null, own);

        assertEquals("CP202612100001", svc.queryByNo("CP202612100001", USER).getComplaintNo());

        ClientException e = assertThrows(ClientException.class,
                () -> svc.queryByNo("CP202612100001", "u-other"));
        assertTrue(e.getMessage().contains("投诉工单不存在"), "不区分「不存在」与「不是你的」：" + e.getMessage());
        assertFalse(e.getMessage().contains("u-other"), "不得回显别人的身份");
    }

    @Test
    @DisplayName("站51-14：状态文案 —— 处理中≠已解决，待处理≠已受理")
    void statusWordingDoesNotPromiseResolution() {
        ComplaintService svc = service(new ArrayList<>(), null, null);

        // ⚠️ 断言不能写成 contains("已解决") 为 false ——
        // 「不代表已解决」本身就含这四个字。要断的是「没有把工单说成已解决」，
        // 所以判据是：文案不以「已解决」开头，且明确带着否定前缀。
        String processing = svc.describeStatus(complaint("CP1", USER, "物流", "x", "PROCESSING"));
        assertTrue(processing.contains("不代表已解决"), "实际: " + processing);
        assertFalse(processing.startsWith("已解决"), "「处理中」不得被写成「已解决」: " + processing);

        String pending = svc.describeStatus(complaint("CP2", USER, "物流", "x", "PENDING"));
        assertTrue(pending.contains("不代表已受理或已解决"), "实际: " + pending);
        assertFalse(pending.startsWith("已解决"), "「待处理」不得被写成「已解决」: " + pending);

        assertEquals("已解决", svc.describeStatus(complaint("CP3", USER, "物流", "x", "RESOLVED")),
                "只有 RESOLVED 才允许直接说「已解决」");
    }

    @Test
    @DisplayName("站51-15：缺身份 ⇒ 拒绝，且一次都不写")
    void refusesWithoutIdentity() {
        List<ComplaintDO> written = new ArrayList<>();
        ComplaintService svc = service(written, null, null);

        assertThrows(ServiceException.class, () -> svc.file("  ", "物流", "快递太慢了"));
        assertThrows(ServiceException.class, () -> svc.queryByNo("CP202612100001", null));
        assertEquals(0, written.size(), "拿不到身份就不该写任何行");
    }

    @Test
    @DisplayName("站51-16：没有数据源 ⇒ 工具如实降级，不编造工单号")
    void toolDegradesHonestly() {
        ComplaintTools tools = new ComplaintTools(null);

        String out = tools.fileComplaint("物流", "快递太慢了", ctx(USER));

        assertTrue(out.contains("当前未接入"), "实际: " + out);
        assertFalse(out.contains("CP2"), "没有数据源时不得出现任何工单号: " + out);
    }

    @Test
    @DisplayName("站51-17：建单答复写明「登记 ≠ 已受理 ≠ 已解决」")
    void toolReplyDoesNotPromiseResolution() {
        List<ComplaintDO> written = new ArrayList<>();
        ComplaintTools tools = new ComplaintTools(service(written, null, null));

        String out = tools.fileComplaint("物流", "快递太慢了", ctx(USER));

        assertTrue(out.contains("投诉工单已登记"), "实际: " + out);
        assertTrue(out.contains("不代表已受理或已解决"), "受理≠解决 必须写进答复: " + out);
        assertFalse(out.contains("马上解决"), "不得承诺处理时限: " + out);
    }
}
