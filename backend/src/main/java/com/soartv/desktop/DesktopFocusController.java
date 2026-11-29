package com.soartv.desktop;

import com.soartv.common.ApiResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 编辑菜单焦点状态：前端把「焦点是否在输入框」写进来，Tauri 外壳轮询后决定
 * macOS 菜单要不要挂 Edit。
 *
 * <p>为什么绕后端：桌面端窗口加载的是后端托管的 http://127.0.0.1:端口 页面，
 * Tauri 的 IPC 脚本不会注入到这种远程页面，前端调不到外壳命令，只能借本地后端当信使。
 * 只存一个布尔值，接口限定在桌面端装配，并且只接受本机请求（后端监听 127.0.0.1）。
 */
@RestController
@RequestMapping("/api/desktop")
@ConditionalOnProperty(prefix = "app.desktop", name = "enabled", havingValue = "true")
public class DesktopFocusController {

    private final AtomicBoolean editing = new AtomicBoolean(false);

    public record FocusRequest(boolean editing) {
    }

    /** 前端在 focusin / focusout 时写一次当前状态。 */
    @PostMapping("/edit-menu-focus")
    public ApiResponse<Void> update(@RequestBody(required = false) FocusRequest req) {
        editing.set(req != null && req.editing());
        return ApiResponse.ok();
    }

    /** Tauri 外壳轮询这个状态，变化时切换菜单。 */
    @GetMapping("/edit-menu-focus")
    public ApiResponse<Boolean> state() {
        return ApiResponse.ok(editing.get());
    }
}
