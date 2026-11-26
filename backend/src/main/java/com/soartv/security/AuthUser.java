package com.soartv.security;

import java.util.Set;

/**
 * 认证后的当前用户快照，作为 SecurityContext 的 principal。
 */
public record AuthUser(Long id, String username, Set<String> roles) {

    public boolean isAdmin() {
        return roles.contains("ADMIN");
    }
}
