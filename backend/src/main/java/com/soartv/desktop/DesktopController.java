package com.soartv.desktop;

import com.soartv.auth.AuthService;
import com.soartv.common.ApiResponse;
import com.soartv.common.BizException;
import com.soartv.common.ErrorCode;
import com.soartv.config.AppProperties;
import com.soartv.security.SecurityUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * 桌面端专属控制接口：局域网共享开关、公网中继开关、以及给外壳用的优雅退出。
 *
 * <p>只在 app.desktop.enabled=true（桌面端 local profile）时装配；普通服务端部署里这些端点不存在。
 */
@RestController
@RequestMapping("/api/desktop")
@ConditionalOnProperty(prefix = "app.desktop", name = "enabled", havingValue = "true")
public class DesktopController {

    private static final Logger log = LoggerFactory.getLogger(DesktopController.class);

    private final LanShareService share;
    private final RelayTunnelService relay;
    private final AuthService authService;
    private final AppProperties props;

    public DesktopController(LanShareService share, RelayTunnelService relay,
                             AuthService authService, AppProperties props) {
        this.share = share;
        this.relay = relay;
        this.authService = authService;
        this.props = props;
    }

    @GetMapping("/share")
    public ApiResponse<DesktopDtos.ShareView> shareState() {
        return ApiResponse.ok(view(share.state()));
    }

    @PostMapping("/share")
    public ApiResponse<DesktopDtos.ShareView> toggleShare(@RequestBody(required = false) DesktopDtos.ShareRequest req) {
        boolean enabled = req != null && Boolean.TRUE.equals(req.enabled());
        if (!enabled) {
            return ApiResponse.ok(view(share.disable()));
        }
        // 默认管理员密码是公开的（随包分发），开着共享等于把整台机器的数据交出去。
        if (authService.isUsingInitPassword(SecurityUtils.currentUserId())) {
            throw new BizException(ErrorCode.BAD_REQUEST, "请先把管理员密码从默认值改掉，再开启局域网共享");
        }
        Integer port = req == null ? null : req.port();
        DesktopDtos.ShareState state = share.enable(port);
        log.info("局域网共享被用户开启：{}", state.urls());
        return ApiResponse.ok(view(state));
    }

    @GetMapping("/relay")
    public ApiResponse<DesktopDtos.RelayView> relayState() {
        return ApiResponse.ok(relay.status());
    }

    @PostMapping("/relay")
    public ApiResponse<DesktopDtos.RelayView> toggleRelay(@RequestBody DesktopDtos.RelayRequest req) {
        if (Boolean.TRUE.equals(req.enabled()) && authService.isUsingInitPassword(SecurityUtils.currentUserId())) {
            throw new BizException(ErrorCode.BAD_REQUEST, "请先把管理员密码从默认值改掉，再开启公网中继");
        }
        return ApiResponse.ok(relay.update(req));
    }

    /**
     * 桌面壳关闭窗口时调用：让 Spring 走正常关停流程（H2 落盘、连接池关闭），
     * 而不是在 Windows 上被 TerminateProcess 硬杀。
     *
     * <p>令牌由外壳生成并通过环境变量传入；没配令牌时这个端点等于不存在。
     */
    @PostMapping("/quit")
    public ApiResponse<Void> quit(@RequestHeader(value = "X-Desktop-Token", required = false) String token) {
        String expected = props.getDesktop().getToken();
        if (expected == null || expected.isBlank()) {
            throw new BizException(ErrorCode.NOT_FOUND, "未启用桌面退出接口");
        }
        if (token == null || !MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                token.getBytes(StandardCharsets.UTF_8))) {
            throw new BizException(ErrorCode.FORBIDDEN, "退出令牌不正确");
        }
        log.info("收到桌面壳退出请求，准备关停");
        Thread thread = new Thread(() -> {
            try {
                // 给响应留出写回的时间，再走正常关停
                Thread.sleep(400);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            System.exit(0);
        }, "desktop-quit");
        thread.setDaemon(false);
        thread.start();
        return ApiResponse.ok(null);
    }

    private DesktopDtos.ShareView view(DesktopDtos.ShareState state) {
        boolean initPassword = authService.isUsingInitPassword(SecurityUtils.currentUserId());
        return new DesktopDtos.ShareView(state.enabled(), state.port(), state.urls(), initPassword);
    }
}
