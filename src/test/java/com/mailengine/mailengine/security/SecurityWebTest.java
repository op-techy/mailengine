package com.mailengine.mailengine.security;

import com.mailengine.mailengine.entity.User;
import com.mailengine.mailengine.entity.enums.Role;
import com.mailengine.mailengine.repository.EmailQueueRepository;
import com.mailengine.mailengine.repository.FileUploadRepository;
import com.mailengine.mailengine.repository.PendingUploadFileRepository;
import com.mailengine.mailengine.repository.RecipientListRepository;
import com.mailengine.mailengine.repository.TrackingEventRepository;
import com.mailengine.mailengine.repository.UserRepository;
import com.mailengine.mailengine.service.AnalyticsService;
import com.mailengine.mailengine.dto.response.AuthResponse;
import com.mailengine.mailengine.service.AuthService;
import com.mailengine.mailengine.service.CampaignSendingService;
import com.mailengine.mailengine.service.CampaignService;
import com.mailengine.mailengine.service.EngagementScoreService;
import com.mailengine.mailengine.service.FileUploadService;
import com.mailengine.mailengine.service.RecipientListService;
import com.mailengine.mailengine.service.RecipientService;
import com.mailengine.mailengine.service.TemplateService;
import com.mailengine.mailengine.service.SesEventService;
import com.mailengine.mailengine.service.TrackingService;
import com.mailengine.mailengine.service.UserService;
import com.mailengine.mailengine.support.TestUsers;
import com.mailengine.mailengine.util.SnsMessageVerifier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/**
 * Runs the real SecurityConfig + JwtAuthFilter in front of every real controller
 * (services mocked) and checks who can reach what.
 *
 * <p>"Allowed" means security let the request through: the status is anything except
 * 401/403 (a mocked service may well make the controller return 4xx/5xx afterwards).
 */
@WebMvcTest
@Import({SecurityConfig.class, JwtService.class})
@TestPropertySource(properties = {
        "jwt.secret=" + TestUsers.SECRET,
        "jwt.expiration=" + TestUsers.EXPIRATION_MS
})
class SecurityWebTest {

    @Autowired MockMvc mvc;
    @Autowired JwtService jwtService;

    @MockitoBean UserRepository userRepository;
    @MockitoBean AuthService authService;
    @MockitoBean UserService userService;
    @MockitoBean CampaignService campaignService;
    @MockitoBean CampaignSendingService campaignSendingService;
    @MockitoBean TemplateService templateService;
    @MockitoBean AnalyticsService analyticsService;
    @MockitoBean EngagementScoreService engagementScoreService;
    @MockitoBean RecipientListService recipientListService;
    @MockitoBean RecipientService recipientService;
    @MockitoBean FileUploadService fileUploadService;
    @MockitoBean TrackingService trackingService;
    @MockitoBean SnsMessageVerifier snsMessageVerifier;
    @MockitoBean SesEventService sesEventService;
    @MockitoBean TrackingEventRepository trackingEventRepository;
    @MockitoBean EmailQueueRepository emailQueueRepository;
    @MockitoBean FileUploadRepository fileUploadRepository;
    @MockitoBean PendingUploadFileRepository pendingUploadFileRepository;
    @MockitoBean RecipientListRepository recipientListRepository;

    private final Map<Role, User> users = Map.of(
            Role.admin, TestUsers.user(1L, Role.admin),
            Role.editor, TestUsers.user(2L, Role.editor),
            Role.viewer, TestUsers.user(3L, Role.viewer));

    @BeforeEach
    void stubUsers() {
        users.values().forEach(u ->
                when(userRepository.findById(u.getId())).thenReturn(Optional.of(u)));
    }

    // ── Route catalogue ─────────────────────────────────────────────────────

    record Route(HttpMethod method, String path) {
        @Override public String toString() { return method + " " + path; }
        boolean isRead() { return method == HttpMethod.GET; }
        boolean isUserAdmin() { return path.startsWith("/api/users"); }
    }

