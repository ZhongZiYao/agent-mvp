package com.example.mvp.identity.session;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.mvp.core.common.ErrorCode;
import com.example.mvp.identity.entity.BadcaseDO;
import com.example.mvp.identity.entity.ChatSatisfactionDO;
import com.example.mvp.identity.mapper.BadcaseMapper;
import com.example.mvp.identity.mapper.ChatSatisfactionMapper;
import com.example.mvp.core.exception.ServiceException;
import com.example.mvp.identity.session.ChatMessage;
import com.example.mvp.identity.session.ChatMessageStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

/**
 * ★ 站 68：<b>用户反馈闭环</b>（满意度 + 差评/坏案例）。
 *
 * <h3>它补的是差距表 B6 缺的那块</h3>
 * <p>站 50~67 把「用户 → 工具 → 答复」修干净了，但缺了<b>回头看</b>的能力：
 * 用户说「这条答得不对」时无处可落 ⇒ 改进没有输入。</p>
 *
 * <h3>★ 三条口径</h3>
 * <ol>
 *   <li><b>低分自动进坏案例</b>：{@code rating <= 2} ⇒ 同时写 {@code cs_badcase}
 *       ⇒ 坏案例不是「另一个入口」，而是「低分的副产物」⇒ 不会忘了填；</li>
 *   <li><b>问题与答复由服务端取</b>（从会话消息里取最后一问一答），
 *       <b>不信前端传的正文</b> ⇒ 否则任何人都能把任意文本塞进 badcase 表；</li>
 *   <li><b>会话归属校验</b>：该会话里必须有一条属于该用户的消息，
 *       否则拒绝 ⇒ 水平越权（别人的会话号不能提交反馈到自己的名下）。</li>
 * </ol>
 */
