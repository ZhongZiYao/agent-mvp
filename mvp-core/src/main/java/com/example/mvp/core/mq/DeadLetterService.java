package com.example.mvp.core.mq;

import com.example.mvp.core.common.ErrorCode;
import com.example.mvp.core.entity.DeadLetterDO;
import com.example.mvp.core.mapper.DeadLetterMapper;
import com.example.mvp.core.exception.ServiceException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

/**
 * ★ 站 68：<b>死信</b>（异步写侧失败的留痕）。
 *
 * <h3>为什么需要</h3>
 * <p>异步写侧（MQ 切块 / 入库）的失败由 MQ 自己重试 ⇒ 重试次数是<b>有限</b>的
 * ⇒ 重试耗尽后消息<b>就没了</b> ⇒ 而「上传了却没切块」这类故障如果没人知道，就永远是坏的。</p>
 *
 * <h3>★ 幂等口径</h3>
 * <p>同一条消息失败 N 次 ⇒ <b>只留一条 PENDING</b>（失败次数累加）⇒
 * 重试把表灌爆、或同一条失败被记成 N 条，都不行。</p>
 */
@Service
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class DeadLetterService {

    /** 窄接口：单测注入假实现，生产走 MyBatis。 */
    interface DeadLetterStore {
        void insert(DeadLetterDO row);

        DeadLetterDO findPending(String source, String payload);

        int bumpAttempts(Long id, String error);

        List<DeadLetterDO> listByStatus(String status, int limit);

        int markStatus(Long id, String status);
    }

    private final DeadLetterStore store;

    @Autowired
    public DeadLetterService(DeadLetterMapper mapper) {
        this(new DeadLetterStore() {
            @Override
            public void insert(DeadLetterDO row) {
                require();
                mapper.insert(row);
            }

            @Override
            public DeadLetterDO findPending(String source, String payload) {
                require();
                return mapper.findPending(source, payload);
            }

            @Override
            public int bumpAttempts(Long id, String error) {
                require();
                return mapper.bumpAttempts(id, error);
            }

            @Override
            public List<DeadLetterDO> listByStatus(String status, int limit) {
                require();
                return mapper.listByStatus(status, limit);
            }

            @Override
            public int markStatus(Long id, String status) {
                require();
                DeadLetterDO row = mapper.selectById(id);
                if (row == null) {
                    return 0;
                }
                row.setStatus(status);
                row.setUpdateTime(LocalDateTime.now());
                return mapper.updateById(row);
            }

            private void require() {
                if (mapper == null) {
                    throw new ServiceException(ErrorCode.INTERNAL_ERROR, "死信服务不可用（数据库未配置）");
                }
            }
        });
    }

    public DeadLetterService(DeadLetterStore store) {
        this.store = store;
    }

    /**
     * 记一条死信（幂等：同源同载荷只留一条 PENDING，失败次数累加）。
     *
     * @param source  来源（消费者 / 主题）
     * @param payload 原始载荷
     * @param error   失败原因
     */
    public void record(String source, String payload, String error) {
        if (source == null || source.isBlank()) {
            return;
        }
        String safePayload = payload == null ? "" : payload;
        DeadLetterDO existing = store.findPending(source, safePayload);
        if (existing != null) {
            store.bumpAttempts(existing.getId(), error == null ? "" : truncate(error));
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        DeadLetterDO row = new DeadLetterDO();
        row.setSource(source);
        row.setPayload(safePayload);
        row.setError(error == null ? "" : truncate(error));
        row.setAttempts(1);
        row.setStatus("PENDING");
        row.setCreateTime(now);
        row.setUpdateTime(now);
        store.insert(row);
    }

    /** 管理端：按状态列死信。 */
    public List<DeadLetterDO> list(String status, int limit) {
        return store.listByStatus(status == null || status.isBlank() ? "PENDING" : status,
                limit <= 0 ? 50 : Math.min(limit, 200));
    }

    /** 管理端：标记为已处理（IGNORED）。 */
    public boolean markIgnored(Long id) {
        return id != null && store.markStatus(id, "IGNORED") == 1;
    }

    private static String truncate(String text) {
        return text.length() > 500 ? text.substring(0, 500) : text;
    }
}
