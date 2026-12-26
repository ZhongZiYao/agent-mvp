package com.example.mvp.knowledge.retrieval;

import io.agentscope.core.rag.model.Document;
import io.agentscope.core.rag.store.VDBStoreBase;
import io.agentscope.core.rag.store.dto.SearchDocumentDto;
import reactor.core.publisher.Mono;

import java.util.List;

/**
 * ★ 站 19：<b>向量库不可用时的降级桩</b>。
 *
 * <h3>为什么需要它</h3>
 * <p>【实测】框架的 {@code PgVectorStore#build()} 是<b>急连</b>的
 * （建表、{@code CREATE EXTENSION vector}、建索引都在构造里做），
 * 而且它抛的是<b>受检异常</b> ⇒ 直接抛出去会让<b>整个应用启动失败</b>。
 * 而本项目的纪律是「少一个外部依赖也能跑起来」——
 * PostgreSQL 暂时连不上时，应用要能起来（政策检索退回关键词直查）。</p>
 *
 * <p>⇒ 建库失败时返回本类：写入是空操作，<b>检索一律抛异常</b>
 * （⇒ 工具层据此判定「检索不可用」并降级，而不是把故障说成「没有这条政策」）。</p>
 */
public class UnavailableVectorStore implements VDBStoreBase {

    private final String reason;

    public UnavailableVectorStore(String reason) {
        this.reason = reason;
    }

    @Override
    public Mono<Void> add(List<Document> documents) {
        return Mono.empty();
    }

    @Override
    public Mono<List<Document>> search(SearchDocumentDto request) {
        return Mono.error(new IllegalStateException("向量库不可用：" + reason));
    }

    @Override
    public Mono<Boolean> delete(String id) {
        return Mono.just(Boolean.FALSE);
    }

    /** 与 {@code PgVectorStore} 对齐：它实现了 {@code AutoCloseable}，Bean 声明了 destroyMethod=close。 */
    public void close() {
        // 本来就没有连接 ⇒ 不用关
    }
}
