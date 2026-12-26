package com.example.mvp.core.persistence;

import com.baomidou.mybatisplus.extension.plugins.handler.TenantLineHandler;
import com.example.mvp.core.context.CurrentUserContext;
import com.example.mvp.core.context.UserScope;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.StringValue;

import java.util.Locale;
import java.util.Set;

/**
 * ★ 站 11 阶段 C6/C7：<b>DAO 层的用户范围过滤</b>。
 *
 * <h3>为什么复用 MyBatis-Plus 的 {@code TenantLineHandler}</h3>
 * <p>它本来就是「给每条 SQL 自动补一个范围条件」的机制（多租户场景），
 * 我们把租户列换成 {@code user_id} 就得到<b>用户级数据范围</b>。
 * 好处是<b>业务 SQL 根本不用写 where</b> ⇒ 新写的查询忘了加过滤条件也不会越权
 * （阶段 A 是「显式写 where」，靠人记得；这一层是「框架替你写」）。</p>
 *
 * <h3>⚠️ 白名单（C7）：不是所有表都该被过滤</h3>
 * <table border="1">
 *   <caption>忽略名单与理由</caption>
 *   <tr><th>表</th><th>为什么忽略</th></tr>
 *   <tr><td>{@code cs_user}</td>
 *       <td><b>账号表本身就是身份表</b>：它的查询都是「按身份查」
 *           （登录按用户名查、注册写入时还没有身份）⇒ 按身份过滤会把登录路径直接打死</td></tr>
 *   <tr><td>{@code cs_knowledge}</td>
 *       <td>知识库是<b>全局</b>的（售后政策对所有用户一致），没有 user_id 列</td></tr>
 *   <tr><td>{@code cs_knowledge_vector}</td>
 *       <td>同上（向量表也没有 user_id 列）</td></tr>
 * </table>
 *
 * <h3>★ 站 85：为什么这张名单要有一道【结构性守卫】</h3>
 * <p>同一个坑在站 28（知识文档）、站 70（知识缺口候选）、站 85（商品域）踩了<b>三次</b>：
 * 凡是<b>没有 user_id 列</b>的表，只要没进这份名单，租户拦截器就会给它自动补
 * {@code user_id = ?} ⇒ PG 报「column "user_id" does not exist」
 * ⇒ <b>该表的工具全线报错</b>，而错误正文在框架的事件里<b>看不到</b>
 * ⇒ 模型只能自己编一个解释（「商品库查询服务出现异常」）。</p>
 * <p>⇒ 守卫：{@code GlobalTableScopeTest} 扫全部实体，
 * 断言<b>凡是实体里没有 userId 字段的表，都在这份名单里</b>
 * ⇒ 第四次就不会发生。</p>
 *
 * <h3>⚠️ 身份缺失时必须失败</h3>
 * <p>{@link #getTenantId()} 用的是 {@link CurrentUserContext#require()} ——
 * 没有身份就抛异常，<b>绝不返回 null</b>。
 * 「不补过滤条件」等于「放开全表」⇒ 那才是真正的越权。</p>
 */
public class UserScopeLineHandler implements TenantLineHandler {

    /** 范围列名。 */
    public static final String COLUMN = "user_id";

