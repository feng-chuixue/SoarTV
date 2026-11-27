package com.soartv.asset;

import com.soartv.common.ApiResponse;
import com.soartv.common.BizException;
import com.soartv.common.ErrorCode;
import com.soartv.security.AuthUser;
import com.soartv.security.SecurityUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 存储清理：只保留给管理员（桌面端就是本机唯一账号），因为清理的对象是整台机器上的素材目录，
 * 多用户云端部署里普通成员不该有删除别人素材的能力。
 */
@RestController
@RequestMapping("/api/storage")
public class StorageCleanupController {

    private final StorageCleanupService cleanup;

    public StorageCleanupController(StorageCleanupService cleanup) {
        this.cleanup = cleanup;
    }

    public record ApplyRequest(boolean local, boolean cloud, Integer graceDays) {
    }

    @GetMapping("/cleanup")
    public ApiResponse<StorageCleanupService.Preview> preview() {
        return ApiResponse.ok(cleanup.preview(requireAdmin().id()));
    }

    /** 执行清理：本地孤儿进回收站，云端无引用对象直接删。 */
    @PostMapping("/cleanup")
    public ApiResponse<StorageCleanupService.ApplyResult> apply(@RequestBody(required = false) ApplyRequest req) {
        ApplyRequest request = req == null ? new ApplyRequest(true, false, StorageCleanupService.DEFAULT_GRACE_DAYS) : req;
        return ApiResponse.ok(cleanup.apply(requireAdmin().id(), request.local(), request.cloud(),
                request.graceDays() == null ? StorageCleanupService.DEFAULT_GRACE_DAYS : request.graceDays()));
    }

    /** 清空回收站（保留期内的仍保留，传 force=true 才连未到期的也删）。 */
    @PostMapping("/cleanup/trash")
    public ApiResponse<Map<String, Object>> emptyTrash() {
        requireAdmin();
        long freed = cleanup.emptyTrash();
        return ApiResponse.ok(Map.of("freedBytes", freed));
    }

    /** 清空缩略图缓存：下次打开画布会按需重建。 */
    @PostMapping("/cleanup/thumbs")
    public ApiResponse<Map<String, Object>> clearThumbs() {
        requireAdmin();
        long freed = cleanup.clearThumbs();
        return ApiResponse.ok(Map.of("freedBytes", freed));
    }

    private AuthUser requireAdmin() {
        AuthUser user = SecurityUtils.currentUser();
        if (!user.isAdmin()) {
            throw new BizException(ErrorCode.FORBIDDEN, "只有管理员可以清理存储");
        }
        return user;
    }
}
