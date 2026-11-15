package com.scnu.interview_guide.common.constant;

import java.time.Duration;

/** 后台任务共用的消息字段与消费参数，简历队列名称保持兼容。 */
public final class AsyncTaskStreamConstants {
    public static final String RESUME_ANALYZE_STREAM_KEY = "resume:analyze:tasks";
    public static final String RESUME_ANALYZE_GROUP_NAME = "resume-analyze-group";
    public static final String RESUME_ANALYZE_CONSUMER_PREFIX = "resume-analyze-";
    public static final String FIELD_RESUME_ID = "resumeId";
    public static final String INTERVIEW_EVALUATE_STREAM_KEY = "interview:evaluate:tasks";
    public static final String INTERVIEW_EVALUATE_GROUP_NAME = "interview-evaluate-group";
    public static final String INTERVIEW_EVALUATE_CONSUMER_PREFIX = "interview-evaluate-";
    public static final String FIELD_SESSION_ID = "sessionId";
    public static final String KB_VECTORIZE_STREAM_KEY = "knowledgebase:vectorize:stream";
    public static final String KB_VECTORIZE_GROUP_NAME = "vectorize-group";
    public static final String KB_VECTORIZE_CONSUMER_PREFIX = "vectorize-consumer-";
    public static final String FIELD_KB_ID = "kbId";
    public static final String KB_QUESTION_GEN_STREAM_KEY = "knowledgebase:question-gen:stream";
    public static final String KB_QUESTION_GEN_GROUP_NAME = "question-gen-group";
    public static final String KB_QUESTION_GEN_CONSUMER_PREFIX = "question-gen-consumer-";
    public static final String FIELD_ATTEMPT_ID = "attemptId";
    public static final String FIELD_RETRY_COUNT = "retryCount";
    public static final int MAX_RETRY_COUNT = 3;
    // 模型分析同步执行，一次只取一条，避免后续消息在本地等待时被误回收。
    public static final int BATCH_SIZE = 1;
    public static final int PENDING_CLAIM_BATCH_SIZE = 10;
    public static final Duration POLL_TIMEOUT = Duration.ofSeconds(1);

    private AsyncTaskStreamConstants() {
    }
}
