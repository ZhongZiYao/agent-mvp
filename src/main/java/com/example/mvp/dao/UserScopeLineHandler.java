package com.example.mvp.dao;

import com.baomidou.mybatisplus.extension.plugins.handler.TenantLineHandler;
import com.example.mvp.security.CurrentUserContext;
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
            "cs_knowledge_candidate");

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
        return tableName != null && IGNORED_TABLES.contains(tableName.toLowerCase(Locale.ROOT));
    }
}
