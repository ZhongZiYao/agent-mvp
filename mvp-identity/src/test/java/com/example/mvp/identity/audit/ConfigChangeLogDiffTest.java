package com.example.mvp.identity.audit;

import com.example.mvp.identity.mapper.ConfigChangeLogMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 100：<b>带差异的审计写入</b>。
 *
 * <h3>★ 钉的是两条</h3>
 * <ol>
 *   <li><b>没有实质差异就不记</b>：运营点了保存但没改内容
 *       ⇒ 不该在审计里刷一条 ⇒ 否则「今天改了几次」会被噪声淹没；</li>
 *   <li><b>记的时候要把 before / after / diff 三样都写全</b>
 *       ⇒ 少一样，「哪一句被改了」就答不出来。</li>
 * </ol>
 */
class ConfigChangeLogDiffTest {

    private ConfigChangeLogMapper mapper;
    private ConfigChangeLogService service;

    @BeforeEach
    void setUp() {
        mapper = Mockito.mock(ConfigChangeLogMapper.class);
        service = new ConfigChangeLogService(mapper);
    }

    private static Map<String, Object> snapshot(String content) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("content", content);
        return item;
    }

    @Test
    @DisplayName("★ 站100-20：★ 没有实质变化 ⇒ 不写审计")
    void noChangeIsNotRecorded() {
        boolean recorded = service.recordWithDiff("u-1", ConfigChangeBizType.KNOWLEDGE_CHUNK,
                ConfigChangeOperation.UPDATE, "knowledge_chunk", "1",
                "改块", null, snapshot("一样的"), snapshot("一样的"));

        assertFalse(recorded, "没有差异 ⇒ 不该返回「记了」");
        Mockito.verify(mapper, Mockito.never()).insertChange(Mockito.any());
    }

    @Test
    @DisplayName("★ 站100-21：★ 有变化 ⇒ before / after / diff 三样都写进库")
    void changeRecordsSnapshotsAndDiff() {
        boolean recorded = service.recordWithDiff("u-1", ConfigChangeBizType.KNOWLEDGE_CHUNK,
                ConfigChangeOperation.UPDATE, "knowledge_chunk", "1",
                "改块", null, snapshot("7 天"), snapshot("15 天"));

        assertTrue(recorded);
        ArgumentCaptor<ConfigChangeLogDO> row = ArgumentCaptor.forClass(ConfigChangeLogDO.class);
        Mockito.verify(mapper).insertChange(row.capture());
        assertNotNull(row.getValue().getBeforeSnapshot());
        assertNotNull(row.getValue().getAfterSnapshot());
        assertNotNull(row.getValue().getChangeDiff());
        assertTrue(row.getValue().getChangeDiff().contains("/content"));
        assertEquals("u-1", row.getValue().getUserId());
    }

    @Test
    @DisplayName("★ 站100-22：★ 审计写失败不许影响主流程（改了政策要能用）")
    void writeFailureIsSwallowed() {
        Mockito.when(mapper.insertChange(Mockito.any())).thenThrow(new RuntimeException("db down"));

        boolean recorded = service.recordWithDiff("u-1", ConfigChangeBizType.KNOWLEDGE_CHUNK,
                ConfigChangeOperation.UPDATE, "knowledge_chunk", "1",
                "改块", null, snapshot("7 天"), snapshot("15 天"));

        assertFalse(recorded, "写失败 ⇒ 返回「没记上」，但不能抛出去");
    }
}
