package com.mailengine.mailengine.dto.response;

import com.mailengine.mailengine.entity.enums.Role;

public record AuthResponse(
        String token,
        UserDto user,
        long expiresIn,
        boolean mustChangePassword   // <-- ADDED
) {
    public record UserDto(
            Long id,
            String name,
            String email,
            Role role
    ) {}
}