    /** 忽略名单（小写比较）。 */
    private static final Set<String> IGNORED_TABLES = Set.of(
            "cs_user",              // 身份表：按身份查，不是按身份过滤
            "cs_knowledge",         // 全局知识库
            "cs_knowledge_vector",  // 全局向量库
            // ★ 站 28：知识文档表（上传侧管理记录）—— 知识库是全局的，
            //   按 user_id 过滤会让「A 上传的政策 B 查不到」。
            //   【实测】不加进白名单 ⇒ INSERT 被自动补上 user_id 列 ⇒ 该列不存在 ⇒ 上传直接报错。
            "cs_knowledge_document",
            // ★ 站 32 阶段二：长期记忆游标表 —— 主键就是 user_id，【没有 user_id 列】。
            //   与 cs_knowledge_document 同理：被自动补条件就会报「列不存在」。
            //   ⚠️ 注意【记忆表本身 cs_long_term_memory 不在白名单里】——
            //   让拦截器自动补 user_id ⇒ 用户隔离在 SQL 层自动生效（少一处手写 where）。
            "cs_long_term_memory_cursor",
            // ★ 站 70：知识缺口闭环的两张表 —— 知识缺口与候选规则是【全局】的
            //   （政策对所有用户一致 ⇒ 同一个问题没命中，对所有用户都是缺口）。
            //   ⚠️ cs_knowledge_candidate【没有 user_id 列】⇒ 不进名单 ⇒ INSERT 被自动补
            //     user_id ⇒ 报「column "user_id" does not exist」（★ 站 28 同款，
            //     站 70 又踩了一次）。
            //   ⚠️ cs_knowledge_gap 的 user_id 列只是【来源用户】的记录，不用于过滤
            //     ⇒ 同样进名单（否则管理端只看得到自己的缺口）。
            "cs_knowledge_gap",
            "cs_knowledge_candidate",
            // ★ 站 85：售前商品域的三张【全局】表 —— ★ 这是同一个坑的第三次。
            //   【实测】（站 84 的真机评测里撞到）：商品域工具【全线报错】，
            //   模型只能如实说「商品库查询服务目前出现异常」——
            //   而真实原因是 SQL 报「column "user_id" does not exist」。
            //   根因：这三张表【没有 user_id 列】，却被租户拦截器自动补了 user_id 条件。
            //   ⚠️ 与站 28（知识文档）、站 70（知识缺口候选）完全同款 ⇒ 第三次了。
            //   ⇒ 同一张表的另一种修法是给每个 Mapper 方法加 @InterceptorIgnore，
            //      但那是【逐方法】的 ⇒ 漏一个就又炸一次 ⇒ 统一进名单。
            "cs_product",             // 商品目录：全局公共数据（对所有用户一致）
            "cs_product_sku",         // 商品规格：同上
            "cs_coupon",              // 优惠活动模板：全局（用户持有的券在 cs_user_coupon）
            // ★ 站 85：死信表 —— 它【本来就没有 user_id 列】，
            //   而 DeadLetterMapper#findPending 【漏了】@InterceptorIgnore
            //   ⇒ 那条 SQL 一样会报「column "user_id" does not exist」。
            //   （另两个方法标了 ⇒ 掩盖了同一个坑，直到本站在真机上撞见商品域才顺手查出来。）
            "cs_dead_letter",
            // ★ 站 112：智能体是【全局配置表】（没有 user_id 语义）
            //   ⇒ 不进名单，租户拦截器会给它补 user_id 条件 ⇒ SQL 直接报错。
            "cs_agent",
            // ★ 站 113：技能（工具组）配置是【全局配置表】（没有 user_id 语义）
            "cs_tool_group_config",
            // ★ 站 114：技能手册是【全局资产】（没有 user_id 语义）
            "cs_skill");

    @Override
    public Expression getTenantId() {
        // ⚠️ require()：没有身份就抛异常 —— 绝不能返回 null（那等于不限制）
        return new StringValue(CurrentUserContext.require());
    }

    @Override
    public String getTenantIdColumn() {
        return COLUMN;
    }

    @Override
    public boolean ignoreTable(String tableName) {
        // ★ 显式跨范围作用域（管理视图 / 系统身份）⇒ 本次查询不做用户范围过滤。
        //   这是【作用域级】的表达，取代逐方法的 @InterceptorIgnore（漏一处不报错的问题）。
        if (UserScope.isCrossScope()) {
            return true;
        }
        return tableName != null && IGNORED_TABLES.contains(tableName.toLowerCase(Locale.ROOT));
    }
}
