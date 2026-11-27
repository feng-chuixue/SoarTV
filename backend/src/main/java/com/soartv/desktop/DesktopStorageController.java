package com.soartv.desktop;

import com.soartv.asset.StorageLocation;
import com.soartv.common.ApiResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 桌面端设置页：修改本地素材目录，旧素材自动复制到新目录。 */
@RestController
@RequestMapping("/api/desktop/storage")
@ConditionalOnProperty(prefix = "app.desktop", name = "enabled", havingValue = "true")
public class DesktopStorageController {

    private final StorageLocation location;

    public DesktopStorageController(StorageLocation location) {
        this.location = location;
    }

    @PutMapping("/dir")
    public ApiResponse<StorageLocation.StorageDirChange> changeDir(@RequestBody StorageDirRequest request) {
        return ApiResponse.ok(location.changeTo(request == null ? null : request.path()));
    }

    public record StorageDirRequest(String path) {
    }
}
