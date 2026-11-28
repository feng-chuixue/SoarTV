package com.soartv.project;

import com.soartv.common.ApiResponse;
import com.soartv.security.SecurityUtils;
import jakarta.validation.constraints.Size;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 项目邀请码接口（仅云端）。桌面端通过 CloudSyncClient 以云端账号身份调用。 */
@RestController
@RequestMapping("/api/invites")
@Profile("cloud")
public class InviteController {

    private final ProjectInviteService inviteService;
    private final ProjectJoinRequestService joinService;

    public InviteController(ProjectInviteService inviteService, ProjectJoinRequestService joinService) {
        this.inviteService = inviteService;
        this.joinService = joinService;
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

    /**
     * 凭邀请码申请加入：不再直接成为成员，先落一条待审申请。
     * 返回 status=JOINED（所有者/已是成员）或 PENDING（等所有者批准）。
     */
    @PostMapping("/join")
    public ApiResponse<ProjectJoinRequestService.JoinView> join(@RequestBody JoinRequest req) {
        return ApiResponse.ok(joinService.submit(SecurityUtils.currentUserId(), req.code()));
    }

    /** 申请人轮询自己的申请状态：JOINED / PENDING / REJECTED / NONE。 */
    @GetMapping("/join-status")
    public ApiResponse<ProjectJoinRequestService.JoinView> joinStatus(@RequestParam String code) {
        return ApiResponse.ok(joinService.status(SecurityUtils.currentUserId(), code));
    }

    /** 项目所有者查看待审批的加入申请。 */
    @GetMapping("/requests")
    public ApiResponse<List<ProjectJoinRequestService.RequestView>> requests(@RequestParam Long projectId) {
        return ApiResponse.ok(joinService.pending(SecurityUtils.currentUserId(), projectId));
    }

    /** 批准一条加入申请（通过后申请人成为项目成员）。 */
    @PostMapping("/requests/{id}/approve")
    public ApiResponse<ProjectJoinRequestService.RequestView> approve(@PathVariable Long id) {
        return ApiResponse.ok(joinService.decide(SecurityUtils.currentUserId(), id, true));
    }

    /** 拒绝一条加入申请。 */
    @PostMapping("/requests/{id}/reject")
    public ApiResponse<ProjectJoinRequestService.RequestView> reject(@PathVariable Long id) {
        return ApiResponse.ok(joinService.decide(SecurityUtils.currentUserId(), id, false));
    }
}
