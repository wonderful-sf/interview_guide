package com.scnu.interview_guide.modules.knowledgebase.service;

import com.scnu.interview_guide.modules.knowledgebase.entity.KnowledgeBaseEntity;
import org.springframework.ai.document.Document;
import org.springframework.ai.transformer.splitter.TextSplitter;
import org.springframework.stereotype.Service;
import org.springframework.util.Assert;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 将已解析正文转换为带来源信息的分块，不访问数据库或模型。 */
@Service
public class KnowledgeBaseChunkService {
    private final TextSplitter textSplitter;
    private final String strategyVersion;

    public KnowledgeBaseChunkService(KnowledgeBaseChunkProperties properties) {
        this.textSplitter = properties.createTextSplitter();
        this.strategyVersion = properties.getStrategyVersion();
    }

    /** 切分已保存文档；框架为每块生成独立 ID，并补充分块序号和总数。 */
    public List<Document> split(KnowledgeBaseEntity knowledgeBase) {
        Assert.notNull(knowledgeBase, "知识库文档不能为空");
        Assert.isTrue(knowledgeBase.getId() != null && knowledgeBase.getId() > 0,
                "知识库文档必须已保存并具有有效 ID");
        Assert.hasText(knowledgeBase.getDocumentText(), "知识库正文不能为空");

        Map<String, Object> metadata = Map.of(
                "source_kb_id", knowledgeBase.getId().toString(),
                "source_name", Objects.requireNonNullElse(knowledgeBase.getName(), ""),
                "source_filename", Objects.requireNonNullElse(knowledgeBase.getOriginalFilename(), ""),
                "chunk_strategy", strategyVersion);
        return textSplitter.apply(List.of(new Document(knowledgeBase.getDocumentText(), metadata)));
    }
}
