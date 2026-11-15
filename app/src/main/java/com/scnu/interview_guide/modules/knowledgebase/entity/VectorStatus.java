package com.scnu.interview_guide.modules.knowledgebase.entity;

/** 上传初始 NOT_INDEXED，向量入库成功为 COMPLETED；其他状态留待后台任务接入。 */
public enum VectorStatus {
    NOT_INDEXED, PENDING, PROCESSING, COMPLETED, FAILED
}
