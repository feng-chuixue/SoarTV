package com.soartv.desktop;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

import java.util.List;

public final class DesktopDtos {

    private DesktopDtos() {
    }

    /** 服务层的共享状态（不带用户相关的密码标记）。 */
    public record ShareState(boolean enabled, int port, List<String> urls) {
    }

    /** 给前端的共享状态：多一个「是否仍在使用默认管理员密码」，用来拦住不该开的共享。 */
    public record ShareView(boolean enabled, int port, List<String> urls, boolean passwordIsDefault) {
    }

    public record ShareRequest(Boolean enabled, @Min(1) @Max(65535) Integer port) {
    }

    public record RelayView(boolean configured, boolean enabled, boolean connected,
                            String url, String room, int publicPort, String publicUrl, String lastError) {
    }

    public record RelayRequest(Boolean enabled, String url, String room, String token, Integer publicPort) {
    }
}
