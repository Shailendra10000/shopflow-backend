package com.shopflow.security;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;

import java.util.Set;
import java.util.stream.Collectors;

// "Who is asking?": a small, immutable value object
public record CurrentUser(String username, Set<String> roles) {

    public boolean isAdmin() {
        return roles.contains("ROLE_ADMIN");
    }

    // build it from Spring Security's Authentication (filled by JwtAuthFilter)
    public static CurrentUser from(Authentication auth) {
        Set<String> roles = auth.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .collect(Collectors.toSet());
        return new CurrentUser(auth.getName(), roles);
    }
}