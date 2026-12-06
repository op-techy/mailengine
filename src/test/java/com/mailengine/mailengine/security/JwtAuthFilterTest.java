package com.mailengine.mailengine.security;

import com.mailengine.mailengine.entity.User;
import com.mailengine.mailengine.entity.enums.Role;
import com.mailengine.mailengine.repository.UserRepository;
import com.mailengine.mailengine.support.TestUsers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class JwtAuthFilterTest {

    @Mock
    private UserRepository userRepository;

    private final JwtService jwtService = TestUsers.jwtService();
    private JwtAuthFilter filter;
    private MockHttpServletResponse response;
    private MockFilterChain chain;

    @BeforeEach
    void setUp() {
        filter = new JwtAuthFilter(jwtService, userRepository);
        response = new MockHttpServletResponse();
        chain = new MockFilterChain();
        SecurityContextHolder.clearContext();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void requestWithoutAuthorizationHeaderPassesThroughUnauthenticated() throws Exception {
        filter.doFilter(request("/api/campaigns", null), response, chain);

        assertThat(chain.getRequest()).isNotNull();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        verifyNoInteractions(userRepository);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Basic dXNlcjpwYXNz", "bearer abc", "Token abc", "Bearer"})
    void nonBearerSchemesPassThroughUnauthenticated(String header) throws Exception {
        filter.doFilter(request("/api/campaigns", header), response, chain);

        assertThat(chain.getRequest()).isNotNull();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"Bearer ", "Bearer garbage", "Bearer a.b.c", "Bearer  "})
    void invalidBearerTokenIsRejectedWith401(String header) throws Exception {
        filter.doFilter(request("/api/campaigns", header), response, chain);

        assertUnauthorized();
    }

    @Test
    void expiredTokenIsRejectedWith401() throws Exception {
        String expired = TestUsers.jwtService(TestUsers.SECRET, -1_000L)
                .generateToken(TestUsers.user(1L, Role.admin));

        filter.doFilter(request("/api/campaigns", "Bearer " + expired), response, chain);

        assertUnauthorized();
    }

    @Test
    void tokenForDeletedUserIsRejectedWith401() throws Exception {
        when(userRepository.findById(anyLong())).thenReturn(Optional.empty());
        String token = jwtService.generateToken(TestUsers.user(99L, Role.admin));

        filter.doFilter(request("/api/campaigns", "Bearer " + token), response, chain);

        assertUnauthorized();
    }

    @ParameterizedTest
    @EnumSource(Role.class)
    void validTokenAuthenticatesUserWithRoleAuthority(Role role) throws Exception {
        User user = TestUsers.user(5L, role);
        when(userRepository.findById(5L)).thenReturn(Optional.of(user));

        filter.doFilter(request("/api/campaigns", bearer(user)), response, chain);

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        assertThat(chain.getRequest()).isNotNull();
        assertThat(auth).isNotNull();
        assertThat(auth.getPrincipal()).isSameAs(user);
        assertThat(auth.getAuthorities()).extracting(Object::toString)
                .containsExactly("ROLE_" + role.name());
    }

    /** The token is issued at version 0, then the password changes, which revokes it. */
    @Test
    void tokenIssuedBeforeAPasswordChangeIsRejectedWith401() throws Exception {
        User user = TestUsers.user(5L, Role.editor);
        String oldToken = bearer(user);
        user.revokeTokens();
        when(userRepository.findById(5L)).thenReturn(Optional.of(user));

        filter.doFilter(request("/api/campaigns", oldToken), response, chain);

        assertUnauthorized();
    }

    @Test
    void tokenIssuedAfterThePasswordChangeIsAccepted() throws Exception {
        User user = TestUsers.user(5L, Role.editor);
        user.revokeTokens();
        when(userRepository.findById(5L)).thenReturn(Optional.of(user));

        filter.doFilter(request("/api/campaigns", bearer(user)), response, chain);

        assertThat(chain.getRequest()).isNotNull();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNotNull();
    }

    @Test
    void roleIsReadFromDatabaseNotFromToken() throws Exception {
        User demoted = TestUsers.user(5L, Role.viewer);
        String adminToken = jwtService.generateToken(TestUsers.user(5L, Role.admin));
        when(userRepository.findById(5L)).thenReturn(Optional.of(demoted));

        filter.doFilter(request("/api/campaigns", "Bearer " + adminToken), response, chain);

        assertThat(SecurityContextHolder.getContext().getAuthentication().getAuthorities())
                .extracting(Object::toString).containsExactly("ROLE_viewer");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/campaigns", "/api/users", "/api/auth/change-password/x",
            "/api/auth/login"})
    void userWhoMustChangePasswordIsBlockedEverywhereElse(String path) throws Exception {
        User user = TestUsers.user(5L, Role.admin);
        user.setMustChangePwd(true);
        when(userRepository.findById(5L)).thenReturn(Optional.of(user));

        filter.doFilter(request(path, bearer(user)), response, chain);

        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentAsString()).contains("Password change required");
        assertThat(chain.getRequest()).isNull();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    void userWhoMustChangePasswordCanReachChangePassword() throws Exception {
        User user = TestUsers.user(5L, Role.viewer);
        user.setMustChangePwd(true);
        when(userRepository.findById(5L)).thenReturn(Optional.of(user));

        filter.doFilter(request("/api/auth/change-password", bearer(user)), response, chain);

        assertThat(chain.getRequest()).isNotNull();
        assertThat(SecurityContextHolder.getContext().getAuthentication().getPrincipal()).isSameAs(user);
    }

    @Test
    void mustChangePasswordCheckIgnoresServletContextPath() throws Exception {
        User user = TestUsers.user(5L, Role.viewer);
        user.setMustChangePwd(true);
        when(userRepository.findById(5L)).thenReturn(Optional.of(user));
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/app/api/auth/change-password");
        req.setContextPath("/app");
        req.setServletPath("/api/auth/change-password");
        req.addHeader("Authorization", bearer(user));

        filter.doFilter(req, response, chain);

        assertThat(chain.getRequest()).isNotNull();
    }

    @Test
    void existingAuthenticationIsNotReplaced() throws Exception {
        TestingAuthenticationToken existing = new TestingAuthenticationToken("someone", null, "ROLE_viewer");
        SecurityContextHolder.getContext().setAuthentication(existing);

        filter.doFilter(request("/api/campaigns", "Bearer whatever"), response, chain);

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isSameAs(existing);
        assertThat(chain.getRequest()).isNotNull();
        verifyNoInteractions(userRepository);
    }

    private void assertUnauthorized() throws Exception {
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentType()).isEqualTo("application/json");
        assertThat(response.getContentAsString()).contains("Invalid or expired token");
        assertThat(chain.getRequest()).as("filter chain must not continue").isNull();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    private String bearer(User user) {
        return "Bearer " + jwtService.generateToken(user);
    }

    private static MockHttpServletRequest request(String path, String authHeader) {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", path);
        req.setServletPath(path);
        if (authHeader != null) {
            req.addHeader("Authorization", authHeader);
        }
        return req;
    }
}
