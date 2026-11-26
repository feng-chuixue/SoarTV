package com.soartv.security;

import com.soartv.common.BizException;
import com.soartv.common.ErrorCode;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

public final class SecurityUtils {

    private SecurityUtils() {
    }

    public static AuthUser currentUserOrNull() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof AuthUser user) {
            return user;
        }
        return null;
    }

    public static AuthUser currentUser() {
        AuthUser user = currentUserOrNull();
        if (user == null) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
        return user;
    }

    public static Long currentUserId() {
        return currentUser().id();
    }

    public static Long currentUserIdOrNull() {
        AuthUser user = currentUserOrNull();
        return user == null ? null : user.id();
    }
}
