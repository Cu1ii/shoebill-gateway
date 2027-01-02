package com.shoebill.common.web;

import com.shoebill.common.config.GatewayErrorCodes;
import jakarta.servlet.http.HttpServletRequest;
import java.sql.SQLException;
import java.time.format.DateTimeParseException;
import java.util.concurrent.TimeoutException;
import org.apache.ibatis.exceptions.PersistenceException;
import org.apache.rocketmq.client.apis.ClientException;
import org.redisson.client.RedisException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * 全局异常处理器，将控制器与网关链路抛出的异常统一映射为 {@link ApiErrorResponse} 和 6 位错误码。
 * 关键约定：业务异常按自身状态码与公开信息返回（401 且错误码为无效 API Key 时补充 {@code WWW-Authenticate: Bearer}）；
 * 参数错误、资源不存在及方法不支持按请求路径前缀 {@code /admin/api/} 区分管理端与普通网关错误码；
 * 外部依赖不可用（含包装异常链）统一 Fail-Closed 返回 503，未知异常返回 500，响应中不泄露内部异常堆栈或细节。
 */
@RestControllerAdvice
public class GlobalExceptionAdvice {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionAdvice.class);
    private static final String SERVICE_UNAVAILABLE_MSG =
            "Service temporarily unavailable, please try again later.";

    @ExceptionHandler(BizException.class)
    public ResponseEntity<ApiErrorResponse> handleBizException(BizException ex) {
        ApiErrorResponse body = (ex.getRemainingQuotaUsd() != null)
                ? ApiErrorResponse.insufficientQuota(
                        ex.getCode(), ex.getPublicMessage(), ex.getRemainingQuotaUsd(), ex.getResetTime())
                : ApiErrorResponse.of(ex.getCode(), ex.getPublicMessage());
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(ex.getHttpStatus());
        if (ex.getHttpStatus() == 401 && GatewayErrorCodes.INVALID_API_KEY.equals(ex.getCode())) {
            builder.header(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        }
        return builder.body(body);
    }

    @ExceptionHandler({
            HttpMessageNotReadableException.class,
            MethodArgumentTypeMismatchException.class,
            MissingServletRequestParameterException.class,
            DateTimeParseException.class
    })
    public ResponseEntity<ApiErrorResponse> handleBadInput(Exception ex, HttpServletRequest request) {
        String uri = request == null ? "" : request.getRequestURI();
        String code = uri.startsWith("/admin/api/")
                ? GatewayErrorCodes.ADMIN_INVALID_PARAM
                : GatewayErrorCodes.INVALID_REQUEST;
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiErrorResponse.of(code, "Malformed request payload or query parameters."));
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ApiErrorResponse> handleNotFound(HttpServletRequest request) {
        String uri = request == null ? "" : request.getRequestURI();
        String code = uri.startsWith("/admin/api/")
                ? GatewayErrorCodes.TARGET_NOT_FOUND
                : GatewayErrorCodes.MODEL_NOT_FOUND;
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(ApiErrorResponse.of(code, "Resource not found."));
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiErrorResponse> handleMethodNotSupported(HttpServletRequest request) {
        String uri = request == null ? "" : request.getRequestURI();
        String code = uri.startsWith("/admin/api/")
                ? GatewayErrorCodes.ADMIN_INVALID_PARAM
                : GatewayErrorCodes.INVALID_REQUEST;
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
                .body(ApiErrorResponse.of(code, "HTTP method not supported."));
    }

    @ExceptionHandler({
            RedisException.class,
            DataAccessException.class,
            SQLException.class,
            PersistenceException.class,
            ClientException.class,
            TimeoutException.class
    })
    public ResponseEntity<ApiErrorResponse> handleDependencyUnavailable(Exception ex) {
        log.error("Dependency unavailable, returning Fail-Closed 503", ex);
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(ApiErrorResponse.of(GatewayErrorCodes.DEPENDENCY_UNAVAILABLE, SERVICE_UNAVAILABLE_MSG));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiErrorResponse> handleUnknown(Exception ex) {
        if (DependencyExceptions.isDependencyUnavailable(ex)) {
            log.error("Wrapped dependency unavailable exception, returning Fail-Closed 503", ex);
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(ApiErrorResponse.of(GatewayErrorCodes.DEPENDENCY_UNAVAILABLE, SERVICE_UNAVAILABLE_MSG));
        }
        log.error("Unhandled internal exception", ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiErrorResponse.of(GatewayErrorCodes.INTERNAL_ERROR, "Internal server error."));
    }
}
