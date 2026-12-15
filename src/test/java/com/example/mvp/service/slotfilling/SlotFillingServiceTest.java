package com.example.mvp.service.slotfilling;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 50：槽位收集的跨轮推进（不依赖模型、不依赖数据库）。
 */
class SlotFillingServiceTest {

    /** 内存实现（单测零外部依赖）。 */
    private static final class MemoryStore implements SlotFillingStore {
        private final Map<String, SlotFillingService.Progress> data = new LinkedHashMap<>();

        @Override
        public SlotFillingService.Progress find(String key, String userId) {
            return data.get(key);
        }

        @Override
        public void save(String key, String userId, String sessionId, String formName,
                         SlotFillingService.Progress progress) {
            data.put(key, progress);
        }

        @Override
        public void delete(String key, String userId) {
            data.remove(key);
        }
    }

    @Test
    @DisplayName("站50-07：订单号用正则抽取，原因靠追问 —— 两轮收齐")
    void collectsOverTwoTurns() {
        SlotFillingService service = new SlotFillingService(new MemoryStore());

        SlotFillingService.SlotFillingResult first = service.submit(
                "s-1", "u-demo", SlotFillingService.FORM_REFUND, "我的订单 SO202612150001 想退");
        assertFalse(first.complete(), "还缺退款原因，不该收齐");
        assertEquals("SO202612150001", first.values().get("orderNo"), "订单号应被正则抽出");
        assertTrue(first.nextPrompt().contains("退款原因"), "应追问退款原因：" + first.nextPrompt());

        SlotFillingService.SlotFillingResult second = service.submit(
                "s-1", "u-demo", SlotFillingService.FORM_REFUND, "拍错了，不想要了");
        assertTrue(second.complete(), "两轮后应收齐");
        assertEquals("SO202612150001", second.values().get("orderNo"));
        assertEquals("拍错了，不想要了", second.values().get("reason"));
    }

    @Test
    @DisplayName("站50-08：进度跨轮保留（模型不靠对话历史记）")
    void progressPersistsAcrossTurns() {
        MemoryStore store = new MemoryStore();
        SlotFillingService service = new SlotFillingService(store);
        service.submit("s-2", "u-demo", SlotFillingService.FORM_REFUND, "SO202612150002");
        SlotFillingService.Progress peek = service.peek("s-2", "u-demo", SlotFillingService.FORM_REFUND);
        assertTrue(peek != null, "进度应落在 store 里");
        assertEquals("SO202612150002", peek.collected().get("orderNo"));
    }

    @Test
    @DisplayName("站50-09：上一轮追问的自由文本槽位，整句取值")
    void freeTextSlotTakesWholeSentence() {
        SlotFillingService service = new SlotFillingService(new MemoryStore());
        service.submit("s-3", "u-demo", SlotFillingService.FORM_REFUND, "SO202612150003");
        SlotFillingService.SlotFillingResult result = service.submit(
                "s-3", "u-demo", SlotFillingService.FORM_REFUND, "商品有质量问题");
        assertTrue(result.complete());
        assertEquals("商品有质量问题", result.values().get("reason"));
    }
}
