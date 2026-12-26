package com.example.mvp.identity.audit;

import com.example.mvp.identity.mapper.ConfigChangeLogMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 97：<b>配置变更审计</b>的写入与查询。
 */
class ConfigChangeLogServiceTest {

    @Test
    @DisplayName("★ 站97-01：★ 记一条变更 ⇒ 字段对得上（谁 / 什么类别 / 什么操作 / 改了什么）")
    void recordWritesTheFacts() {
        ConfigChangeLogMapper mapper = Mockito.mock(ConfigChangeLogMapper.class);
        ConfigChangeLogService service = new ConfigChangeLogService(mapper);

        service.record("alice", ConfigChangeBizType.KNOWLEDGE, ConfigChangeOperation.DELETE,
                "knowledge_document", "doc-1", "删除文档《退款政策》", "{\"size\":1024}");

        ArgumentCaptor<ConfigChangeLogDO> captor = ArgumentCaptor.forClass(ConfigChangeLogDO.class);
        Mockito.verify(mapper).insertChange(captor.capture());
        ConfigChangeLogDO row = captor.getValue();
        assertEquals("alice", row.getUserId());
        assertEquals("KNOWLEDGE", row.getBizType());
        assertEquals("DELETE", row.getOperation());
        assertEquals("knowledge_document", row.getTargetType());
        assertEquals("doc-1", row.getTargetId());
        assertEquals("删除文档《退款政策》", row.getSummary());
        assertEquals("{\"size\":1024}", row.getDetail());
    }

    @Test
    @DisplayName("★ 站97-02：★ 审计写失败【不许影响主流程】（改了政策要能用，审计写失败不该把政策改失败）")
    void auditFailureDoesNotBreakTheCaller() {
        ConfigChangeLogMapper mapper = Mockito.mock(ConfigChangeLogMapper.class);
        Mockito.when(mapper.insertChange(Mockito.any())).thenThrow(new RuntimeException("库挂了"));
        ConfigChangeLogService service = new ConfigChangeLogService(mapper);

        // ★ 不抛异常即通过
        service.record("bob", ConfigChangeBizType.KNOWLEDGE, ConfigChangeOperation.CREATE,
                "knowledge_document", "doc-2", "上传", null);
    }

    @Test
    @DisplayName("★ 站97-03：★ 缺操作人时记成 unknown（不许因为没人名就丢这条审计）")
    void missingUserFallsBackToUnknown() {
        ConfigChangeLogMapper mapper = Mockito.mock(ConfigChangeLogMapper.class);
        ConfigChangeLogService service = new ConfigChangeLogService(mapper);

        service.record("  ", ConfigChangeBizType.TOOL, ConfigChangeOperation.UPDATE,
                "tool_group", "g1", "改了工具面", null);

        ArgumentCaptor<ConfigChangeLogDO> captor = ArgumentCaptor.forClass(ConfigChangeLogDO.class);
        Mockito.verify(mapper).insertChange(captor.capture());
        assertEquals("unknown", captor.getValue().getUserId());
    }

    @Test
    @DisplayName("★ 站97-04：★ 摘要超长要截断（列宽有限，不许直接写爆）")
    void longSummaryIsTruncated() {
        ConfigChangeLogMapper mapper = Mockito.mock(ConfigChangeLogMapper.class);
        ConfigChangeLogService service = new ConfigChangeLogService(mapper);

        service.record("alice", ConfigChangeBizType.PROMPT, ConfigChangeOperation.UPDATE,
                "snippet", "s1", "x".repeat(900), null);

        ArgumentCaptor<ConfigChangeLogDO> captor = ArgumentCaptor.forClass(ConfigChangeLogDO.class);
        Mockito.verify(mapper).insertChange(captor.capture());
        assertTrue(captor.getValue().getSummary().length() <= 501,
                "★ 摘要必须截断到列宽内：" + captor.getValue().getSummary().length());
    }

    @Test
    @DisplayName("★ 站97-05：★ 分页：每页条数有上限、偏移不为负、口径写清分母")
    void pageIsBoundedAndLabelled() {
        ConfigChangeLogMapper mapper = Mockito.mock(ConfigChangeLogMapper.class);
        Mockito.when(mapper.page(Mockito.anyInt(), Mockito.anyInt(), Mockito.any(), Mockito.any()))
                .thenReturn(List.of());
        Mockito.when(mapper.count(Mockito.any(), Mockito.any())).thenReturn(0L);
        ConfigChangeLogService service = new ConfigChangeLogService(mapper);

        var out = service.page(9999, -5, "", "  ");

        ArgumentCaptor<Integer> limit = ArgumentCaptor.forClass(Integer.class);
        ArgumentCaptor<Integer> offset = ArgumentCaptor.forClass(Integer.class);
        Mockito.verify(mapper).page(limit.capture(), offset.capture(), Mockito.any(), Mockito.any());
        assertEquals(200, limit.getValue(), "★ 每页上限 200");
        assertEquals(0, offset.getValue(), "★ 负偏移归零");
        assertNotNull(out.get("口径"));
        assertTrue(String.valueOf(out.get("口径")).contains("分母"), "★ 口径必须写清分母");
    }
}
