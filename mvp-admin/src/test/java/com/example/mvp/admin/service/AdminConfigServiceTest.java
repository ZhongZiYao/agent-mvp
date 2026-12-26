package com.example.mvp.admin.service;

import com.example.mvp.admin.mapper.AdminConfigMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * ★ 站 108：示例问题与查询词映射的维护规则。
 */
class AdminConfigServiceTest {

    private AdminConfigMapper mapper;
    private AdminConfigService service;

    @BeforeEach
    void setUp() {
        mapper = Mockito.mock(AdminConfigMapper.class);
        service = new AdminConfigService(mapper);
    }

    @Test
    @DisplayName("★ 站108-01：★ 来源词与目标词都不能为空")
    void blankTermsRejected() {
        assertThrows(RuntimeException.class,
                () -> service.saveQueryMapping(null, "退货", "", "exact", 100, true, null, "u-1"));
        assertThrows(RuntimeException.class,
                () -> service.saveQueryMapping(null, "", "退款", "exact", 100, true, null, "u-1"));
        Mockito.verify(mapper, Mockito.never()).insertQueryMapping(Mockito.any());
    }

    @Test
    @DisplayName("★ 站108-02：★ 有 id ⇒ 更新，没有 id ⇒ 新增（两条路不能混）")
    void updateAndInsertAreSeparate() {
        service.saveQueryMapping(null, "退货", "退款", "exact", 100, true, null, "u-1");
        Mockito.verify(mapper).insertQueryMapping(Mockito.any());

        service.saveQueryMapping(7L, "退货", "退款", "exact", 100, true, null, "u-1");
        Mockito.verify(mapper).updateQueryMapping(Mockito.argThat((Map<String, Object> row) ->
                Long.valueOf(7L).equals(row.get("id"))));
    }

    @Test
    @DisplayName("★ 站108-03：示例问题为空要被拒")
    void blankQuestionRejected() {
        assertThrows(RuntimeException.class,
                () -> service.saveSampleQuestion("  ", "refund", true, "u-1"));
    }
}
