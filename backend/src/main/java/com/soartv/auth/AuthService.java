package com.soartv.auth;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.soartv.common.BizException;
import com.soartv.common.ErrorCode;
import com.soartv.config.AppProperties;
import com.soartv.security.JwtService;
import com.soartv.user.entity.RefreshToken;
import com.soartv.user.entity.User;
import com.soartv.user.mapper.RefreshTokenMapper;
import com.soartv.user.mapper.UserMapper;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;

@Service
public class AuthService {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final long ROLE_USER = 2L;

    private final UserMapper userMapper;
    private final RefreshTokenMapper refreshTokenMapper;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final AppProperties props;

    public AuthService(UserMapper userMapper, RefreshTokenMapper refreshTokenMapper,
                       PasswordEncoder passwordEncoder, JwtService jwtService, AppProperties props) {
        this.userMapper = userMapper;
        this.refreshTokenMapper = refreshTokenMapper;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.props = props;
    }

    @Transactional
    public AuthDtos.AuthResult register(AuthDtos.RegisterRequest req, String userAgent, String ip) {
        Long exists = userMapper.selectCount(new LambdaQueryWrapper<User>().eq(User::getUsername, req.username()));
        if (exists != null && exists > 0) {
            throw new BizException(ErrorCode.USERNAME_TAKEN);
        }
        User user = new User();
        user.setUsername(req.username());
        user.setPasswordHash(passwordEncoder.encode(req.password()));
        user.setNickname(req.nickname() == null || req.nickname().isBlank() ? req.username() : req.nickname().trim());
        user.setStatus(1);
        userMapper.insert(user);
        refreshTokenMapper.linkRole(user.getId(), ROLE_USER);
        return openSession(user, userAgent, ip);
    }

    public AuthDtos.AuthResult login(AuthDtos.LoginRequest req, String userAgent, String ip) {
        User user = userMapper.selectOne(new LambdaQueryWrapper<User>().eq(User::getUsername, req.username()));
        if (user == null || !passwordEncoder.matches(req.password(), user.getPasswordHash())) {
            throw new BizException(ErrorCode.INVALID_CREDENTIALS);
        }
        if (user.getStatus() == null || user.getStatus() != 1) {
            throw new BizException(ErrorCode.FORBIDDEN, "账号已被禁用");
        }
        return openSession(user, userAgent, ip);
    }

    @Transactional
    public AuthDtos.AuthResult refresh(String rawRefreshToken, String userAgent, String ip) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
        RefreshToken stored = refreshTokenMapper.selectOne(new LambdaQueryWrapper<RefreshToken>()
                .eq(RefreshToken::getTokenHash, sha256(rawRefreshToken)));
        if (stored == null || stored.getRevoked() != null && stored.getRevoked() == 1
                || stored.getExpiresAt().isBefore(LocalDateTime.now())) {
            throw new BizException(ErrorCode.UNAUTHORIZED, "登录状态已失效，请重新登录");
        }
        User user = userMapper.selectById(stored.getUserId());
        if (user == null || user.getStatus() == null || user.getStatus() != 1) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
        stored.setRevoked(1);
        refreshTokenMapper.updateById(stored);
        return openSession(user, userAgent, ip);
    }

    public void logout(String rawRefreshToken) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            return;
        }
        RefreshToken stored = refreshTokenMapper.selectOne(new LambdaQueryWrapper<RefreshToken>()
                .eq(RefreshToken::getTokenHash, sha256(rawRefreshToken)));
        if (stored != null) {
            stored.setRevoked(1);
            refreshTokenMapper.updateById(stored);
        }
    }

    public AuthDtos.UserView me(Long userId) {
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
        return toView(user);
    }

    /** 是否还在用随包分发的默认密码：桌面端据此拦住「开着局域网共享但密码是公开的」这种局面。 */
    public boolean isUsingInitPassword(Long userId) {
        if (userId == null) {
            return false;
        }
        User user = userMapper.selectById(userId);
        String init = props.getAdmin().getInitPassword();
        if (user == null || init == null || init.isBlank() || user.getPasswordHash() == null) {
            return false;
        }
        return passwordEncoder.matches(init, user.getPasswordHash());
    }

    @Transactional
    public void changePassword(Long userId, AuthDtos.ChangePasswordRequest req) {
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
        if (!passwordEncoder.matches(req.oldPassword(), user.getPasswordHash())) {
            throw new BizException(ErrorCode.INVALID_CREDENTIALS, "原密码不正确");
        }
        if (req.oldPassword().equals(req.newPassword())) {
            throw new BizException(ErrorCode.BAD_REQUEST, "新密码不能与原密码相同");
        }
        String init = props.getAdmin().getInitPassword();
        if (init != null && !init.isBlank() && init.equals(req.newPassword())) {
            throw new BizException(ErrorCode.BAD_REQUEST, "新密码不能沿用默认密码");
        }
        user.setPasswordHash(passwordEncoder.encode(req.newPassword()));
        userMapper.updateById(user);
        // 改密后把该账号所有长期会话作废：别的设备上不该继续靠旧 refresh token 续命
        refreshTokenMapper.delete(new LambdaQueryWrapper<RefreshToken>().eq(RefreshToken::getUserId, userId));
    }

    /** 个人中心：更新昵称（协同成员、项目成员等展示都用它）。 */
    public AuthDtos.UserView updateProfile(Long userId, AuthDtos.UpdateProfileRequest req) {
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
        String nickname = req.nickname() == null ? "" : req.nickname().trim();
        // 留空视为恢复成用户名，避免协同/成员列表里出现空白名字
        user.setNickname(nickname.isEmpty() ? user.getUsername() : nickname);
        userMapper.updateById(user);
        return toView(user);
    }

    private AuthDtos.AuthResult openSession(User user, String userAgent, String ip) {
        List<String> roles = userMapper.findRoleCodes(user.getId());
        if (roles.isEmpty()) {
            roles = List.of("USER");
        }
        String accessToken = jwtService.issueAccessToken(user.getId(), user.getUsername(), roles);

        String rawRefresh = randomToken();
        RefreshToken rt = new RefreshToken();
        rt.setUserId(user.getId());
        rt.setTokenHash(sha256(rawRefresh));
        rt.setExpiresAt(LocalDateTime.now().plusDays(props.getJwt().getRefreshTokenDays()));
        rt.setRevoked(0);
        rt.setUserAgent(truncate(userAgent, 250));
        rt.setIp(truncate(ip, 60));
        refreshTokenMapper.insert(rt);

        return new AuthDtos.AuthResult(accessToken, jwtService.accessTokenSeconds(), rawRefresh,
                props.getJwt().getRefreshTokenDays() * 24 * 3600, toView(user, roles));
    }

    private AuthDtos.UserView toView(User user) {
        return toView(user, userMapper.findRoleCodes(user.getId()));
    }

    private AuthDtos.UserView toView(User user, List<String> roles) {
        return new AuthDtos.UserView(user.getId(), user.getUsername(), user.getNickname(), user.getAvatarUrl(), roles);
    }

    private String randomToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    private String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }
}
