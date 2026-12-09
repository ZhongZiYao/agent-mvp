package com.example.mvp.knowledge.parser.mineru;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * ★ 站 30：<b>MinerU 轮询执行器</b>（轮询到 done / 失败 / 超时）。
 *
 * <p>★ 参照 ragent 的 {@code core/parser/mineru/MinerUPollingExecutor.java}：
 * 同样是「共享调度线程跑轮询、调用线程阻塞等结果」的形状。</p>
 *
 * <h3>★ 与 ragent 的差异</h3>
 * <ul>
 *   <li>ragent 用 4 线程调度池 + 分布式信号量跨实例限流；本项目只有单实例、
 *       没有 Redisson ⇒ <b>一个守护单线程调度器</b>即可（轮询本身是 IO 等待，不吃 CPU）；</li>
 *   <li>ragent 的 {@code submitAndAwait} 返回 {@code CompletableFuture} 让调用方自己 get；
 *       本项目收成一个 {@link #awaitCompletion(String)} —— 调用方只有一个（解析器），
 *       多暴露一层 Future 只是把「超时怎么处理」的决策推给每个调用点。</li>
 * </ul>
 *
 * <h3>超时</h3>
 * <p>默认 300 秒（{@code mvp.mineru.timeout-seconds}）。<b>超时抛异常，不返回半成品</b> ——
 * 半成品（还在跑的任务）入库等于把垃圾写进知识库。</p>
 */
public class MinerUPollingExecutor {

    private static final Logger log = LoggerFactory.getLogger(MinerUPollingExecutor.class);

    /** 轮询间隔下限（毫秒）：配置写 0 或 1 秒时也不至于把 MinerU 打爆。 */
    private static final long MIN_INTERVAL_MILLIS = 100L;

    /** 业务等待超时之外，多给 30 秒给调度与收尾。 */
    private static final long GRACE_MILLIS = 30_000L;

    private final MinerUClient client;
    private final MinerUProperties properties;
    private final ScheduledExecutorService scheduler;

    public MinerUPollingExecutor(MinerUClient client, MinerUProperties properties) {
        this.client = client;
        this.properties = properties;
        this.scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "mineru-poll");
            // 守护线程：不拖住 JVM 退出
            thread.setDaemon(true);
            return thread;
        });
    }

    /**
     * 阻塞等待任务完成。
     *
     * @param batchId MinerU 分配的 batch_id
     * @return 完成时的状态快照（含结果 zip 的下载 URL）
     * @throws IllegalStateException 任务失败 / 超时 / 轮询持续异常
     */
    public MinerUStatus awaitCompletion(String batchId) {
        if (batchId == null || batchId.isBlank()) {
            throw new IllegalArgumentException("batchId 不能为空");
        }
        long timeoutMillis = Math.max(1, properties.getTimeoutSeconds()) * 1000L;
        long deadlineNanos = System.nanoTime() + timeoutMillis * 1_000_000L;
        long intervalMillis = Math.max(MIN_INTERVAL_MILLIS, properties.getPollIntervalSeconds() * 1000L);

        CompletableFuture<MinerUStatus> future = new CompletableFuture<>();
        // ★ 首次延迟 0 ⇒ 立刻轮询一次（远端已经跑完了就不用白等一个间隔）
        ScheduledFuture<?> pollTask = scheduler.scheduleAtFixedRate(
                () -> pollOnce(batchId, future, deadlineNanos),
                0L, intervalMillis, TimeUnit.MILLISECONDS);
        try {
            return future.get(timeoutMillis + GRACE_MILLIS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new IllegalStateException("MinerU 解析超时（>" + properties.getTimeoutSeconds() + "s）batchId=" + batchId, e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new IllegalStateException("MinerU 轮询异常 batchId=" + batchId + ": " + cause.getMessage(), cause);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("MinerU 轮询被中断 batchId=" + batchId, e);
        } finally {
            pollTask.cancel(false);
        }
    }

    /**
     * ★ 站 30：<b>Agent 轻量 API</b>的阻塞等待（与精准模式同一套节奏，只是查的接口不同）。
     *
     * @param taskId MinerU 轻量 API 的任务 id
     * @return 完成时的状态快照（含 Markdown 地址）
     */
    public MinerUAgentStatus awaitAgentCompletion(String taskId) {
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("taskId 不能为空");
        }
        long timeoutMillis = Math.max(1, properties.getTimeoutSeconds()) * 1000L;
        long deadlineNanos = System.nanoTime() + timeoutMillis * 1_000_000L;
        long intervalMillis = Math.max(MIN_INTERVAL_MILLIS, properties.getPollIntervalSeconds() * 1000L);

        CompletableFuture<MinerUAgentStatus> future = new CompletableFuture<>();
        ScheduledFuture<?> pollTask = scheduler.scheduleAtFixedRate(
                () -> pollAgentOnce(taskId, future, deadlineNanos),
                0L, intervalMillis, TimeUnit.MILLISECONDS);
        try {
            return future.get(timeoutMillis + GRACE_MILLIS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new IllegalStateException("MinerU 解析超时（>" + properties.getTimeoutSeconds() + "s）taskId=" + taskId, e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new IllegalStateException("MinerU 轮询异常 taskId=" + taskId + ": " + cause.getMessage(), cause);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("MinerU 轮询被中断 taskId=" + taskId, e);
        } finally {
            pollTask.cancel(false);
        }
    }

    /** Agent 轻量 API 的一轮轮询。 */
    private void pollAgentOnce(String taskId, CompletableFuture<MinerUAgentStatus> future, long deadlineNanos) {
        if (future.isDone()) {
            return;
        }
        try {
            MinerUAgentStatus status = client.queryAgentResult(taskId);
            if (status.completed()) {
                future.complete(status);
            } else if (status.failed()) {
                future.completeExceptionally(new IllegalStateException(
                        "MinerU 任务失败 taskId=" + taskId + " err=" + status.errorMessage()));
            } else if (System.nanoTime() > deadlineNanos) {
                future.completeExceptionally(new IllegalStateException("MinerU 解析超时 taskId=" + taskId));
            }
        } catch (Exception e) {
            log.warn("[knowledge] MinerU 轻量 API 轮询临时异常 taskId={}: {}", taskId, e.getMessage());
            if (System.nanoTime() > deadlineNanos) {
                future.completeExceptionally(new IllegalStateException(
                        "MinerU 轮询持续失败到超时 taskId=" + taskId + ": " + e.getMessage(), e));
            }
        }
    }

    /** 一轮轮询。瞬时网络异常不终止任务，等下一轮重试；超时由 deadline 兜底。 */
    private void pollOnce(String batchId, CompletableFuture<MinerUStatus> future, long deadlineNanos) {
        if (future.isDone()) {
            return;
        }
        try {
            MinerUStatus status = client.queryResult(batchId);
            if (status.completed()) {
                future.complete(status);
            } else if (status.failed()) {
                future.completeExceptionally(new IllegalStateException(
                        "MinerU 任务失败 batchId=" + batchId + " err=" + status.errorMessage()));
            } else if (System.nanoTime() > deadlineNanos) {
                future.completeExceptionally(new IllegalStateException(
                        "MinerU 解析超时 batchId=" + batchId));
            }
        } catch (Exception e) {
            log.warn("[knowledge] MinerU 轮询临时异常 batchId={}: {}", batchId, e.getMessage());
            if (System.nanoTime() > deadlineNanos) {
                future.completeExceptionally(new IllegalStateException(
                        "MinerU 轮询持续失败到超时 batchId=" + batchId + ": " + e.getMessage(), e));
            }
        }
    }

    /** 停机（释放调度线程）。 */
    public void shutdown() {
        scheduler.shutdownNow();
    }
}
