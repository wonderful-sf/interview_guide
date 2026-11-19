package com.scnu.interview_guide.common.exception;

import lombok.AllArgsConstructor;
import lombok.Getter;

@Getter
@AllArgsConstructor
public enum ErrorCode {
    // ========== 通用错误 1xxx ==========
    BAD_REQUEST(400, "请求参数错误"),
    UNAUTHORIZED(401, "请先登录"),
    FORBIDDEN(403, "当前身份无权访问"),
    NOT_FOUND(404, "资源不存在"),
    METHOD_NOT_ALLOWED(405, "请求方法不支持"),
    INTERNAL_ERROR(500, "服务内部错误"),
    // ========== 简历错误 2xxx ==========
    RESUME_NOT_FOUND(2001, "简历不存在"),
    RESUME_PARSE_FAILED(2002, "简历解析失败"),
    RESUME_UPLOAD_FAILED(2003, "简历上传失败"),
    RESUME_ANALYSIS_FAILED(2004, "简历分析失败"),
    RESUME_ANALYSIS_NOT_FOUND(2008, "简历分析结果不存在"),
    // ========== 面试模块错误 3xxx ==========
    INTERVIEW_SESSION_NOT_FOUND(3001, "面试会话不存在"),
    INTERVIEW_QUESTION_NOT_FOUND(3002, "面试题目不存在"),
    INTERVIEW_QUESTION_GENERATION_FAILED(3003, "面试出题失败"),
    INTERVIEW_EVALUATION_FAILED(3004, "面试评估失败"),
    INTERVIEW_NOT_COMPLETED(3005, "面试尚未完成"),
    INTERVIEW_ALREADY_COMPLETED(3006, "面试已结束"),
    INTERVIEW_REPORT_NOT_READY(3007, "面试报告尚未生成"),
    INTERVIEW_QUESTION_INSUFFICIENT(3009, "符合条件的面试问题不足"),
    // ========== 文件存储错误 4xxx ==========
    STORAGE_UPLOAD_FAILED(4001, "文件上传失败"),
    STORAGE_DOWNLOAD_FAILED(4002, "文件下载失败"),
    STORAGE_DELETE_FAILED(4003, "文件删除失败"),
    // ========== 报告导出错误 5xxx ==========
    EXPORT_PDF_FAILED(5001, "PDF导出失败"),
    // ========== 知识库错误 6xxx ==========
    KNOWLEDGE_BASE_NOT_FOUND(6001, "知识库不存在"),
    KNOWLEDGE_BASE_PARSE_FAILED(6002, "知识库解析失败"),
    KNOWLEDGE_BASE_QUERY_FAILED(6004, "知识库查询失败"),
    KNOWLEDGE_BASE_VECTORIZATION_FAILED(6006, "知识库向量化失败"),
    // ========== 限流错误 8xxx ==========
    RATE_LIMIT_EXCEEDED(8001, "请求过于频繁，请稍后再试"),
    // ========== 面试日程错误 9xxx ==========
    INTERVIEW_SCHEDULE_NOT_FOUND(9001, "面试日程不存在"),
    PROVIDER_NOT_FOUND(11001, "LLM Provider不存在"),
    PROVIDER_ALREADY_EXISTS(11002, "LLM Provider已存在"),
    PROVIDER_CONFIG_READ_FAILED(11004, "读取Provider配置失败"),
    PROVIDER_CONFIG_WRITE_FAILED(11005, "写入Provider配置失败"),
    PROVIDER_DEFAULT_CANNOT_DELETE(11007, "默认Provider不可删除");

    private final Integer code;
    private final String message;
}
