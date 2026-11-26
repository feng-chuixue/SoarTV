package com.soartv.auth;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.List;

public final class AuthDtos {

    private AuthDtos() {
    }

    public record RegisterRequest(
            @NotBlank(message = "不能为空")
            @Size(min = 3, max = 32, message = "长度需在 3-32 之间")
            @Pattern(regexp = "^[a-zA-Z0-9_]+$", message = "只能包含字母、数字与下划线")
            String username,
            @NotBlank(message = "不能为空")
            @Size(min = 8, max = 64, message = "长度需在 8-64 之间")
            String password,
            @Size(max = 64, message = "最多 64 个字符")
            String nickname) {
    }

    public record LoginRequest(
            @NotBlank(message = "不能为空") String username,
            @NotBlank(message = "不能为空") String password) {
    }

    public record ChangePasswordRequest(
            @NotBlank(message = "不能为空") String oldPassword,
            @NotBlank(message = "不能为空")
            @Size(min = 8, max = 64, message = "长度需在 8-64 之间")
            String newPassword) {
    }

    public record UserView(Long id, String username, String nickname, String avatarUrl, List<String> roles) {
    }

    public record SessionView(String accessToken, long expiresIn, UserView user) {
    }

    public record AuthResult(String accessToken, long expiresIn, String refreshToken, long refreshExpiresIn,
                             UserView user) {
    }
}
