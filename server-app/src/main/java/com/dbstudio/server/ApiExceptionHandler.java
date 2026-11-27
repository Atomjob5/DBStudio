package com.dbstudio.server;

import com.dbstudio.desktop.logging.SqlLogSupport;
import com.dbstudio.desktop.query.QueryRunner.QueryExecutionException;
import com.dbstudio.desktop.web.RpcException;
import java.util.Map;
import javax.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public final class ApiExceptionHandler {
    private static final Logger LOG = LoggerFactory.getLogger(ApiExceptionHandler.class);

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<Map<String, Object>> api(ApiException exception, HttpServletRequest request) {
        HttpStatus status = "UNAUTHORIZED".equals(exception.getCode()) ? HttpStatus.UNAUTHORIZED : HttpStatus.BAD_REQUEST;
        String safeMessage = SqlLogSupport.sanitizeMessage(exception.getMessage());
        LOG.warn("业务请求失败 code={} status={} message={}", exception.getCode(), status.value(),
                safeMessage);
        return ResponseEntity.status(status).body(ApiPayloads.map("code", exception.getCode(),
                "message", safeMessage, "details", exception.getDetails(),
                "requestId", request.getAttribute(LocalRequestFilter.REQUEST_ID)));
    }

    @ExceptionHandler(RpcException.class)
    public ResponseEntity<Map<String, Object>> rpc(RpcException exception, HttpServletRequest request) {
        String safeMessage = SqlLogSupport.sanitizeMessage(exception.getMessage());
        LOG.warn("RPC请求失败 code={} message={}", exception.code(), safeMessage);
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(ApiPayloads.map("code", exception.code(),
                "message", safeMessage, "details", exception.details(),
                "requestId", request.getAttribute(LocalRequestFilter.REQUEST_ID)));
    }

    @ExceptionHandler(QueryExecutionException.class)
    public ResponseEntity<Map<String, Object>> queryExecution(QueryExecutionException exception,
                                                              HttpServletRequest request) {
        String safeMessage = SqlLogSupport.sanitizeMessage(exception.getMessage());
        LOG.warn("SQL执行请求失败 message={}", safeMessage);
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(ApiPayloads.map(
                "code", "QUERY_EXECUTION_FAILED", "message", safeMessage,
                "requestId", request.getAttribute(LocalRequestFilter.REQUEST_ID)));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> unexpected(Exception exception, HttpServletRequest request) {
        String requestId = String.valueOf(request.getAttribute(LocalRequestFilter.REQUEST_ID));
        LOG.error("DBStudio请求处理失败 requestId={}", requestId, exception);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(ApiPayloads.map(
                "code", "INTERNAL_ERROR", "message", "操作失败，请查看本地日志中的请求编号",
                "requestId", requestId));
    }
}
