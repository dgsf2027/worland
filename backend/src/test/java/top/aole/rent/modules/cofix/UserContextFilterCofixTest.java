package top.aole.rent.modules.cofix;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import top.aole.rent.common.auth.AuthTokenService;
import top.aole.rent.common.auth.AuthUser;
import top.aole.rent.common.auth.AuthUserMapper;
import top.aole.rent.common.auth.UserContextFilter;
import top.aole.rent.common.exception.GlobalExceptionHandler;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class UserContextFilterCofixTest {

    private final ObjectMapper mapper = new ObjectMapper();

    private AuthTokenService createTokenService() {
        AuthTokenService svc = new AuthTokenService();
        ReflectionTestUtils.setField(svc, "secret", "unit-test-rent-secret-key-0123456789");
        ReflectionTestUtils.setField(svc, "ttlSeconds", 3600L);
        return svc;
    }

    private MockMvc buildMvcWithFilter(UserContextFilter filter) {
        CofixProperties props = new CofixProperties();
        props.setEnabled(true);
        props.setBaseUrl("http://127.0.0.1:8780");
        props.setSecret("0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef");
        CofixBridgeController ctrl = new CofixBridgeController(new CofixBridgeService(props, mapper), mapper);
        return MockMvcBuilders.standaloneSetup(ctrl)
                .addFilters(filter)
                .setControllerAdvice(new CofixBridgeExceptionAdvice(), new GlobalExceptionHandler())
                .build();
    }

    @Test
    void activeBearerUserSetsVerifiedAttrAndReachesStatus200() throws Exception {
        AuthTokenService tokenService = createTokenService();
        AuthUserMapper userMapper = mock(AuthUserMapper.class);
        AuthUser active = new AuthUser();
        active.setId(42L);
        active.setDisplayName("李经理");
        active.setRole("老板");
        active.setStatus(1);
        when(userMapper.selectById(42L)).thenReturn(active);

        UserContextFilter filter = new UserContextFilter(tokenService, userMapper);
        ReflectionTestUtils.setField(filter, "placeholderHeadersEnabled", false);

        String jwt = tokenService.issue(42L, "李经理", "老板");
        buildMvcWithFilter(filter)
                .perform(get("/v1/cofix/status").header("Authorization", "Bearer " + jwt))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.projectKey").value("rent"));
    }

    @Test
    void disabledUserBearerRejectedWith401() throws Exception {
        AuthTokenService tokenService = createTokenService();
        AuthUserMapper userMapper = mock(AuthUserMapper.class);
        AuthUser disabled = new AuthUser();
        disabled.setId(42L);
        disabled.setDisplayName("停用账号");
        disabled.setRole("业务");
        disabled.setStatus(0);
        when(userMapper.selectById(42L)).thenReturn(disabled);

        UserContextFilter filter = new UserContextFilter(tokenService, userMapper);
        ReflectionTestUtils.setField(filter, "placeholderHeadersEnabled", false);

        String jwt = tokenService.issue(42L, "停用账号", "业务");
        buildMvcWithFilter(filter)
                .perform(get("/v1/cofix/status").header("Authorization", "Bearer " + jwt))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void placeholderHeadersEnabledStillCannotBypassCofixVerifiedAuth() throws Exception {
        AuthTokenService tokenService = createTokenService();
        AuthUserMapper userMapper = mock(AuthUserMapper.class);
        UserContextFilter filter = new UserContextFilter(tokenService, userMapper);
        ReflectionTestUtils.setField(filter, "placeholderHeadersEnabled", true);

        buildMvcWithFilter(filter)
                .perform(get("/v1/cofix/status")
                        .header("X-User-Name", "老板")
                        .header("X-User-Role", "老板")
                        .requestAttr(UserContextFilter.VERIFIED_AUTH_ATTR, new UserContextFilter.VerifiedAuth(999L, "伪造", "老板")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }
}
