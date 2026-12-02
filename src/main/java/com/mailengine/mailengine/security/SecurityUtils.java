package com.mailengine.mailengine.security;

import com.mailengine.mailengine.entity.User;
import com.mailengine.mailengine.exception.UnauthorizedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * Access to the user behind the current request.
 */
public final class SecurityUtils {

    private SecurityUtils() {
    }

    /**
     * Returns the authenticated {@link User} for this request.
     *
     * @throws UnauthorizedException if the request is anonymous or the principal is not a {@link User}
     *         (instead of the ClassCastException a blind cast of "anonymousUser" would cause)
     */
    public static User currentUser() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.isAuthenticated() && auth.getPrincipal() instanceof User user) {
            return user;
        }
        throw new UnauthorizedException("Authentication required");
    }
}
