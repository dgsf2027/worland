package top.aole.rent.modules.cofix;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import top.aole.rent.common.auth.UserContextFilter;

import javax.servlet.http.HttpServletRequest;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 租赁公司 · 曜石科技 共修指挥台同源桥接控制器（/api/v1/cofix/**）。
 *
 * <p>安全与边界要点：
 * 1. 所有端点首先调用 {@link #requireClaims(HttpServletRequest)} 校验经 {@link UserContextFilter}
 *    Bearer JWT 验签并回源账号表确认启用后写入的 {@code VERIFIED_AUTH_ATTR}（占位头 X-User-* 永不放行）；
 * 2. 所有 POST 端点不使用 {@code @RequestBody Map}，而是在鉴权之后按端点上限有界读取输入流
 *    （{@code /api/tickets} 上限 12 MiB，其余控制类接口上限 64 KiB），同时检查 {@code Content-Length}
 *    与实际流式字节数（覆盖 chunked），在不降低全局 1GB 供应商考察附件上传限制的前提下杜绝 OOM DoS；
 * 3. 异常一律返回真实 HTTP 4xx/5xx + 规范 JSON 错误信封，不被 {@code GlobalExceptionHandler} 吞为 HTTP 200。
 */
@Slf4j
@RestController
@RequestMapping("/v1/cofix")
public class CofixBridgeController {

    public static final int MAX_TICKET_BODY_BYTES = 12 * 1024 * 1024;
    public static final int MAX_SMALL_BODY_BYTES = 64 * 1024;

    private final CofixBridgeService bridge;
    private final ObjectMapper mapper;

    public CofixBridgeController(CofixBridgeService bridge, ObjectMapper mapper) {
        this.bridge = bridge;
        this.mapper = mapper;
    }

    @GetMapping("/status")
    public ResponseEntity<Map<String, Object>> status(HttpServletRequest req) {
        requireClaims(req);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(bridge.getStatus());
    }

    @PostMapping("/api/triage/preview")
    public ResponseEntity<Map<String, Object>> preview(HttpServletRequest req) throws HttpMediaTypeNotSupportedException {
        UserContextFilter.VerifiedAuth actor = requireClaims(req);
        Map<String, Object> body = readBoundedJsonObject(req, MAX_SMALL_BODY_BYTES, false);
        return ResponseEntity.ok(bridge.previewTriage(actor, body));
    }

    @PostMapping("/api/tickets")
    public ResponseEntity<Map<String, Object>> createTicket(HttpServletRequest req) throws HttpMediaTypeNotSupportedException {
        UserContextFilter.VerifiedAuth actor = requireClaims(req);
        Map<String, Object> body = readBoundedJsonObject(req, MAX_TICKET_BODY_BYTES, false);
        Map<String, Object> result = bridge.createTicket(actor, body);
        int statusCode = Boolean.TRUE.equals(result.get("deduplicated")) ? 200 : 201;
        return ResponseEntity.status(statusCode).cacheControl(CacheControl.noStore()).body(result);
    }

