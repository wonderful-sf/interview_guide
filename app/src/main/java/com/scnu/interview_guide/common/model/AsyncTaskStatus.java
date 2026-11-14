package com.scnu.interview_guide.common.model;

/**
 * 异步任务状态
 */
public enum AsyncTaskStatus {
    /**
     * 待处理 - 任务已创建，等待处理
     */
    PENDING,

    /**
     * 处理中 - 任务正在执行
     */
    PROCESSING,

    /**
     * 成功 - 任务执行成功
     */
    COMPLETED,

    /**
     * 失败 - 任务执行失败
     */
    FAILED
}
