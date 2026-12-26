package com.example.mvp.admin.ops;

import com.example.mvp.identity.mapper.AuditLogMapper;
import com.example.mvp.identity.mapper.ChatMessageMapper;
import com.example.mvp.identity.mapper.ChatSessionMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 101：<b>运营视角的对话数据</b>的口径。
 *
 * <h3>★ 钉的是三件事</h3>
 * <ol>
 *   <li><b>分页参数要夹取</b>（limit/offset 越界不能让接口被撑爆）；</li>
 *   <li><b>正文要截断</b>（用户原文可能含个人信息 ⇒ 不整篇搬运）；</li>
 *   <li><b>过滤条件要传下去</b>（空关键字 ⇒ 不加条件，别传空串去 like）。</li>
 * </ol>
 */
class AdminOpsServiceTest {

    private ChatSessionMapper sessionMapper;
    private ChatMessageMapper messageMapper;
    private AuditLogMapper auditLogMapper;
    private ConversationAdminService conversations;
    private DialogAuditService dialogAudit;

    @BeforeEach
    void setUp() {
        sessionMapper = Mockito.mock(ChatSessionMapper.class);
        messageMapper = Mockito.mock(ChatMessageMapper.class);
        auditLogMapper = Mockito.mock(AuditLogMapper.class);
        conversations = new ConversationAdminService(sessionMapper, messageMapper);
        dialogAudit = new DialogAuditService(auditLogMapper);
    }

    private static Map<String, Object> messageRow(String content) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("messageId", "m-1");
        row.put("role", "USER");
        row.put("content", content);
        return row;
    }

    @Test
    @DisplayName("★ 站101-01：★ 分页参数要夹取（limit≤0⇒20、>200⇒200、offset<0⇒0）")
    void pageParamsAreClamped() {
        Mockito.when(sessionMapper.adminPage(Mockito.anyInt(), Mockito.anyInt(), Mockito.any()))
                .thenReturn(List.of());
        Mockito.when(sessionMapper.countAdmin(Mockito.any())).thenReturn(0L);

        conversations.pageSessions(0, -5, null);
        conversations.pageSessions(9999, 0, null);
        ArgumentCaptor<Integer> limit = ArgumentCaptor.forClass(Integer.class);
        ArgumentCaptor<Integer> offset = ArgumentCaptor.forClass(Integer.class);
        Mockito.verify(sessionMapper, Mockito.times(2)).adminPage(limit.capture(), offset.capture(), Mockito.any());
        // ★ 两次调用分别是 (20, 0) 与 (200, 0)
        assertEquals(List.of(20, 200), limit.getAllValues());
        assertEquals(List.of(0, 0), offset.getAllValues());
    }

    @Test
    @DisplayName("★ 站101-02：★ 空关键字不传下去（别拿空串去 like）")
    void blankKeywordBecomesNull() {
        Mockito.when(sessionMapper.adminPage(Mockito.anyInt(), Mockito.anyInt(), Mockito.any()))
                .thenReturn(List.of());
        Mockito.when(sessionMapper.countAdmin(Mockito.any())).thenReturn(0L);

        conversations.pageSessions(20, 0, "   ");

        Mockito.verify(sessionMapper).adminPage(Mockito.anyInt(), Mockito.anyInt(), Mockito.isNull());
        Mockito.verify(sessionMapper).countAdmin(Mockito.isNull());
    }

    @Test
    @DisplayName("★ 站101-03：★ 超长正文要截断并标注（用户原文可能含个人信息）")
    void longContentIsTruncated() {
        String longText = "x".repeat(900);
        Mockito.when(messageMapper.adminPageBySession(Mockito.anyString(), Mockito.anyInt(), Mockito.anyInt()))
                .thenReturn(List.of(messageRow(longText)));
        Mockito.when(messageMapper.countBySession(Mockito.anyString())).thenReturn(1L);

        Map<String, Object> page = conversations.pageMessages("s-1", 50, 0);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) page.get("rows");
        assertEquals(ConversationAdminService.CONTENT_MAX_CHARS, String.valueOf(rows.get(0).get("content")).length());
        assertEquals(Boolean.TRUE, rows.get(0).get("truncated"));
    }

    @Test
    @DisplayName("★ 站101-04：短正文原样返回（不截断也不误标）")
    void shortContentKeepsAsIs() {
        Mockito.when(messageMapper.adminPageBySession(Mockito.anyString(), Mockito.anyInt(), Mockito.anyInt()))
                .thenReturn(List.of(messageRow("退款时效是几天？")));
        Mockito.when(messageMapper.countBySession(Mockito.anyString())).thenReturn(1L);

        Map<String, Object> page = conversations.pageMessages("s-1", 50, 0);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) page.get("rows");
        assertEquals("退款时效是几天？", rows.get(0).get("content"));
        assertEquals(Boolean.FALSE, rows.get(0).get("truncated"));
    }

    @Test
    @DisplayName("★ 站101-05：★ 口径要写明分母与轮次定义（看板式的纪律）")
    void pageStatesItsCaliber() {
        Mockito.when(sessionMapper.adminPage(Mockito.anyInt(), Mockito.anyInt(), Mockito.any()))
                .thenReturn(List.of());
        Mockito.when(sessionMapper.countAdmin(Mockito.any())).thenReturn(0L);

        Map<String, Object> page = conversations.pageSessions(20, 0, null);

        assertTrue(String.valueOf(page.get("口径")).contains("turns"));
        assertTrue(String.valueOf(page.get("口径")).contains("用户"));
    }

    @Test
    @DisplayName("★ 站101-06：★ 对话审计的细节也要截断（避免一大坨塞进页面）")
    void auditDetailIsTruncated() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", 1L);
        row.put("action", "TOOL_CALL");
        row.put("detail", "y".repeat(2000));
        Mockito.when(auditLogMapper.adminPage(Mockito.anyInt(), Mockito.anyInt(), Mockito.any(), Mockito.any()))
                .thenReturn(List.of(row));
        Mockito.when(auditLogMapper.countAdmin(Mockito.any(), Mockito.any())).thenReturn(1L);

        Map<String, Object> page = dialogAudit.page(20, 0, null, null);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) page.get("rows");
        assertEquals(DialogAuditService.DETAIL_MAX_CHARS, String.valueOf(rows.get(0).get("detail")).length());
        assertEquals(Boolean.TRUE, rows.get(0).get("truncated"));
        assertFalse(String.valueOf(page.get("口径")).isEmpty());
    }
}
