package com.scnu.interview_guide.common.exception;

import lombok.Getter;
@Getter
public class BusinessException extends RuntimeException {
    private final ErrorCode errorCode;

    public BusinessException(ErrorCode errorCode) {
        this(errorCode, errorCode.getMessage());
    }

    public BusinessException(ErrorCode errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }
    public BusinessException(String message) {
        this(ErrorCode.BAD_REQUEST, message);
    }
}
