package com.beat.pay.common;

import jakarta.validation.ConstraintViolationException;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BindException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/** 全局异常处理：统一输出 Result 包装 + 对应 HTTP 状态码 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(BizException.class)
    public ResponseEntity<Result<Object>> handleBiz(BizException e) {
        return build(e.getErrorCode(), e.getMessage(), e.getData());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Result<Object>> handleBodyInvalid(MethodArgumentNotValidException e) {
        return build(ErrorCode.INVALID_PARAM, fieldErrors(e), null);
    }

    @ExceptionHandler(BindException.class)
    public ResponseEntity<Result<Object>> handleBind(BindException e) {
        return build(ErrorCode.INVALID_PARAM, fieldErrors(e), null);
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<Result<Object>> handleConstraint(ConstraintViolationException e) {
        return build(ErrorCode.INVALID_PARAM, e.getMessage(), null);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<Result<Object>> handleTypeMismatch(MethodArgumentTypeMismatchException e) {
        return build(ErrorCode.INVALID_PARAM, "参数类型错误：" + e.getName(), null);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Result<Object>> handleNotReadable(HttpMessageNotReadableException e) {
        return build(ErrorCode.MALFORMED_BODY, null, null);
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<Result<Object>> handleMissingHeader(MissingRequestHeaderException e) {
        if (Constants.HEADER_IDEMPOTENCY_KEY.equalsIgnoreCase(e.getHeaderName())) {
            return build(ErrorCode.IDEMPOTENCY_KEY_REQUIRED, null, null);
        }
        return build(ErrorCode.INVALID_PARAM, "缺少请求头：" + e.getHeaderName(), null);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Result<Object>> handleOther(Exception e) {
        log.error("Unhandled exception", e);
        return build(ErrorCode.INTERNAL_ERROR, null, null);
    }
    @ExceptionHandler({NoResourceFoundException.class, NoHandlerFoundException.class})
    public ResponseEntity<Result<Object>> handleNotFound(Exception e) {
        return build(ErrorCode.NOT_FOUND, "接口不存在", null);
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<Result<Object>> handleMissingParam(MissingServletRequestParameterException e) {
        return build(ErrorCode.INVALID_PARAM, "缺少请求参数：" + e.getParameterName(), null);
    }

    @ExceptionHandler(MissingServletRequestPartException.class)
    public ResponseEntity<Result<Object>> handleMissingRequestPart(MissingServletRequestPartException e) {
        if ("file".equals(e.getRequestPartName())) {
            return build(ErrorCode.ATTACHMENT_INVALID, "缺少上传文件字段：file", null);
        }
        return build(ErrorCode.INVALID_PARAM, "缺少请求字段：" + e.getRequestPartName(), null);
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<Result<Object>> handleMaxUploadSizeExceeded(MaxUploadSizeExceededException e) {
        return build(ErrorCode.PAYLOAD_TOO_LARGE, "上传文件或请求大小超过限制", null);
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<Result<Object>> handleMethod(HttpRequestMethodNotSupportedException e) {
        return build(ErrorCode.INVALID_PARAM, "不支持的请求方法：" + e.getMethod(), null);
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<Result<Object>> handleMediaType(HttpMediaTypeNotSupportedException e) {
        return build(ErrorCode.INVALID_PARAM, "不支持的 Content-Type", null);
    }
    private static String fieldErrors(BindException e) {
        return e.getBindingResult().getFieldErrors().stream()
                .map(f -> f.getField() + " " + f.getDefaultMessage())
                .collect(Collectors.joining("; "));
    }

    private static ResponseEntity<Result<Object>> build(ErrorCode code, String message, Object data) {
        log.warn("请求失败 code={} message={}", code.getCode(), message != null ? message : code.getMessage());
        return ResponseEntity.status(code.getHttpStatus()).body(Result.fail(code, message, data));
    }

}