@Service
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class FeedbackService {

    /** 低分阈值：≤ 这个分数算坏案例。 */
    public static final int BAD_RATING = 2;

    /** 窄接口：单测注入假实现，生产走 MyBatis + 消息存储。 */
    interface FeedbackStore {
        void insertSatisfaction(ChatSatisfactionDO row);

        void insertBadcase(BadcaseDO row);

        List<ChatSatisfactionDO> listByUser(String userId, int limit);

        List<ChatSatisfactionDO> listAll(int limit);

        List<BadcaseDO> listBadcases(String status, int limit);

        List<ChatMessage> messagesOf(String sessionId, int limit);
    }

    private final FeedbackStore store;

    @Autowired
    public FeedbackService(ChatSatisfactionMapper satisfactionMapper, BadcaseMapper badcaseMapper,
                           ChatMessageStore messageStore) {
        this(new FeedbackStore() {
            @Override
            public void insertSatisfaction(ChatSatisfactionDO row) {
                require(satisfactionMapper, "满意度服务");
                satisfactionMapper.insert(row);
            }

            @Override
            public void insertBadcase(BadcaseDO row) {
                require(badcaseMapper, "差评服务");
                badcaseMapper.insert(row);
            }

            @Override
            public List<ChatSatisfactionDO> listByUser(String userId, int limit) {
                require(satisfactionMapper, "满意度服务");
                return satisfactionMapper.listByUser(userId, limit);
            }

            @Override
            public List<ChatSatisfactionDO> listAll(int limit) {
                require(satisfactionMapper, "满意度服务");
                return satisfactionMapper.listAll(limit);
            }

            @Override
            public List<BadcaseDO> listBadcases(String status, int limit) {
                require(badcaseMapper, "差评服务");
                return badcaseMapper.listByStatus(status, limit);
            }

            @Override
            public List<ChatMessage> messagesOf(String sessionId, int limit) {
                if (messageStore == null) {
                    throw new ServiceException(ErrorCode.INTERNAL_ERROR, "反馈服务不可用（数据库未配置）");
                }
                return messageStore.findBySession(sessionId, null, limit);
            }

            private void require(Object mapper, String what) {
                if (mapper == null) {
                    throw new ServiceException(ErrorCode.INTERNAL_ERROR, what + "不可用（数据库未配置）");
                }
            }
        });
    }

    public FeedbackService(FeedbackStore store) {
        this.store = store;
    }

    /** 提交结果：是否同时落了坏案例。 */
    public record Result(boolean recorded, boolean badcase) {
    }

    /**
     * 提交一条会话反馈。
     *
     * @param userId   打分的用户（来自鉴权，不信前端）
     * @param sessionId 会话号
     * @param rating   1~5 分
     * @param comment  文字意见（可空）
     * @param reason   原因标签（可空）
     */
    public Result submit(String userId, String sessionId, Integer rating, String comment, String reason) {
        if (userId == null || userId.isBlank()) {
            throw new ServiceException(ErrorCode.INTERNAL_ERROR, "无法确认当前用户身份，不能提交反馈");
        }
        if (sessionId == null || sessionId.isBlank()) {
            throw new ServiceException(ErrorCode.INVALID_PARAM, "请提供会话号");
        }
        if (rating == null || rating < 1 || rating > 5) {
            throw new ServiceException(ErrorCode.INVALID_PARAM, "评分必须是 1~5 之间的整数");
        }
        // ★ 归属校验：该会话里必须有一条【属于该用户的用户消息】（水平越权口径）
        // ⚠️ ★ 只看 USER 消息：助手消息也带 userId（它是这个用户的会话里的）⇒
        //   若把助手消息也算进归属，别人的会话只要有助手消息就会被判成「你的会话」
        //   ⇒ 越权提交反馈。（★ 这是站 68 的单测当场抓出来的缺陷。）
        List<ChatMessage> messages = store.messagesOf(sessionId, 50);
        boolean owns = messages != null && messages.stream()
                .anyMatch(m -> m != null && ChatMessage.ROLE_USER.equals(m.role()) && userId.equals(m.userId()));
        if (!owns) {
            // ★ 与「订单不存在」同一句话 ⇒ 不泄露这个会话是否存在
            throw new ServiceException(ErrorCode.INVALID_PARAM, "找不到该会话，或不属于当前账号");
        }

        LocalDateTime now = LocalDateTime.now();
        ChatSatisfactionDO satisfaction = new ChatSatisfactionDO();
        satisfaction.setSessionId(sessionId);
        satisfaction.setUserId(userId);
        satisfaction.setRating(rating);
        satisfaction.setComment(comment);
        satisfaction.setCreateTime(now);
        satisfaction.setUpdateTime(now);
        store.insertSatisfaction(satisfaction);

        boolean badcase = rating <= BAD_RATING;
        if (badcase) {
            BadcaseDO row = new BadcaseDO();
            row.setSessionId(sessionId);
            row.setUserId(userId);
            row.setRating(rating);
            row.setReason(reason);
            // ★ 问题与答复由服务端从会话消息里取（最后一问一答），不信前端
            row.setQuestion(lastQuestion(messages, userId));
            row.setAnswer(lastAnswer(messages));
            row.setStatus("OPEN");
            row.setCreateTime(now);
            row.setUpdateTime(now);
            store.insertBadcase(row);
        }
        return new Result(true, badcase);
    }

    /** 用户自己的评价列表。 */
    public List<ChatSatisfactionDO> listMine(String userId, int limit) {
        return store.listByUser(userId, cap(limit));
    }

    /** 管理端：全部评分（按时间倒序）。 */
    public List<ChatSatisfactionDO> listAll(int limit) {
        return store.listAll(cap(limit));
    }

    /** 管理端：坏案例列表。 */
    public List<BadcaseDO> listBadcases(String status, int limit) {
        return store.listBadcases(status == null || status.isBlank() ? "OPEN" : status, cap(limit));
    }

    /** 平均分（口径：只看有评分的会话；没有则 null）。 */
    public Double averageRating(List<ChatSatisfactionDO> rows) {
        if (rows == null || rows.isEmpty()) {
            return null;
        }
        double sum = 0;
        int count = 0;
        for (ChatSatisfactionDO row : rows) {
            if (row.getRating() != null) {
                sum += row.getRating();
                count++;
            }
        }
        return count == 0 ? null : Math.round(sum / count * 100.0) / 100.0;
    }

    private static String lastQuestion(List<ChatMessage> messages, String userId) {
        String out = null;
        for (ChatMessage m : messages) {
            if (m != null && "USER".equals(m.role()) && userId.equals(m.userId())) {
                out = m.content();
            }
        }
        return out;
    }

    private static String lastAnswer(List<ChatMessage> messages) {
        String out = null;
        for (ChatMessage m : messages) {
            if (m != null && "ASSISTANT".equals(m.role())) {
                out = m.content();
            }
        }
        return out;
    }

    private static int cap(int limit) {
        return limit <= 0 ? 50 : Math.min(limit, 200);
    }
}
