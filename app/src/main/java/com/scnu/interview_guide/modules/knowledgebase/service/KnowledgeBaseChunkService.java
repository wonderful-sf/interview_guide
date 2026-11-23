package com.scnu.interview_guide.modules.knowledgebase.service;

import com.scnu.interview_guide.infrastructure.ai.PythonAiClient;
import com.scnu.interview_guide.infrastructure.ai.PythonAiClient.SplitRequest;
import com.scnu.interview_guide.infrastructure.ai.VectorChunk;
import com.scnu.interview_guide.modules.knowledgebase.entity.KnowledgeBaseEntity;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.Assert;

import java.util.List;
import java.util.Objects;

/** 向 Python 提交已解析正文及当前分块策略。 */
@Service
@RequiredArgsConstructor
public class KnowledgeBaseChunkService {
    private final KnowledgeBaseChunkProperties properties;
    private final PythonAiClient pythonAi;

    /** 切分已保存文档；框架为每块生成独立 ID，并补充分块序号和总数。 */
    public List<VectorChunk> split(KnowledgeBaseEntity knowledgeBase) {
        Assert.notNull(knowledgeBase, "知识库文档不能为空");
        Assert.isTrue(knowledgeBase.getId() != null && knowledgeBase.getId() > 0,
                "知识库文档必须已保存并具有有效 ID");
        Assert.hasText(knowledgeBase.getDocumentText(), "知识库正文不能为空");

        return pythonAi.splitKnowledgeDocument(new SplitRequest(knowledgeBase.getId().toString(),
                Objects.requireNonNullElse(knowledgeBase.getName(), ""),
                Objects.requireNonNullElse(knowledgeBase.getOriginalFilename(), ""),
                knowledgeBase.getDocumentText(), properties.getChunkSize(), properties.getMinChunkSizeChars(),
                properties.getMinChunkLengthToEmbed(), properties.getMaxNumChunks(), properties.isKeepSeparator(),
                properties.getPunctuationMarks(), properties.getStrategyVersion()));
    }
}
