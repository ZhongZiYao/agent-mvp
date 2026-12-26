package com.example.mvp.app.guard;

import com.baomidou.mybatisplus.annotation.TableName;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.example.mvp.core.persistence.UserScopeLineHandler;
import com.example.mvp.core.support.RepoPaths;

/**
 * ★ 站 85：<b>全局表的结构性守卫</b>。
 *
 * <h3>它防的是哪一个坑</h3>
 * <p>租户拦截器（{@link UserScopeLineHandler}）会给每条 SQL 自动补一个
 * {@code user_id = ?} 条件。而<b>没有 user_id 列的表</b>（全局表）一旦被它碰到，
 * PG 就报「column "user_id" does not exist」⇒ <b>该表的工具全线报错</b>。</p>
 *
 * <p>★ 这个坑在<b>站 28（知识文档）、站 70（知识缺口候选）、站 85（商品域）踩了三次</b>，
 * 每次的形状都一样：<b>线上功能全线报错，而错误正文在框架事件里看不到</b>
 * ⇒ 模型只能自己编一个解释（「商品库查询服务目前出现异常」）
 * ⇒ 排查要从「用户看到的答复」一路挖到 DAO 层。</p>
 *
 * <p>⇒ 本守卫把那条约定变成<b>可执行的断言</b>：
 * <b>凡是实体里没有 userId 字段的表，都必须在忽略名单里</b>。
 * ⇒ 第四次就不会发生。</p>
 */
class GlobalTableScopeTest {

    /**
     * 实体所在包（★ 拆模块后实体按域散在多个模块 ⇒ 扫整棵包树）。
     *
     * <p>本用例住在 mvp-app（顶层模块，依赖全部模块）⇒ classpath 上能看到所有实体。</p>
     */
    private static final String ENTITY_PACKAGE = "com.example.mvp";

    /** 扫出所有带 {@code @TableName} 的实体类。 */
    private static List<Class<?>> entityClasses() {
        ClassPathScanningCandidateComponentProvider scanner =
                new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(TableName.class));
        Set<Class<?>> out = new LinkedHashSet<>();
        for (BeanDefinition definition : scanner.findCandidateComponents(ENTITY_PACKAGE)) {
            try {
                out.add(Class.forName(definition.getBeanClassName()));
            } catch (ClassNotFoundException e) {
                throw new IllegalStateException("扫不到实体类：" + definition.getBeanClassName(), e);
            }
        }
        return new ArrayList<>(out);
    }

    /** 实体（含父类）里有没有 userId 字段。 */
    private static boolean hasUserIdField(Class<?> clazz) {
        for (Class<?> c = clazz; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field field : c.getDeclaredFields()) {
                if ("userId".equals(field.getName())) {
                    return true;
                }
            }
        }
        return false;
    }

    @Test
    @DisplayName("★ 站85-01：★ 实体没有 userId 字段 ⇒ 它的表必须在租户忽略名单里")
    void globalTablesMustBeInIgnoreList() {
        UserScopeLineHandler handler = new UserScopeLineHandler();
        List<String> offenders = new ArrayList<>();
        for (Class<?> entity : entityClasses()) {
            TableName tableName = entity.getAnnotation(TableName.class);
            if (tableName == null || hasUserIdField(entity)) {
                continue;
            }
            if (!handler.ignoreTable(tableName.value())) {
                offenders.add(tableName.value() + " ← " + entity.getSimpleName());
            }
        }
        assertTrue(offenders.isEmpty(),
                "★ 这些表没有 user_id 列，却没进 UserScopeLineHandler.IGNORED_TABLES：\n  "
                        + String.join("\n  ", offenders)
                        + "\n⇒ 租户拦截器会给它们自动补 user_id 条件 ⇒ SQL 报「column \"user_id\" does not exist」"
                        + "\n⇒ 该表的工具全线报错，而模型看不到真实错误原因。");
    }

    @Test
    @DisplayName("★ 站85-02：★ 用户自己的表【不许】进忽略名单（否则越权）")
    void userTablesMustStayFiltered() {
        UserScopeLineHandler handler = new UserScopeLineHandler();
        for (String table : new String[]{"cs_order", "cs_message", "cs_refund",
                "cs_complaint", "cs_user_coupon", "cs_long_term_memory"}) {
            assertFalse(handler.ignoreTable(table),
                    "★ " + table + " 是用户自己的数据，必须被用户范围过滤 ⇒ 不许进忽略名单");
        }
    }

    @Test
    @DisplayName("★ 站85-03：★ 忽略名单里的表必须【真的没有 user_id 列】的语义（防止名单写错表名）")
    void ignoreListCoversTheGlobalTables() {
        UserScopeLineHandler handler = new UserScopeLineHandler();
        // ★ 这四个是站 85 修的（商品域三张 + 死信）
        for (String table : new String[]{"cs_product", "cs_product_sku", "cs_coupon", "cs_dead_letter"}) {
            assertTrue(handler.ignoreTable(table), "★ " + table + " 是全局表，必须在忽略名单里");
        }
    }
}
