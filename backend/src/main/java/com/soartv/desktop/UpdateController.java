package com.soartv.desktop;

import com.soartv.common.ApiResponse;
import com.soartv.common.BizException;
import com.soartv.common.ErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 桌面端热更新接口：检查更新 / 应用更新（只更新前端产物，无需重启）。
 *
 * <p>只在 app.desktop.enabled=true（桌面端 local profile）时装配。
 * 应用更新需要登录态；下载与切换由后端完成，前端拿到成功响应后 location.reload()。
 */
@RestController
@RequestMapping("/api/desktop/update")
@ConditionalOnProperty(prefix = "app.desktop", name = "enabled", havingValue = "true")
public class UpdateController {

    private static final Logger log = LoggerFactory.getLogger(UpdateController.class);

    private final UpdateService service;

    public UpdateController(UpdateService service) {
        this.service = service;
    }

    /** 当前生效的前端版本与 UI 目录。 */
    @GetMapping("/current")
    public ApiResponse<UpdateService.CurrentView> current() {
        return ApiResponse.ok(service.current());
    }

    /** 拉取更新清单并与本地版本比较；远端不可达时返回明确错误。 */
    @GetMapping("/check")
    public ApiResponse<UpdateService.CheckView> check() {
        try {
            return ApiResponse.ok(service.check());
        } catch (IllegalStateException e) {
            log.warn("检查更新失败：{}", e.getMessage());
            throw new BizException(ErrorCode.BAD_REQUEST, e.getMessage());
        }
    }

    /**
     * 重启应用：返回响应后进程以退出码 75 结束，Tauri 外壳看到这个码会重新拉起 App。
     * 更新（前端热更 / 手动替换的后端 jar）都要经过一次完整重启才生效。
     */
    @PostMapping("/restart")
    public ApiResponse<Void> restart() {
        log.info("桌面端请求重启更新");
        Thread restart = new Thread(() -> {
            try {
                Thread.sleep(300);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            System.exit(75);
        }, "desktop-restart");
        restart.setDaemon(false);
        restart.start();
        return ApiResponse.ok(null);
    }

    /** 下载并应用更新：解压到数据目录并切换生效目录，前端随后刷新页面即可。 */
    @PostMapping("/apply")
    public ApiResponse<UpdateService.ApplyView> apply() {
        try {
            UpdateService.CheckView check = service.check();
            return ApiResponse.ok(service.apply(check));
        } catch (IllegalStateException | java.io.UncheckedIOException e) {
            log.warn("应用更新失败：{}", e.getMessage());
            throw new BizException(ErrorCode.BAD_REQUEST, e.getMessage());
        }
    }
}
