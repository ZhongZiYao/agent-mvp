package com.example.mvp.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.mvp.common.ErrorCode;
import com.example.mvp.dao.entity.KnowledgePO;
import com.example.mvp.dao.mapper.KnowledgeMapper;
import com.example.mvp.exception.ClientException;
import com.example.mvp.exception.ServiceException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * ★ 站 14：知识库（政策）查询服务 —— 工具 {@code search_policy} 的业务实现。
 *
 * <p><b>走关键词/分类匹配，不是向量检索</b>：站 14 拍板的口径是
 * 「退款政策这类规则问题先用知识库表直查」（结果确定、可解释、零外部依赖）；
 * RAG 路线另议。</p>
 *
 * <p><b>为什么这张表不需要用户范围</b>：售后政策对所有用户一致、也没有 user_id 列，
 * 它在 {@code UserScopeLineHandler} 的白名单里。</p>
 *
 * <p><b>⚠️ LIMIT 的写法</b>：用 {@code .last("LIMIT " + n)}，而 {@code n} 在本类里
 * <b>先被夹到 1~5 的 int</b> 再拼接 —— 拼进去的是数字不是用户输入，不存在注入面。</p>
 */
@Service
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class KnowledgeService {

    /** 查询端口 —— 生产走 MyBatis-Plus，单测给假实现。 */
    interface KnowledgeQuery {

        /**
         * 按关键词（标题或正文）+ 可选分类查政策片段。
         *
         * @param keyword  关键词；为空表示不过滤
         * @param category 分类；为空表示不限
         * @param limit    最多返回几条（1~5）
         */
        List<KnowledgePO> search(String keyword, String category, int limit);

        /**
         * ★ 站 19：列出全部政策片段 —— <b>向量入库时要用</b>（把整份语料灌进索引）。
         *
         * <p>做成 default 方法：站 11 那些 lambda 构造的测试实现不用跟着改
         * （与 {@code OrderService.OrderQuery#list} 同一个套路）。</p>
         */
        default List<KnowledgePO> list() {
            return List.of();
        }
    }

    private final KnowledgeQuery query;

    @Autowired
    public KnowledgeService(KnowledgeMapper mapper) {
        this(new KnowledgeQuery() {
            @Override
            public List<KnowledgePO> search(String keyword, String category, int limit) {
                if (mapper == null) {
                    throw new ServiceException(ErrorCode.INTERNAL_ERROR, "知识库服务不可用（数据库未配置）");
                }
                LambdaQueryWrapper<KnowledgePO> wrapper = new LambdaQueryWrapper<KnowledgePO>()
                        .orderByAsc(KnowledgePO::getId)
                        .last("LIMIT " + limit);
                if (keyword != null && !keyword.isBlank()) {
                    wrapper.and(w -> w.like(KnowledgePO::getTitle, keyword)
                            .or().like(KnowledgePO::getContent, keyword));
                }
                if (category != null && !category.isBlank()) {
                    wrapper.eq(KnowledgePO::getCategory, category);
                }
                return mapper.selectList(wrapper);
            }

            @Override
            public List<KnowledgePO> list() {
                if (mapper == null) {
                    throw new ServiceException(ErrorCode.INTERNAL_ERROR, "知识库服务不可用（数据库未配置）");
                }
                return mapper.selectList(new LambdaQueryWrapper<KnowledgePO>()
                        .orderByAsc(KnowledgePO::getId));
            }
        });
    }

    /** 单测用：直接给一个查询实现。 */
    KnowledgeService(KnowledgeQuery query) {
        this.query = query;
    }

    /**
     * 查政策片段。
     *
     * @param keyword  关键词（可为空：为空时按分类列全部）
     * @param category 分类（可为空）
     * @param limit    最多几条（<b>会被夹到 1~5</b>）
     * @return 政策片段；<b>查不到时返回空列表</b>（由工具决定怎么跟用户说）
     * @throws ClientException 关键词与分类同时为空 —— 那不叫检索，叫「把库倒出来」
     */
    public List<KnowledgePO> searchPolicy(String keyword, String category, int limit) {
        String k = keyword == null ? null : keyword.trim();
        String c = category == null ? null : category.trim();
        if ((k == null || k.isEmpty()) && (c == null || c.isEmpty())) {
            throw new ClientException(ErrorCode.INVALID_PARAM,
                    "关键词与分类不能同时为空，请至少给一个（例如 关键词=退款 或 分类=退货）");
        }
        int safeLimit = Math.max(1, Math.min(limit, 5));
        return query.search(k, c, safeLimit);
    }

    /**
     * ★ 站 19：<b>列出全部政策片段</b> —— 向量入库时用（把整份语料灌进索引）。
     *
     * @return 全部片段（按 id 升序）
     */
    public List<KnowledgePO> listAll() {
        return query.list();
    }
}
