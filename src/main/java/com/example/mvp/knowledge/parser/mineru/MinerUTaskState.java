package com.example.mvp.knowledge.parser.mineru;

/**
 * ★ 站 30：<b>MinerU 任务状态</b>。
 *
 * <p>★ 参照 ragent 的 {@code core/parser/mineru/MinerUTaskState.java}（映射表逐字照搬）。</p>
 *
 * <p>与 MinerU 返回的 {@code state} 字段映射：</p>
 * <ul>
 *   <li>{@code waiting-file / pending / running / converting} ⇒ {@link #RUNNING}；</li>
 *   <li>{@code done} ⇒ {@link #DONE}；</li>
 *   <li>{@code failed} ⇒ {@link #FAILED}；</li>
 *   <li>认不出来的 ⇒ {@link #UNKNOWN}（<b>当作还在跑</b>继续轮询，不当成失败 ——
 *       MinerU 加了新状态名就让它多轮询几轮，比直接判失败强）。</li>
 * </ul>
 */
public enum MinerUTaskState {

    /** 排队中 / 解析中。 */
    RUNNING,
    /** 完成（结果 zip 已就绪）。 */
    DONE,
    /** 失败（{@code err_msg} 里有原因）。 */
    FAILED,
    /** 认不出来的状态。 */
    UNKNOWN;

    /** 从 MinerU 的 {@code state} 字段映射到枚举。 */
    public static MinerUTaskState parse(String raw) {
        if (raw == null) {
            return UNKNOWN;
        }
        return switch (raw.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "done", "success", "succeeded", "completed" -> DONE;
            case "failed", "fail", "error" -> FAILED;
            case "waiting-file", "pending", "running", "converting", "queueing", "queue" -> RUNNING;
            default -> UNKNOWN;
        };
    }
}
