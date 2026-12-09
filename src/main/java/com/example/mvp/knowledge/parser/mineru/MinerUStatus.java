package com.example.mvp.knowledge.parser.mineru;

/**
 * ★ 站 30：<b>MinerU 任务状态快照</b>。
 *
 * <p>★ 参照 ragent 的 {@code core/parser/mineru/MinerUStatus.java}。</p>
 *
 * @param state        当前状态
 * @param zipUrl       结果 zip 的下载 URL（仅 {@link MinerUTaskState#DONE} 时非空）
 * @param errorMessage 失败原因（仅 {@link MinerUTaskState#FAILED} 时非空）
 */
public record MinerUStatus(
        MinerUTaskState state,
        String zipUrl,
        String errorMessage
) {

    /** 是否已完成（结果可下载）。 */
    public boolean completed() {
        return state == MinerUTaskState.DONE;
    }

    /** 是否已失败。 */
    public boolean failed() {
        return state == MinerUTaskState.FAILED;
    }
}