    private static final List<Route> PROTECTED_ROUTES = routes(
            "GET /api/campaigns", "GET /api/campaigns/1", "POST /api/campaigns", "PUT /api/campaigns/1",
            "POST /api/campaigns/1/schedule", "DELETE /api/campaigns/1", "POST /api/campaigns/1/send",
            "POST /api/campaigns/1/test", "GET /api/campaigns/1/job-status", "POST /api/campaigns/1/pause",
            "POST /api/campaigns/1/resume",
            "GET /api/templates", "GET /api/templates/1", "POST /api/templates", "PUT /api/templates/1",
            "DELETE /api/templates/1", "POST /api/templates/1/duplicate", "POST /api/templates/upload-html",
            "GET /api/recipient-lists", "POST /api/recipient-lists", "PUT /api/recipient-lists/1",
            "DELETE /api/recipient-lists/1", "GET /api/recipient-lists/1/export",
            "GET /api/recipient-lists/1/recipients", "POST /api/recipient-lists/1/upload",
            "GET /api/analytics/campaigns/1/overview", "GET /api/analytics/campaigns/1/timeline",
            "GET /api/analytics/campaigns/1/links", "GET /api/analytics/campaigns/1/devices",
            "GET /api/analytics/campaigns/1/geography", "GET /api/analytics/engagement-scores",
            "POST /api/analytics/engagement-scores/refresh",
            "POST /api/upload/image", "GET /api/uploads/1/status", "POST /api/uploads/1/map",
            "GET /api/users", "POST /api/users/invite", "PUT /api/users/9/role",
            "DELETE /api/users/9", "POST /api/users/9/reset-password");

    private static final List<Route> PUBLIC_ROUTES = routes(
            "POST /api/auth/login", "POST /api/auth/register", "POST /api/auth/forgot-password",
            "POST /api/auth/reset-password", "GET /api/auth/verify-email?token=t",
            "POST /api/auth/verify-email", "GET /ready", "GET /api/recipient-lists/template/csv",
            "GET /api/recipient-lists/template/xlsx", "GET /track/open/abc", "GET /track/click/abc",
            "GET /track/unsubscribe/abc");

    /** The agreed matrix: admin everything; editor everything but user admin; viewer reads only. */
    private static boolean expectedAllowed(Role role, Route route) {
        return switch (role) {
            case admin -> true;
            case editor -> !route.isUserAdmin();
            case viewer -> !route.isUserAdmin() && route.isRead();
        };
    }

    static Stream<Arguments> roleMatrix() {
        return PROTECTED_ROUTES.stream().flatMap(route ->
                Arrays.stream(Role.values()).map(role -> Arguments.of(role, route)));
    }

    static Stream<Route> protectedRoutes() { return PROTECTED_ROUTES.stream(); }

    static Stream<Route> publicRoutes() { return PUBLIC_ROUTES.stream(); }

    // ── Role matrix ─────────────────────────────────────────────────────────

    @ParameterizedTest(name = "{0} -> {1}")
    @MethodSource("roleMatrix")
    void roleMatrixIsEnforced(Role role, Route route) throws Exception {
        int status = perform(route, bearer(users.get(role))).getResponse().getStatus();

        if (expectedAllowed(role, route)) {
            assertThat(status).as("%s should be allowed for %s", route, role).isNotIn(401, 403);
        } else {
            assertThat(status).as("%s should be forbidden for %s", route, role).isEqualTo(403);
        }
    }

    @ParameterizedTest(name = "anonymous -> {0}")
    @MethodSource("protectedRoutes")
    void anonymousIsRejectedFromProtectedRoutes(Route route) throws Exception {
        MvcResult result = perform(route, null);

        assertThat(result.getResponse().getStatus()).isEqualTo(401);
        assertThat(result.getResponse().getContentAsString()).contains("\"message\"");
    }