    @GetMapping("/api/tickets/mine")
    public ResponseEntity<Map<String, Object>> listMine(
            HttpServletRequest req,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "limit", required = false) String limitRaw) {
        UserContextFilter.VerifiedAuth actor = requireClaims(req);
        Integer limit = parseOptionalInt(limitRaw);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(bridge.listMine(actor, status, limit));
    }

    @GetMapping("/api/tickets/{code}")
    public ResponseEntity<Map<String, Object>> getTicket(
            HttpServletRequest req,
            @PathVariable("code") String code) {
        UserContextFilter.VerifiedAuth actor = requireClaims(req);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(bridge.getTicket(actor, code));
    }

    @PostMapping("/api/tickets/{code}/confirm")
    public ResponseEntity<Map<String, Object>> confirm(
            HttpServletRequest req,
            @PathVariable("code") String code) throws HttpMediaTypeNotSupportedException {
        UserContextFilter.VerifiedAuth actor = requireClaims(req);
        Map<String, Object> body = readBoundedJsonObject(req, MAX_SMALL_BODY_BYTES, true);
        return ResponseEntity.ok(bridge.confirmTicket(actor, code, body));
    }

    @PostMapping("/api/tickets/{code}/reject")
    public ResponseEntity<Map<String, Object>> reject(
            HttpServletRequest req,
            @PathVariable("code") String code) throws HttpMediaTypeNotSupportedException {
        UserContextFilter.VerifiedAuth actor = requireClaims(req);
        Map<String, Object> body = readBoundedJsonObject(req, MAX_SMALL_BODY_BYTES, false);
        return ResponseEntity.ok(bridge.rejectTicket(actor, code, body));
    }

    @PostMapping("/api/tickets/{code}/reopen")
    public ResponseEntity<Map<String, Object>> reopen(
            HttpServletRequest req,
            @PathVariable("code") String code) throws HttpMediaTypeNotSupportedException {
        UserContextFilter.VerifiedAuth actor = requireClaims(req);
        Map<String, Object> body = readBoundedJsonObject(req, MAX_SMALL_BODY_BYTES, false);
        return ResponseEntity.ok(bridge.reopenTicket(actor, code, body));
    }

    @ExceptionHandler(CofixBridgeException.class)
    public ResponseEntity<Map<String, Object>> handleCofixError(CofixBridgeException ex) {
        return errorEnvelope(ex.getStatus(), ex.getCode(), ex.getMessage());
    }

    @ExceptionHandler({MethodArgumentTypeMismatchException.class, MissingServletRequestParameterException.class})
    public ResponseEntity<Map<String, Object>> handleBadParams(Exception ex) {
        return errorEnvelope(400, "INVALID_INPUT", "请求参数格式不正确");
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<Map<String, Object>> handleMediaType(HttpMediaTypeNotSupportedException ex) {
        return errorEnvelope(415, "UNSUPPORTED_MEDIA_TYPE", "仅支持 application/json 请求体");
    }

    @ExceptionHandler(org.springframework.web.HttpMediaTypeNotAcceptableException.class)
    public ResponseEntity<String> handleNotAcceptable(org.springframework.web.HttpMediaTypeNotAcceptableException ex) {
        return ResponseEntity.status(406)
                .contentType(MediaType.TEXT_PLAIN)
                .body("{\"code\":\"NOT_ACCEPTABLE\",\"message\":\"仅支持 application/json 响应\"}");
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> handleFallback(Exception ex) {
        log.error("共修桥接未预期异常", ex);
        return errorEnvelope(500, "COFIX_INTERNAL_ERROR", "共修服务处理异常，请稍后再试");
    }

    static ResponseEntity<Map<String, Object>> errorEnvelope(int status, String code, String message) {
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("code", code);
        body.put("error", message);
        body.put("message", message);
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(body);
    }

    private Integer parseOptionalInt(String raw) {
        if (raw == null || raw.trim().isEmpty()) return null;
        try {
            return Integer.valueOf(raw.trim());
        } catch (NumberFormatException ex) {
            throw new CofixBridgeException(400, "INVALID_INPUT", "请求参数格式不正确");
        }
    }

    private Map<String, Object> readBoundedJsonObject(HttpServletRequest req, int maxBytes, boolean allowEmpty)
            throws HttpMediaTypeNotSupportedException {
        String contentType = req.getContentType();
        if (contentType != null && !contentType.trim().isEmpty()) {
            String lower = contentType.toLowerCase(Locale.ROOT);
            int semi = lower.indexOf(';');
            String mime = (semi >= 0 ? lower.substring(0, semi) : lower).trim();
            if (!"application/json".equals(mime) && !mime.endsWith("+json")) {
                throw new HttpMediaTypeNotSupportedException(contentType);
            }
        }
        long declaredLen = req.getContentLengthLong();
        String clHeader = req.getHeader("Content-Length");
        if (clHeader != null && !clHeader.trim().isEmpty()) {
            try {
                declaredLen = Math.max(declaredLen, Long.parseLong(clHeader.trim()));
            } catch (NumberFormatException ignored) {
            }
        }
        if (declaredLen > maxBytes) {
            throw new CofixBridgeException(413, "PAYLOAD_TOO_LARGE", "提交内容或截图体积超过限制，请精简后重试");
        }
        byte[] rawBytes;
        try {
            rawBytes = readStreamBounded(req.getInputStream(), maxBytes);
        } catch (CofixBridgeException ex) {
            throw ex;
        } catch (IOException ex) {
            if (isPayloadTooLarge(ex)) {
                throw new CofixBridgeException(413, "PAYLOAD_TOO_LARGE", "提交内容或截图体积超过限制，请精简后重试");
            }
            throw new CofixBridgeException(400, "INVALID_JSON", "请求体读取失败");
        }
        String text = new String(rawBytes, StandardCharsets.UTF_8).trim();
        if (text.isEmpty()) {
            if (allowEmpty) return Collections.emptyMap();
            throw new CofixBridgeException(400, "INVALID_JSON", "请求体必须是合法 JSON 对象");
        }
        if (!text.startsWith("{")) {
            throw new CofixBridgeException(400, "INVALID_JSON", "请求体必须是合法 JSON 对象");
        }
        try {
            Map<String, Object> parsed = mapper.readValue(text, new TypeReference<Map<String, Object>>() {});
            return parsed == null ? Collections.<String, Object>emptyMap() : parsed;
        } catch (Exception ex) {
            throw new CofixBridgeException(400, "INVALID_JSON", "请求体必须是合法 JSON 对象");
        }
    }

    static byte[] readStreamBounded(InputStream in, int maxBytes) throws IOException {
        if (in == null) return new byte[0];
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(4096, Math.max(256, maxBytes)));
        byte[] buf = new byte[8192];
        int total = 0;
        int n;
        while ((n = in.read(buf)) >= 0) {
            if (n == 0) continue;
            total += n;
            if (total > maxBytes) {
                throw new CofixBridgeException(413, "PAYLOAD_TOO_LARGE", "提交内容或截图体积超过限制，请精简后重试");
            }
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static boolean isPayloadTooLarge(Throwable ex) {
        Throwable cur = ex;
        int depth = 0;
        while (cur != null && depth++ < 12) {
            String name = cur.getClass().getSimpleName();
            String msg = cur.getMessage() == null ? "" : cur.getMessage().toLowerCase(Locale.ROOT);
            if ("RequestTooBigException".equals(name)
                    || msg.contains("ut000020")
                    || msg.contains("too large")
                    || msg.contains("larger than")
                    || msg.contains("exceeds maximum")
                    || msg.contains("max size")) {
                return true;
            }
            cur = cur.getCause();
        }
        return false;
    }

    private UserContextFilter.VerifiedAuth requireClaims(HttpServletRequest req) {
        Object attr = req.getAttribute(UserContextFilter.VERIFIED_AUTH_ATTR);
        if (!(attr instanceof UserContextFilter.VerifiedAuth)) {
            throw new CofixBridgeException(401, "UNAUTHENTICATED", "请先登录后再使用问题反馈");
        }
        UserContextFilter.VerifiedAuth c = (UserContextFilter.VerifiedAuth) attr;
        if (c.userId <= 0) {
            throw new CofixBridgeException(401, "UNAUTHENTICATED", "当前账号身份无效，请重新登录");
        }
        return c;
    }
}
