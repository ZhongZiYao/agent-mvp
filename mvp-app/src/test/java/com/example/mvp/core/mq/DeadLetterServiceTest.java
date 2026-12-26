package com.example.mvp.core.mq;

import com.example.mvp.core.entity.DeadLetterDO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 68：<b>死信</b>的单测。
 *
 * <p>钉三个失效模式：失败要留痕 / 同源同载荷幂等（不能把表灌爆）/ 状态可流转。</p>
 */
class DeadLetterServiceTest {

    /** 假存储：按 id 维护。 */
    private static final class FakeStore implements DeadLetterService.DeadLetterStore {
        final List<DeadLetterDO> rows = new ArrayList<>();
        int bumps;

        @Override
        public void insert(DeadLetterDO row) {
            row.setId((long) rows.size() + 1);
            rows.add(row);
        }

        @Override
        public DeadLetterDO findPending(String source, String payload) {
            for (DeadLetterDO row : rows) {
                if (row.getSource().equals(source) && row.getPayload().equals(payload)
                        && "PENDING".equals(row.getStatus())) {
                    return row;
                }
            }
            return null;
        }

        @Override
        public int bumpAttempts(Long id, String error) {
            bumps++;
            for (DeadLetterDO row : rows) {
                if (row.getId().equals(id)) {
                    row.setAttempts(row.getAttempts() + 1);
                    row.setError(error);
                    return 1;
                }
            }
            return 0;
        }

        @Override
        public List<DeadLetterDO> listByStatus(String status, int limit) {
            List<DeadLetterDO> out = new ArrayList<>();
            for (DeadLetterDO row : rows) {
                if (row.getStatus().equals(status)) {
                    out.add(row);
                }
            }
            return out;
        }

        @Override
        public int markStatus(Long id, String status) {
            for (DeadLetterDO row : rows) {
                if (row.getId().equals(id)) {
                    row.setStatus(status);
                    return 1;
                }
            }
            return 0;
        }
    }

    @Test
    @DisplayName("站68-06：失败要留痕（一条 PENDING，带来源/载荷/原因）")
    void failureIsRecorded() {
        FakeStore store = new FakeStore();
        DeadLetterService service = new DeadLetterService(store);

        service.record("knowledge-chunk", "doc-1", "解析失败：文件损坏");

        assertEquals(1, store.rows.size());
        DeadLetterDO row = store.rows.get(0);
        assertEquals("knowledge-chunk", row.getSource());
        assertEquals("doc-1", row.getPayload());
        assertEquals("PENDING", row.getStatus());
        assertEquals(1, row.getAttempts());
        assertTrue(row.getError().contains("解析失败"));
    }

    @Test
    @DisplayName("站68-07：★ 同源同载荷幂等（重试 N 次只留一条，次数累加）")
    void repeatedFailureIsIdempotent() {
        FakeStore store = new FakeStore();
        DeadLetterService service = new DeadLetterService(store);

        service.record("knowledge-chunk", "doc-1", "第一次失败");
        service.record("knowledge-chunk", "doc-1", "第二次失败");
        service.record("knowledge-chunk", "doc-1", "第三次失败");

        assertEquals(1, store.rows.size(), "★ 同一条消息失败多次只留一条（不能把表灌爆）");
        assertEquals(3, store.rows.get(0).getAttempts(), "★ 失败次数要累加");
        assertEquals("第三次失败", store.rows.get(0).getError());
    }

    @Test
    @DisplayName("站68-08：状态可流转（管理端标记已处理）")
    void statusCanChange() {
        FakeStore store = new FakeStore();
        DeadLetterService service = new DeadLetterService(store);
        service.record("knowledge-chunk", "doc-1", "失败");

        assertEquals(1, service.list("PENDING", 10).size());
        assertTrue(service.markIgnored(1L));
        assertEquals(0, service.list("PENDING", 10).size());
        assertEquals(1, service.list("IGNORED", 10).size());
    }
}
