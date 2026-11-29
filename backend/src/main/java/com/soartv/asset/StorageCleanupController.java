package com.soartv.asset;

import com.soartv.common.ApiResponse;
import com.soartv.common.BizException;
import com.soartv.common.ErrorCode;
import com.soartv.security.AuthUser;
import com.soartv.security.SecurityUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 存储清理：动的是整台机器上的素材目录。
 *
 * <p>服务端部署（多用户共用一台服务器）只允许管理员，普通成员不能删别人的素材；
 * 桌面端是单机/家庭模式，登录用户就是本机主人，允许普通账号清理本机素材
 * （云端对象仍按各自七牛配置判断，没有配置就不会动云端）。
 */
@RestController
@RequestMapping("/api/storage")
public class StorageCleanupController {

    private final StorageCleanupService cleanup;
    private final boolean desktop;

    public StorageCleanupController(StorageCleanupService cleanup,
                                    @Value("${app.desktop.enabled:false}") boolean desktop) {
        this.cleanup = cleanup;
        this.desktop = desktop;
    }

    public record ApplyRequest(boolean local, boolean cloud, Integer graceDays) {
    }

    @GetMapping("/cleanup")
    public ApiResponse<StorageCleanupService.Preview> preview() {
        return ApiResponse.ok(cleanup.preview(requireCleanAccess().id()));
    }

    /** 执行清理：本地孤儿进回收站，云端无引用对象直接删。 */
    @PostMapping("/cleanup")
    public ApiResponse<StorageCleanupService.ApplyResult> apply(@RequestBody(required = false) ApplyRequest req) {
        ApplyRequest request = req == null ? new ApplyRequest(true, false, StorageCleanupService.DEFAULT_GRACE_DAYS) : req;
        return ApiResponse.ok(cleanup.apply(requireCleanAccess().id(), request.local(), request.cloud(),
                request.graceDays() == null ? StorageCleanupService.DEFAULT_GRACE_DAYS : request.graceDays()));
    }

    /** 清空回收站（保留期内的仍保留，传 force=true 才连未到期的也删）。 */
    @PostMapping("/cleanup/trash")
    public ApiResponse<Map<String, Object>> emptyTrash() {
        requireCleanAccess();
        long freed = cleanup.emptyTrash();
        return ApiResponse.ok(Map.of("freedBytes", freed));
    }

    /** 清空缩略图缓存：下次打开画布会按需重建。 */
    @PostMapping("/cleanup/thumbs")
    public ApiResponse<Map<String, Object>> clearThumbs() {
        requireCleanAccess();
        long freed = cleanup.clearThumbs();
        return ApiResponse.ok(Map.of("freedBytes", freed));
    }

    private AuthUser requireCleanAccess() {
        AuthUser user = SecurityUtils.currentUser();
        // 桌面端单机：登录用户即可；服务端部署：仍限管理员
        if (!desktop && !user.isAdmin()) {
            throw new BizException(ErrorCode.FORBIDDEN, "只有管理员可以清理存储");
        }
        return user;
    }
}
