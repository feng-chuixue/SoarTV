package com.soartv.setting;

import com.soartv.common.ApiResponse;
import com.soartv.security.SecurityUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/settings")
public class SettingController {

    private final SettingService settingService;

    public SettingController(SettingService settingService) {
        this.settingService = settingService;
    }

    @GetMapping("/{scope}")
    public ApiResponse<Object> read(@PathVariable String scope) {
        return ApiResponse.ok(settingService.read(SecurityUtils.currentUserId(), scope));
    }

    @PutMapping("/{scope}")
    public ApiResponse<Object> save(@PathVariable String scope, @RequestBody(required = false) Object payload) {
        return ApiResponse.ok(settingService.save(SecurityUtils.currentUserId(), scope, payload));
    }
}
