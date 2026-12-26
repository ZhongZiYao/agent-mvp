package com.example.mvp.knowledge.retrieval;

import com.example.mvp.knowledge.entity.KnowledgePO;
import com.example.mvp.knowledge.management.KnowledgeService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * ★ 站 19：<b>启动时把政策灌进向量索引</b>。
 *
 * <h3>为什么放启动时</h3>
 * <p>向量表是<b>派生索引</b>（可从 {@code cs_knowledge} 重建）⇒
 * 启动时重建一次最省心：语料改了重启就同步，不会有「索引比语料旧」的漂移。
 * （代价是每次启动都要过一遍 embedding —— 本地模型下 12 条政策也就几秒。）</p>
 *
 * <h3>⚠️ 入库失败不许阻断启动</h3>
 * <p>embedding 服务（本地 Ollama）没起来时，入库会失败 ——
 * 那时应用要能照常起来，检索降级成关键词直查（工具层处理）。
 * <b>「少一个外部依赖也能跑」是本项目一贯的纪律。</b></p>
 */
@Component
@ConditionalOnProperty(name = {"mvp.rag.enabled", "mvp.datasource.enabled"},
        havingValue = "true")
public class KnowledgeIngestRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeIngestRunner.class);

    private final KnowledgeService knowledgeService;
    private final KnowledgeIngestService ingestService;

    public KnowledgeIngestRunner(KnowledgeService knowledgeService, KnowledgeIngestService ingestService) {
        this.knowledgeService = knowledgeService;
        this.ingestService = ingestService;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            List<KnowledgePO> policies = knowledgeService.listAll();
            if (policies.isEmpty()) {
                log.info("[rag] 政策库为空 —— 跳过向量索引构建");
                return;
            }
            int chunks = ingestService.ingest(policies);
            log.info("[rag] 向量索引就绪：{} 条政策 ⇒ {} 个分块", policies.size(), chunks);
        } catch (RuntimeException e) {
            // ★ fail-soft：不让应用起不来（检索降级到关键词直查）
            log.warn("[rag] 向量索引构建失败，检索将降级为关键词直查：{}", e.getMessage());
        }
    }
}
