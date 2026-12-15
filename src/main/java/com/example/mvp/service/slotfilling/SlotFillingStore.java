package com.example.mvp.service.slotfilling;

/**
 * 槽位进度的存取（站 50）。
 *
 * <p>生产走 MyBatis（落 {@code cs_slot_filling_progress}），单测走内存实现 ——
 * 与项目「测试零外部依赖」的纪律一致。</p>
 *
 * <p>⚠️ 所有方法都带 {@code userId}：进度是<b>用户级数据</b>，
 * 按 progressKey 裸查等于「拿到别人的会话号就能读别人的收集进度」（水平越权）。</p>
 */
public interface SlotFillingStore {

    /** 取进度；没有就返回 null。 */
    SlotFillingService.Progress find(String key, String userId);

    /** 保存进度（不存在则插入）。 */
    void save(String key, String userId, String sessionId, String formName, SlotFillingService.Progress progress);

    /** 删除进度。 */
    void delete(String key, String userId);
}
