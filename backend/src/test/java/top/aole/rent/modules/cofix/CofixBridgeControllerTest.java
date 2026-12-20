package top.aole.rent.modules.cofix;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import top.aole.rent.common.auth.CurrentUser;
import top.aole.rent.common.auth.UserContext;
import top.aole.rent.common.auth.UserContextFilter;
import top.aole.rent.common.exception.GlobalExceptionHandler;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class CofixBridgeControllerTest {

    private final ObjectMapper mapper = new ObjectMapper();

    private MockMvc buildMvc(CofixBridgeService service) {
        return MockMvcBuilders.standaloneSetup(new CofixBridgeController(service, mapper))
                .setControllerAdvice(new CofixBridgeExceptionAdvice(), new GlobalExceptionHandler())
                .build();
    }

    private static UserContextFilter.VerifiedAuth makeActor(long id, String name, String role) {
        return new UserContextFilter.VerifiedAuth(id, name, role);
    }

    @Test
    void rejectsMissingZeroOrPlaceholderUserWith401BeforeBodyOrParamParsing() throws Exception {
        CofixBridgeService svc = new CofixBridgeService(new CofixProperties(), mapper);
        CofixBridgeController ctrl = new CofixBridgeController(svc, mapper);
        MockMvc mvc = buildMvc(svc);

        MockHttpServletRequest zeroReq = new MockHttpServletRequest();
        zeroReq.setAttribute(UserContextFilter.VERIFIED_AUTH_ATTR, makeActor(0L, "零号", "业务"));
        assertEquals(401, assertThrows(CofixBridgeException.class, () -> ctrl.status(zeroReq)).getStatus());

        UserContext.set(new CurrentUser(1001L, "老板", "老板", null));
        try {
            mvc.perform(get("/v1/cofix/status"))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        } finally {
            UserContext.clear();
        }

        mvc.perform(post("/v1/cofix/api/tickets")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{bad-json"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));

        mvc.perform(get("/v1/cofix/api/tickets/mine?limit=abc"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }

    @Test
    void returnsRealHttp4xxAnd5xxStatusesBeatingGlobalExceptionHandler() throws Exception {
        CofixBridgeService svc = new CofixBridgeService(new CofixProperties(), mapper);
        MockMvc mvc = buildMvc(svc);
        UserContextFilter.VerifiedAuth actor = makeActor(12L, "李经理", "老板");

        mvc.perform(post("/v1/cofix/api/tickets")
                        .requestAttr(UserContextFilter.VERIFIED_AUTH_ATTR, actor)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{bad-json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_JSON"));

        mvc.perform(post("/v1/cofix/api/tickets")
                        .requestAttr(UserContextFilter.VERIFIED_AUTH_ATTR, actor)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("[1,2,3]"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_JSON"));

        mvc.perform(get("/v1/cofix/api/tickets/mine?limit=abc")
                        .requestAttr(UserContextFilter.VERIFIED_AUTH_ATTR, actor))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"));

        mvc.perform(post("/v1/cofix/status")
                        .requestAttr(UserContextFilter.VERIFIED_AUTH_ATTR, actor))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.code").value("METHOD_NOT_ALLOWED"));

        mvc.perform(delete("/v1/cofix/api/tickets")
                        .requestAttr(UserContextFilter.VERIFIED_AUTH_ATTR, actor))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.code").value("METHOD_NOT_ALLOWED"));

        mvc.perform(get("/v1/cofix/status")
                        .requestAttr(UserContextFilter.VERIFIED_AUTH_ATTR, actor)
                        .accept(MediaType.TEXT_PLAIN))
                .andExpect(status().isNotAcceptable());

        mvc.perform(post("/v1/cofix/api/tickets")
                        .requestAttr(UserContextFilter.VERIFIED_AUTH_ATTR, actor)
                        .contentType(MediaType.TEXT_PLAIN)
                        .content("plain text"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"));

        byte[] hugeSmall = new byte[CofixBridgeController.MAX_SMALL_BODY_BYTES + 1024];
        Arrays.fill(hugeSmall, (byte) 'a');
        mvc.perform(post("/v1/cofix/api/triage/preview")
                        .requestAttr(UserContextFilter.VERIFIED_AUTH_ATTR, actor)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(hugeSmall))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.code").value("PAYLOAD_TOO_LARGE"));

        mvc.perform(post("/v1/cofix/api/tickets")
                        .requestAttr(UserContextFilter.VERIFIED_AUTH_ATTR, actor)
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Content-Length", String.valueOf((long) CofixBridgeController.MAX_TICKET_BODY_BYTES + 100L))
                        .content("{}".getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.code").value("PAYLOAD_TOO_LARGE"));

        CofixBridgeService boomSvc = mock(CofixBridgeService.class);
        when(boomSvc.getStatus()).thenThrow(new RuntimeException("boom"));
        buildMvc(boomSvc).perform(get("/v1/cofix/status")
                        .requestAttr(UserContextFilter.VERIFIED_AUTH_ATTR, actor))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("COFIX_INTERNAL_ERROR"));
    }
}
