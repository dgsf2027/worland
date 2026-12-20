package top.aole.rent.modules.cofix;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import javax.servlet.http.HttpServletRequest;
import java.util.Map;

/**
 * 最高优先级兜底 /v1/cofix/** 在路由匹配阶段（HandlerMethod 绑定前）抛出的 405/406 异常，
 * 避免落入 GlobalExceptionHandler 被吞成 HTTP 200 {code: 500}。
 * 非共修路径原样重抛，由 Spring 默认异常解析器处理。
 */
@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice
public class CofixBridgeExceptionAdvice {

    static boolean isCofixPath(HttpServletRequest req) {
        if (req == null) return false;
        String path = req.getServletPath();
        if (path == null || path.isEmpty()) {
            path = req.getRequestURI();
            String ctx = req.getContextPath();
            if (ctx != null && !ctx.isEmpty() && path != null && path.startsWith(ctx)) {
                path = path.substring(ctx.length());
            }
        }
        return path != null && ("/v1/cofix".equals(path) || path.startsWith("/v1/cofix/"));
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<Map<String, Object>> handleMethodNotSupported(
            HttpRequestMethodNotSupportedException ex, HttpServletRequest req)
            throws HttpRequestMethodNotSupportedException {
        if (!isCofixPath(req)) {
            throw ex;
        }
        return CofixBridgeController.errorEnvelope(405, "METHOD_NOT_ALLOWED", "不支持该请求方法");
    }

    @ExceptionHandler(org.springframework.web.HttpMediaTypeNotAcceptableException.class)
    public ResponseEntity<String> handleNotAcceptable(
            org.springframework.web.HttpMediaTypeNotAcceptableException ex, HttpServletRequest req)
            throws org.springframework.web.HttpMediaTypeNotAcceptableException {
        if (!isCofixPath(req)) {
            throw ex;
        }
        return ResponseEntity.status(406)
                .contentType(MediaType.TEXT_PLAIN)
                .body("{\"code\":\"NOT_ACCEPTABLE\",\"message\":\"仅支持 application/json 响应\"}");
    }
}
