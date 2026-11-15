package com.scnu.interview_guide.modules.knowledgebase;

import com.scnu.interview_guide.common.exception.BusinessException;
import org.springframework.http.codec.ServerSentEvent;

/** 两个RAG流式入口共用的线路编码；错误只输出固定文字和业务码。 */
final class RagStreamEvents {
    private RagStreamEvents() {}

    static ServerSentEvent<String> data(String chunk) {
        return ServerSentEvent.<String>builder().data(chunk.replace("\n", "\\n").replace("\r", "\\r")).build();
    }

    static ServerSentEvent<String> error(Throwable error) {
        int code = error instanceof BusinessException business ? business.getErrorCode().getCode() : 6004;
        String message = code == 400 ? "请选择已完成向量化的知识库，并检查问题和Embedding配置"
                : code == 404 ? "会话不存在" : "知识库回答生成失败，请稍后重试";
        return ServerSentEvent.<String>builder().event("error")
                .data("{\"code\":" + code + ",\"message\":\"" + message + "\"}").build();
    }
}
