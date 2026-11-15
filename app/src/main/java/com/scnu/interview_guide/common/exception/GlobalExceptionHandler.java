package com.scnu.interview_guide.common.exception;

import com.scnu.interview_guide.common.log.ErrorLogSanitizer;
import com.scnu.interview_guide.common.result.Result;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.support.DefaultMessageSourceResolvable;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.BindException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.stream.Collectors;

@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    /** 限流发生在流启动之前；明确返回 JSON，避免 SSE 内容协商导致错误提示丢失。 */
    @ExceptionHandler(RateLimitExceededException.class)
    public ResponseEntity<Result<Void>> handleRateLimit(RateLimitExceededException e) {
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON)
                .body(Result.error(e.getErrorCode().getCode(), e.getMessage()));
    }

    /**
     * 处理业务异常
     */
    @ExceptionHandler(BusinessException.class)
    public Result<Void> handleBusinessException(BusinessException e) {
        return Result.error(e.getErrorCode().getCode(), e.getMessage());
    }

    /** multipart 超出全局上限时返回明确的参数错误。 */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public Result<Void> handleUploadSize(MaxUploadSizeExceededException e) {
        return Result.error(ErrorCode.BAD_REQUEST.getCode(), "上传文件超过大小限制，单个文档最多50MB");
    }

    /** 上传请求缺少 file 等必需字段时返回参数错误。 */
    @ExceptionHandler(MissingServletRequestPartException.class)
    public Result<Void> handleMissingPart(MissingServletRequestPartException e) {
        return Result.error(ErrorCode.BAD_REQUEST.getCode(), "上传请求缺少字段：" + e.getRequestPartName());
    }
    /**
     * 处理参数验证异常
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public Result<Void> handleValidationException(
            MethodArgumentNotValidException e) {

        String message = e.getBindingResult()
                .getFieldErrors()
                .stream()
                .map(DefaultMessageSourceResolvable::getDefaultMessage)
                .collect(Collectors.joining("，"));


        return Result.error(ErrorCode.BAD_REQUEST.getCode(), message);
    }
    /**
     * 处理请求体格式错误异常
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public Result<Void> handleMessageNotReadable(
            HttpMessageNotReadableException e) {

        return Result.error(
                ErrorCode.BAD_REQUEST.getCode(),
                "请求体格式错误，请检查 JSON 和字段类型，面试时间示例：2026-12-01T14:00:00"
        );
    }
    /**
     * 处理参数类型不匹配异常
     */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public Result<Void> handleTypeMismatch(
            MethodArgumentTypeMismatchException e) {

        return Result.error(
                ErrorCode.BAD_REQUEST.getCode(),
                "参数 " + e.getName() + " 的类型或格式不正确"
        );
    }

    /**
     * 处理参数绑定异常
     */
    @ExceptionHandler(BindException.class)
    public Result<Void> handleBindException(BindException e) {
        String message = e.getBindingResult()
                .getFieldErrors()
                .stream()
                .map(DefaultMessageSourceResolvable::getDefaultMessage)
                .collect(Collectors.joining("，"));

        return Result.error(ErrorCode.BAD_REQUEST.getCode(), message);
    }

    /**
     * 处理非法参数异常
     */
    @ExceptionHandler(IllegalArgumentException.class)
    public Result<Void> handleIllegalArgumentException(IllegalArgumentException e) {
        return Result.error(ErrorCode.BAD_REQUEST.getCode(), e.getMessage());
    }

    /**
     * 处理接口不存在异常
     */
    @ExceptionHandler(NoResourceFoundException.class)
    public Result<Void> handleNoResourceFoundException(NoResourceFoundException e) {
        return Result.error(ErrorCode.NOT_FOUND.getCode(), "API 接口不存在");
    }

    /**
     * 处理请求方法不支持异常
     */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public Result<Void> handleMethodNotSupported(
            HttpRequestMethodNotSupportedException e) {

        return Result.error(
                ErrorCode.METHOD_NOT_ALLOWED.getCode(),
                "请求方法不支持：" + e.getMethod()
        );
    }

    /**
     * 处理其他未捕获的异常
     */
    @ExceptionHandler(Exception.class)
    public Result<Void> handleException(Exception e) {
        log.error(
                "系统异常: {}",
                ErrorLogSanitizer.summarize(e),
                ErrorLogSanitizer.forLogging(e)
        );

        return Result.error(
                ErrorCode.INTERNAL_ERROR.getCode(),
                "系统繁忙，请稍后重试"
        );
    }
}
