package com.scnu.interview_guide.modules.knowledgebase.metrics;

import com.scnu.interview_guide.modules.knowledgebase.service.KnowledgeBaseQueryProperties;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;

/** 仅使用固定阶段和结果标签，不把问题、文档ID、供应商或异常消息写入指标。 */
@Component
public class RagMetrics {
    private final MeterRegistry registry;
    private final KnowledgeBaseQueryProperties properties;

    public RagMetrics(ObjectProvider<MeterRegistry> registries, KnowledgeBaseQueryProperties properties) {
        this.registry = registries.getIfAvailable();
        this.properties = properties;
    }

    /** 每次请求只记录一个最终结果，包括取消。 */
    public void recordRequest(String mode, String result) {
        if (enabled()) registry.counter("app.rag.requests", "mode", mode, "result", result).increment();
    }

    /** 记录改写、检索、生成及整轮耗时，单位由Micrometer处理。 */
    public void recordStageDuration(String stage, String result, long nanos) {
        if (enabled()) Timer.builder("app.rag.stage.duration").tag("stage", stage).tag("result", result)
                .publishPercentileHistogram().register(registry).record(Math.max(0, nanos), TimeUnit.NANOSECONDS);
    }

    /** 记录单路或融合的有效片段数。 */
    public void recordRetrievalHits(String variant, int hits) {
        if (enabled()) DistributionSummary.builder("app.rag.retrieval.hits").tag("variant", variant)
                .register(registry).record(hits);
    }

    /** 改写关闭、空回复、未变化和异常分别计数。 */
    public void recordRewriteFallback(String reason) {
        if (enabled()) registry.counter("app.rag.rewrite.fallbacks", "reason", reason).increment();
    }

    /** 无效请求和无命中属于拒答，基础设施异常不算无命中。 */
    public void recordRefusal(String reason) {
        if (enabled()) registry.counter("app.rag.refusals", "reason", reason).increment();
    }

    private boolean enabled() { return registry != null && properties.isMetricsEnabled(); }
}
