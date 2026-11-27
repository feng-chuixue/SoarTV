package com.soartv.project;

import com.soartv.common.ApiResponse;
import com.soartv.security.SecurityUtils;
import jakarta.validation.constraints.Size;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 项目邀请码接口（仅云端）。桌面端通过 CloudSyncClient 以云端账号身份调用。 */
@RestController
@RequestMapping("/api/invites")
@Profile("cloud")
public class InviteController {

    private final ProjectInviteService inviteService;

    public InviteController(ProjectInviteService inviteService) {
        this.inviteService = inviteService;
    }

    public record CreateRequest(Long projectId, String role, Boolean reset) {
    }

    public record JoinRequest(@Size(max = 32, message = "邀请码过长") String code) {
    }

    /** 项目所有者生成/重置邀请码。 */
    @PostMapping("/create")
    public ApiResponse<ProjectInviteService.InviteView> create(@RequestBody CreateRequest req) {
        if (req.projectId() == null) {
            throw com.soartv.common.BizException.badRequest("项目 id 不能为空");
        }
        return ApiResponse.ok(inviteService.create(SecurityUtils.currentUserId(), req.projectId(),
                req.role(), Boolean.TRUE.equals(req.reset())));
    }

    /** 项目所有者查询当前邀请码（没有则 data=null）。 */
    @GetMapping("/current")
    public ApiResponse<ProjectInviteService.InviteView> current(@RequestParam Long projectId) {
        return ApiResponse.ok(inviteService.current(SecurityUtils.currentUserId(), projectId));
    }

    /** 用自己的云端账号凭码加入项目，成为成员。 */
    @PostMapping("/join")
    public ApiResponse<ProjectInviteService.JoinView> join(@RequestBody JoinRequest req) {
        return ApiResponse.ok(inviteService.join(SecurityUtils.currentUserId(), req.code()));
    }
}
