package com.mailengine.mailengine.security;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;

class AuthRateLimitFilterTest {

    private final AuthRateLimitFilter filter = new AuthRateLimitFilter(3, 2);

    private MockHttpServletResponse call(String method, String path, String ip) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest(method, path);
        request.setRemoteAddr(ip);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        return response;
    }

    @Test
    void loginIsLimitedPerIp() throws Exception {
        for (int i = 0; i < 3; i++) {
            assertThat(call("POST", "/api/auth/login", "203.0.113.1").getStatus()).isEqualTo(200);
        }
        MockHttpServletResponse limited = call("POST", "/api/auth/login", "203.0.113.1");

        assertThat(limited.getStatus()).isEqualTo(429);
        assertThat(Long.parseLong(limited.getHeader("Retry-After"))).isBetween(1L, 60L);
        assertThat(limited.getContentAsString()).contains("Too many requests");
        assertThat(call("POST", "/api/auth/login", "203.0.113.2").getStatus()).as("another client").isEqualTo(200);
    }

    @Test
    void accountEmailEndpointsShareAnHourlyAllowance() throws Exception {
        assertThat(call("POST", "/api/auth/forgot-password", "198.51.100.7").getStatus()).isEqualTo(200);
        assertThat(call("POST", "/api/auth/reset-password", "198.51.100.7").getStatus()).isEqualTo(200);

        assertThat(call("POST", "/api/auth/forgot-password/", "198.51.100.7").getStatus()).isEqualTo(429);
        assertThat(call("GET", "/api/auth/verify-email", "198.51.100.7").getStatus()).isEqualTo(429);
        assertThat(Long.parseLong(call("POST", "/api/auth/reset-password", "198.51.100.7").getHeader("Retry-After")))
                .isGreaterThan(60L);
    }

    @Test
    void otherRoutesAreNotLimited() throws Exception {
        for (int i = 0; i < 10; i++) {
            assertThat(call("GET", "/api/campaigns", "192.0.2.1").getStatus()).isEqualTo(200);
            assertThat(call("POST", "/api/auth/change-password", "192.0.2.1").getStatus()).isEqualTo(200);
            assertThat(call("GET", "/api/auth/login", "192.0.2.1").getStatus()).isEqualTo(200);
        }
    }
}
