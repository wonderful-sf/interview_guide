package com.scnu.interview_guide.common.exception;

/** 所有入口统一使用原项目的限流业务码。 */
public class RateLimitExceededException extends BusinessException {
    public RateLimitExceededException() { super(ErrorCode.RATE_LIMIT_EXCEEDED); }
}
