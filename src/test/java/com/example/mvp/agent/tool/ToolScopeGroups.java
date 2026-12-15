package com.example.mvp.agent.tool;

import java.util.List;

/**
 * 测试用：全部业务组（与 {@code ToolScopeMiddleware.ALL_GROUPS} 同口径）。
 */
public final class ToolScopeGroups {

    public static final List<String> ALL = List.of(
            ToolGroups.BASE, ToolGroups.ORDER, ToolGroups.REFUND, ToolGroups.AFTER_SALE,
            ToolGroups.COMPLAINT, ToolGroups.MEMBER, ToolGroups.PRODUCT);

    private ToolScopeGroups() {
    }
}
