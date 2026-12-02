package com.mailengine.mailengine.support;

import com.mailengine.mailengine.entity.User;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Map;

/** Builders for request DTOs (they only expose getters) and security-context helpers. */
public final class Requests {

    private Requests() {
    }

    public static <T> T build(Class<T> type, Map<String, Object> fields) {
        try {
            var ctor = type.getDeclaredConstructor();
            ctor.setAccessible(true);
            T instance = ctor.newInstance();
            fields.forEach((name, value) -> ReflectionTestUtils.setField(instance, name, value));
            return instance;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    public static void authenticateAs(User user) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(user, null, user.getAuthorities()));
    }
}
