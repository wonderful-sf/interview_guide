package com.scnu.interview_guide.modules.knowledgebase.entity;

/** 未创建向量任务时使用 NOT_INDEXED；其余状态为后续接入保留，当前不写入。 */
public enum VectorStatus {
    NOT_INDEXED, PENDING, PROCESSING, COMPLETED, FAILED
}