    @ParameterizedTest(name = "anonymous -> {0}")
    @MethodSource("publicRoutes")
    void publicRoutesNeedNoToken(Route route) throws Exception {
        assertThat(perform(route, null).getResponse().getStatus()).isNotIn(401, 403);
    }

    @Test
    void corsPreflightIsAnsweredWithoutCredentials() throws Exception {
        var response = mvc.perform(request(HttpMethod.OPTIONS, "/api/campaigns")
                        .header("Origin", "https://frontend.example.com")
                        .header("Access-Control-Request-Method", "POST")
                        .header("Access-Control-Request-Headers", "Authorization, Content-Type"))
                .andReturn().getResponse();

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getHeader("Access-Control-Allow-Origin")).isEqualTo("*");
        assertThat(response.getHeader("Access-Control-Allow-Credentials")).isNull();
    }

    @Test
    void sesWebhookIsReachableWithoutJwtButRejectsUnsignedMessages() throws Exception {
        // snsMessageVerifier is a mock -> verifySignature(..) returns false
        MvcResult result = mvc.perform(request(HttpMethod.POST, "/webhooks/ses")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"Type\":\"Notification\",\"Message\":\"{}\"}")).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(401);
        assertThat(result.getResponse().getContentAsString())
                .as("the 401 must come from the SNS signature check, not from Spring Security")
                .contains("Invalid signature")
                .doesNotContain("Invalid or expired token");
    }

    @Test
    void templateDownloadIsPublicForGetOnly() throws Exception {
        assertThat(status("GET /api/recipient-lists/template/csv", null)).isNotIn(401, 403);
        assertThat(status("POST /api/recipient-lists/template/csv", null)).isEqualTo(401);
    }

    // ── Token edge cases ────────────────────────────────────────────────────

    @Test
    void expiredTokenGets401() throws Exception {
        String expired = TestUsers.jwtService(TestUsers.SECRET, -1_000L).generateToken(users.get(Role.admin));

        assertThat(status("GET /api/campaigns", "Bearer " + expired)).isEqualTo(401);
    }

    @Test
    void tokenSignedWithForeignKeyGets401() throws Exception {
        String foreign = TestUsers.jwtService(TestUsers.OTHER_SECRET, TestUsers.EXPIRATION_MS)
                .generateToken(users.get(Role.admin));

        assertThat(status("GET /api/users", "Bearer " + foreign)).isEqualTo(401);
    }

    @Test
    void garbageTokenGets401EvenOnPublicRoute() throws Exception {
        assertThat(status("GET /api/campaigns", "Bearer not-a-jwt")).isEqualTo(401);
        assertThat(status("POST /api/auth/login", "Bearer not-a-jwt")).isEqualTo(401);
    }

    @Test
    void tokenOfDeletedUserGets401() throws Exception {
        User ghost = TestUsers.user(77L, Role.admin);
        when(userRepository.findById(77L)).thenReturn(Optional.empty());

        assertThat(status("GET /api/campaigns", bearer(ghost))).isEqualTo(401);
    }

    @Test
    void demotionTakesEffectOnNextRequestWithSameToken() throws Exception {
        User user = TestUsers.user(10L, Role.admin);
        String token = bearer(user);
        when(userRepository.findById(10L)).thenReturn(Optional.of(user));
        assertThat(status("GET /api/users", token)).isNotIn(401, 403);

        user.setRole(Role.viewer);

        assertThat(status("GET /api/users", token)).isEqualTo(403);
        assertThat(status("POST /api/campaigns", token)).isEqualTo(403);
    }

    // ── Forced password change ──────────────────────────────────────────────

    @Test
    void mustChangePasswordUserCanOnlyChangePassword() throws Exception {
        User user = TestUsers.user(11L, Role.admin);
        user.setMustChangePwd(true);
        when(userRepository.findById(11L)).thenReturn(Optional.of(user));
        when(authService.changePassword(org.mockito.ArgumentMatchers.any())).thenReturn(new AuthResponse("fresh", null, 60_000L, false));

        assertThat(status("GET /api/campaigns", bearer(user))).isEqualTo(403);
        assertThat(status("GET /api/users", bearer(user))).isEqualTo(403);
        assertThat(mvc.perform(request(HttpMethod.POST, "/api/auth/change-password")
                        .header("Authorization", bearer(user))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"Tmp-12345678\",\"newPassword\":\"NewPassw0rd!\"}"))
                .andReturn().getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void changePasswordWithoutTokenGets401() throws Exception {
        MvcResult result = mvc.perform(request(HttpMethod.POST, "/api/auth/change-password")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"whatever1\",\"newPassword\":\"NewPassw0rd!\"}"))
                .andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(401);
    }

    // ── Hostile / malformed input must not produce 500 ──────────────────────

    @Test
    void malformedJsonGets400() throws Exception {
        MvcResult result = mvc.perform(request(HttpMethod.POST, "/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON).content("{\"email\": ")).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(400);
    }

    @Test
    void nonNumericIdGets400() throws Exception {
        MvcResult result = mvc.perform(request(HttpMethod.PUT, "/api/users/abc/role")
                .header("Authorization", bearer(users.get(Role.admin)))
                .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"viewer\"}")).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(400);
    }

    @Test
    void unknownRoleValueGets400() throws Exception {
        MvcResult result = mvc.perform(request(HttpMethod.PUT, "/api/users/9/role")
                .header("Authorization", bearer(users.get(Role.admin)))
                .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"superadmin\"}")).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(400);
    }

    @Test
    void missingRequiredParamGets400() throws Exception {
        assertThat(status("GET /api/auth/verify-email", null)).isEqualTo(400);
    }

    @Test
    void wrongHttpMethodGets405() throws Exception {
        assertThat(status("DELETE /api/auth/login", null)).isEqualTo(405);
    }

    @Test
    void unknownRouteGets404ForAuthenticatedUser() throws Exception {
        assertThat(status("GET /api/does-not-exist", bearer(users.get(Role.admin)))).isEqualTo(404);
    }

    @Test
    void invalidLoginPayloadGets400WithFieldErrors() throws Exception {
        MvcResult result = mvc.perform(request(HttpMethod.POST, "/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON).content("{\"email\":\"not-an-email\",\"password\":\"\"}"))
                .andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(400);
        assertThat(result.getResponse().getContentAsString()).contains("email", "password");
    }

    @Test
    void forgotPasswordValidatesEmail() throws Exception {
        MvcResult result = mvc.perform(request(HttpMethod.POST, "/api/auth/forgot-password")
                .contentType(MediaType.APPLICATION_JSON).content("{\"email\":\"\"}")).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(400);
    }

    @Test
    void overlongNewPasswordIsRejected() throws Exception {
        String tooLong = "a".repeat(73);
        MvcResult result = mvc.perform(request(HttpMethod.POST, "/api/auth/reset-password")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"t\",\"newPassword\":\"" + tooLong + "\"}")).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(400);
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private int status(String route, String authHeader) throws Exception {
        return perform(parse(route), authHeader).getResponse().getStatus();
    }

    private MvcResult perform(Route route, String authHeader) throws Exception {
        MockHttpServletRequestBuilder req = request(route.method(), route.path());
        if (route.method() != HttpMethod.GET && route.method() != HttpMethod.DELETE) {
            req.contentType(MediaType.APPLICATION_JSON).content("{}");
        }
        if (authHeader != null) {
            req.header("Authorization", authHeader);
        }
        return mvc.perform(req).andReturn();
    }

    private String bearer(User user) {
        return "Bearer " + jwtService.generateToken(user);
    }

    private static List<Route> routes(String... specs) {
        return Arrays.stream(specs).map(SecurityWebTest::parse).toList();
    }

    private static Route parse(String spec) {
        String[] parts = spec.split(" ", 2);
        return new Route(HttpMethod.valueOf(parts[0]), parts[1]);
    }
}
