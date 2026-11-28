package com.soartv.project;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.soartv.common.BizException;
import com.soartv.common.ErrorCode;
import com.soartv.project.entity.Project;
import com.soartv.project.entity.ProjectInvite;
import com.soartv.project.entity.ProjectJoinRequest;
import com.soartv.project.entity.ProjectMember;
import com.soartv.project.mapper.ProjectInviteMapper;
import com.soartv.project.mapper.ProjectJoinRequestMapper;
import com.soartv.project.mapper.ProjectMapper;
import com.soartv.project.mapper.ProjectMemberMapper;
import com.soartv.user.entity.User;
import com.soartv.user.mapper.UserMapper;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 邀请码加入审批（仅云端）。
 *
 * <p>旧行为是「凭码即成员」，任何人拿到码都能直接看画布；现在改成先落一条 PENDING 申请，
 * 项目所有者在协作面板里批准后才写 project_member。申请人靠 {@link #status} 轮询自己的状态，
 * 批准后桌面端再走一次完整的加入流程。
 */
@Service
@Profile("cloud")
public class ProjectJoinRequestService {

    /** 返回给客户端的最终状态：已加入 / 等待审批 / 被拒绝 / 没有申请。 */
    public static final String STATE_JOINED = "JOINED";
    public static final String STATE_PENDING = "PENDING";
    public static final String STATE_REJECTED = "REJECTED";
    public static final String STATE_NONE = "NONE";

    private static final String STATUS_PENDING = "PENDING";
    private static final String STATUS_APPROVED = "APPROVED";
    private static final String STATUS_REJECTED = "REJECTED";

    private final ProjectInviteMapper inviteMapper;
    private final ProjectJoinRequestMapper requestMapper;
    private final ProjectMapper projectMapper;
    private final ProjectMemberMapper memberMapper;
    private final UserMapper userMapper;
    private final ProjectService projectService;

    public ProjectJoinRequestService(ProjectInviteMapper inviteMapper, ProjectJoinRequestMapper requestMapper,
                                     ProjectMapper projectMapper, ProjectMemberMapper memberMapper,
                                     UserMapper userMapper, ProjectService projectService) {
        this.inviteMapper = inviteMapper;
        this.requestMapper = requestMapper;
        this.projectMapper = projectMapper;
        this.memberMapper = memberMapper;
        this.userMapper = userMapper;
        this.projectService = projectService;
    }

    /**
     * 凭邀请码申请加入：所有者自己 / 已是成员直接返回 JOINED（兼容老客户端），
     * 其他情况只创建（或重置为）一条待审申请，不写成员表。
     */
    @Transactional
    public JoinView submit(Long userId, String rawCode) {
        ProjectInvite invite = requireInvite(rawCode);
        Project project = requireProjectOf(invite);
        if (Objects.equals(project.getUserId(), userId)) {
            return new JoinView(project.getId(), project.getName(), ProjectService.ROLE_OWNER, STATE_JOINED);
        }
        ProjectMember member = memberOf(project.getId(), userId);
        if (member != null) {
            return new JoinView(project.getId(), project.getName(), member.getRole(), STATE_JOINED);
        }
        String role = invite.getRole() == null || !ProjectService.isValidRole(invite.getRole())
                || ProjectService.ROLE_OWNER.equals(invite.getRole())
                ? ProjectService.ROLE_EDITOR : invite.getRole();

        ProjectJoinRequest request = requestOf(project.getId(), userId);
        if (request == null) {
            request = new ProjectJoinRequest();
            request.setProjectId(project.getId());
            request.setUserId(userId);
            request.setRole(role);
            request.setStatus(STATUS_PENDING);
            request.setCreatedAt(LocalDateTime.now());
            requestMapper.insert(request);
        } else if (!STATUS_PENDING.equals(request.getStatus())) {
            // 之前被拒 / 通过后又被移出：允许重新申请，重置成待审
            request.setStatus(STATUS_PENDING);
            request.setRole(role);
            request.setCreatedAt(LocalDateTime.now());
            request.setDecidedAt(null);
            request.setDecidedBy(null);
            requestMapper.updateById(request);
        }
        return new JoinView(project.getId(), project.getName(), role, STATE_PENDING);
    }

    /** 申请人轮询自己的申请状态。 */
    public JoinView status(Long userId, String rawCode) {
        ProjectInvite invite = requireInvite(rawCode);
        Project project = requireProjectOf(invite);
        if (Objects.equals(project.getUserId(), userId)) {
            return new JoinView(project.getId(), project.getName(), ProjectService.ROLE_OWNER, STATE_JOINED);
        }
        ProjectMember member = memberOf(project.getId(), userId);
        if (member != null) {
            return new JoinView(project.getId(), project.getName(), member.getRole(), STATE_JOINED);
        }
        ProjectJoinRequest request = requestOf(project.getId(), userId);
        if (request == null) {
            return new JoinView(project.getId(), project.getName(), invite.getRole(), STATE_NONE);
        }
        String state = switch (request.getStatus() == null ? "" : request.getStatus()) {
            case STATUS_PENDING -> STATE_PENDING;
            case STATUS_REJECTED -> STATE_REJECTED;
            case STATUS_APPROVED -> STATE_REJECTED; // 批准过但成员行不在了（被移出），视为需要重新申请
            default -> STATE_NONE;
        };
        return new JoinView(project.getId(), project.getName(), request.getRole(), state);
    }

    /** 所有者查看待审批列表。 */
    public List<RequestView> pending(Long ownerId, Long projectId) {
        projectService.requireProject(ownerId, projectId, ProjectService.ROLE_OWNER);
        List<ProjectJoinRequest> requests = requestMapper.selectList(new LambdaQueryWrapper<ProjectJoinRequest>()
                .eq(ProjectJoinRequest::getProjectId, projectId)
                .eq(ProjectJoinRequest::getStatus, STATUS_PENDING)
                .orderByAsc(ProjectJoinRequest::getCreatedAt));
        if (requests.isEmpty()) {
            return List.of();
        }
        List<Long> userIds = requests.stream().map(ProjectJoinRequest::getUserId).distinct().toList();
        Map<Long, User> users = userMapper.selectBatchIds(userIds).stream()
                .collect(Collectors.toMap(User::getId, Function.identity(), (a, b) -> a));
        List<RequestView> views = new ArrayList<>();
        for (ProjectJoinRequest request : requests) {
            views.add(viewOf(request, users.get(request.getUserId())));
        }
        return views;
    }

    /** 批准 / 拒绝一条申请。批准时把申请人的项目成员行补上（项目已有记录则按申请角色更新）。 */
    @Transactional
    public RequestView decide(Long ownerId, Long requestId, boolean approve) {
        ProjectJoinRequest request = requestMapper.selectById(requestId);
        if (request == null) {
            throw BizException.notFound("加入申请");
        }
        projectService.requireProject(ownerId, request.getProjectId(), ProjectService.ROLE_OWNER);
        if (!STATUS_PENDING.equals(request.getStatus())) {
            throw BizException.badRequest("这条申请已经处理过了");
        }
        if (approve) {
            String role = request.getRole() == null || !ProjectService.isValidRole(request.getRole())
                    || ProjectService.ROLE_OWNER.equals(request.getRole())
                    ? ProjectService.ROLE_EDITOR : request.getRole();
            ProjectMember member = memberOf(request.getProjectId(), request.getUserId());
            if (member == null) {
                ProjectMember created = new ProjectMember();
                created.setProjectId(request.getProjectId());
                created.setUserId(request.getUserId());
                created.setRole(role);
                memberMapper.insert(created);
            } else if (!ProjectService.ROLE_OWNER.equals(member.getRole())) {
                member.setRole(role);
                memberMapper.updateById(member);
            }
            request.setStatus(STATUS_APPROVED);
        } else {
            request.setStatus(STATUS_REJECTED);
        }
        request.setDecidedAt(LocalDateTime.now());
        request.setDecidedBy(ownerId);
        requestMapper.updateById(request);
        return viewOf(request, userMapper.selectById(request.getUserId()));
    }

    private ProjectInvite requireInvite(String rawCode) {
        if (rawCode == null || rawCode.isBlank()) {
            throw BizException.badRequest("邀请码不能为空");
        }
        String code = rawCode.trim().toUpperCase();
        ProjectInvite invite = inviteMapper.selectOne(new LambdaQueryWrapper<ProjectInvite>()
                .eq(ProjectInvite::getCode, code)
                .eq(ProjectInvite::getActive, 1)
                .last("limit 1"));
        if (invite == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "邀请码无效或已失效");
        }
        return invite;
    }

    private Project requireProjectOf(ProjectInvite invite) {
        Project project = projectMapper.selectById(invite.getProjectId());
        if (project == null || project.getDeleted() != null && project.getDeleted() == 1) {
            throw BizException.notFound("邀请码对应的项目");
        }
        return project;
    }

    private ProjectMember memberOf(Long projectId, Long userId) {
        return memberMapper.selectOne(new LambdaQueryWrapper<ProjectMember>()
                .eq(ProjectMember::getProjectId, projectId)
                .eq(ProjectMember::getUserId, userId)
                .last("limit 1"));
    }

    private ProjectJoinRequest requestOf(Long projectId, Long userId) {
        return requestMapper.selectOne(new LambdaQueryWrapper<ProjectJoinRequest>()
                .eq(ProjectJoinRequest::getProjectId, projectId)
                .eq(ProjectJoinRequest::getUserId, userId)
                .last("limit 1"));
    }

    private static RequestView viewOf(ProjectJoinRequest request, User user) {
        return new RequestView(request.getId(), request.getProjectId(), request.getUserId(),
                user == null ? null : user.getUsername(),
                user == null ? null : user.getNickname(),
                user == null ? null : user.getAvatarUrl(),
                request.getRole(), request.getStatus(), request.getCreatedAt());
    }

    public record JoinView(Long projectId, String projectName, String role, String status) {
    }

    public record RequestView(Long id, Long projectId, Long userId, String username, String nickname,
                              String avatarUrl, String role, String status, LocalDateTime createdAt) {
    }
}
