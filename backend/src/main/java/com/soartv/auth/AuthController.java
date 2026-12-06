package com.soartv.auth;

import com.soartv.common.ApiResponse;
import com.soartv.common.BizException;
import com.soartv.common.ErrorCode;
import com.soartv.security.SecurityUtils;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private static final String REFRESH_COOKIE = "soartv_rt";
    private static final String COOKIE_PATH = "/api/auth";

    private final AuthService authService;
    private final boolean cookieSecure;
    private final boolean openRegistration;

    public AuthController(AuthService authService, @Value("${app.cookie-secure:false}") boolean cookieSecure,
                          @Value("${app.cloud.open-registration:false}") boolean openRegistration) {
        this.authService = authService;
        this.cookieSecure = cookieSecure;
        this.openRegistration = openRegistration;
    }

    @PostMapping("/register")
    public ResponseEntity<ApiResponse<AuthDtos.SessionView>> register(@Valid @RequestBody AuthDtos.RegisterRequest req,
                                                                     HttpServletRequest http) {
        // 公网部署默认关着：开放注册等于把数据库写权限交给机器人。云端想开放时设 app.cloud.open-registration=true
        if (!openRegistration) {
            throw new BizException(ErrorCode.FORBIDDEN, "当前未开放自助注册，请联系管理员开通账号");
        }
        AuthDtos.AuthResult result = authService.register(req, http.getHeader("User-Agent"), clientIp(http));
        return withRefreshCookie(result);
    }

    @PostMapping("/login")
    public ResponseEntity<ApiResponse<AuthDtos.SessionView>> login(@Valid @RequestBody AuthDtos.LoginRequest req,
                                                                  HttpServletRequest http) {
        AuthDtos.AuthResult result = authService.login(req, http.getHeader("User-Agent"), clientIp(http));
        return withRefreshCookie(result);
    }

    @PostMapping("/refresh")
    public ResponseEntity<ApiResponse<AuthDtos.SessionView>> refresh(
            @CookieValue(name = REFRESH_COOKIE, required = false) String refreshToken,
            HttpServletRequest http) {
        AuthDtos.AuthResult result = authService.refresh(refreshToken, http.getHeader("User-Agent"), clientIp(http));
        return withRefreshCookie(result);
    }

    @PostMapping("/logout")
    public ResponseEntity<ApiResponse<Void>> logout(
            @CookieValue(name = REFRESH_COOKIE, required = false) String refreshToken) {
        authService.logout(refreshToken);
        ResponseCookie cookie = ResponseCookie.from(REFRESH_COOKIE, "")
                .httpOnly(true).secure(cookieSecure).sameSite("Lax").path(COOKIE_PATH).maxAge(Duration.ZERO).build();
        return ResponseEntity.ok().header(HttpHeaders.SET_COOKIE, cookie.toString()).body(ApiResponse.ok());
    }

    @GetMapping("/me")
    public ApiResponse<AuthDtos.UserView> me() {
        return ApiResponse.ok(authService.me(SecurityUtils.currentUserId()));
    }

    /** 个人中心：修改昵称。 */
    @PutMapping("/profile")
    public ApiResponse<AuthDtos.UserView> updateProfile(@Valid @RequestBody AuthDtos.UpdateProfileRequest req) {
        return ApiResponse.ok(authService.updateProfile(SecurityUtils.currentUserId(), req));
    }

    /**
     * 修改自己的密码。改完其它设备上的 refresh token 全部作废，当前 access token 到期前仍可用
     * （桌面端不需要踢自己下线）。
     */
    @PostMapping("/password")
    public ApiResponse<Void> changePassword(@Valid @RequestBody AuthDtos.ChangePasswordRequest req) {
        authService.changePassword(SecurityUtils.currentUserId(), req);
        return ApiResponse.ok();
    }

    private ResponseEntity<ApiResponse<AuthDtos.SessionView>> withRefreshCookie(AuthDtos.AuthResult result) {
        ResponseCookie cookie = ResponseCookie.from(REFRESH_COOKIE, result.refreshToken())
                .httpOnly(true)
                .secure(cookieSecure)
                .sameSite("Lax")
                .path(COOKIE_PATH)
                .maxAge(Duration.ofSeconds(result.refreshExpiresIn()))
                .build();
        AuthDtos.SessionView body = new AuthDtos.SessionView(result.accessToken(), result.expiresIn(), result.user());
        return ResponseEntity.ok().header(HttpHeaders.SET_COOKIE, cookie.toString()).body(ApiResponse.ok(body));
    }

    private String clientIp(HttpServletRequest request) {
        return request.getRemoteAddr();
    }
}
