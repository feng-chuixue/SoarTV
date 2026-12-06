package com.soartv.project;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.soartv.collab.CanvasCollabHub;
import com.soartv.common.BizException;
import com.soartv.common.ErrorCode;
import com.soartv.project.entity.Project;
import com.soartv.project.entity.ProjectMember;
import com.soartv.project.mapper.ProjectMemberMapper;
import com.soartv.user.entity.User;
import com.soartv.user.mapper.UserMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 项目成员管理。只有 OWNER 能改，OWNER 本身由 project.user_id 决定、不可被移除或降级。
 */
@Service
public class ProjectMemberService {

    private final ProjectService projectService;
    private final ProjectMemberMapper memberMapper;
    private final UserMapper userMapper;
    private final CanvasCollabHub collabHub;

    public ProjectMemberService(ProjectService projectService, ProjectMemberMapper memberMapper,
                                UserMapper userMapper, CanvasCollabHub collabHub) {
        this.projectService = projectService;
        this.memberMapper = memberMapper;
        this.userMapper = userMapper;
        this.collabHub = collabHub;
    }

    public List<ProjectDtos.MemberView> list(Long userId, Long projectId) {
        Project project = projectService.requireProject(userId, projectId, ProjectService.ROLE_VIEWER);
        List<ProjectMember> members = memberMapper.selectList(new LambdaQueryWrapper<ProjectMember>()
                .eq(ProjectMember::getProjectId, projectId));
        List<Long> userIds = new ArrayList<>(members.stream().map(ProjectMember::getUserId).toList());
        if (!userIds.contains(project.getUserId())) {
            userIds.add(project.getUserId());
        }
        Map<Long, User> users = userMapper.selectBatchIds(userIds).stream()
                .collect(Collectors.toMap(User::getId, Function.identity(), (a, b) -> a));

        List<ProjectDtos.MemberView> views = new ArrayList<>();
        // 所有者永远排第一，即使历史数据里缺这一行也补出来
        ProjectDtos.MemberView owner = viewOf(project.getUserId(), ProjectService.ROLE_OWNER, users, null);
        if (owner != null) {
            views.add(owner);
        }
        for (ProjectMember member : members) {
            if (member.getUserId().equals(project.getUserId())) {
                continue;
            }
            ProjectDtos.MemberView view = viewOf(member.getUserId(), member.getRole(), users, member);
            if (view != null) {
                views.add(view);
            }
        }
        views.sort(Comparator.comparingInt((ProjectDtos.MemberView m) -> -ProjectService.roleRank(m.role()))
                .thenComparing(ProjectDtos.MemberView::username, Comparator.nullsLast(String::compareTo)));
        return views;
    }

    @Transactional
    public ProjectDtos.MemberView add(Long userId, Long projectId, ProjectDtos.AddMemberRequest req) {
        Project project = projectService.requireProject(userId, projectId, ProjectService.ROLE_OWNER);
        String role = req.role() == null || req.role().isBlank() ? ProjectService.ROLE_EDITOR : req.role().trim();
        if (!ProjectService.isValidRole(role) || ProjectService.ROLE_OWNER.equals(role)) {
            throw BizException.badRequest("角色只能是 EDITOR 或 VIEWER");
        }
        User target = userMapper.selectOne(new LambdaQueryWrapper<User>()
                .eq(User::getUsername, req.username().trim()).last("limit 1"));
        if (target == null) {
            throw BizException.badRequest("用户不存在：" + req.username().trim());
        }
        if (target.getId().equals(project.getUserId())) {
            throw BizException.badRequest("该用户已经是项目所有者");
        }
        ProjectMember existing = memberMapper.selectOne(new LambdaQueryWrapper<ProjectMember>()
                .eq(ProjectMember::getProjectId, projectId)
                .eq(ProjectMember::getUserId, target.getId())
                .last("limit 1"));
        if (existing != null) {
            boolean roleChanged = !role.equals(existing.getRole());
            existing.setRole(role);
            memberMapper.updateById(existing);
            // 角色真变了才踢：长连接里的 role 是握手时的旧值，不踢的话被降成 VIEWER 还能继续写。
            // 但重复「添加成员」而角色没变时没有任何理由踢人 —— 那会让正在画布上编辑的人无故掉线。
            if (roleChanged) {
                collabHub.evictUser(projectId, target.getId(), "你在项目里的角色已变更，请重新进入画布");
            }
            return viewOf(target.getId(), role, Map.of(target.getId(), target), existing);
        }
        ProjectMember member = new ProjectMember();
        member.setProjectId(projectId);
        member.setUserId(target.getId());
        member.setRole(role);
        memberMapper.insert(member);
        ProjectMember saved = memberMapper.selectById(member.getId());
        return viewOf(target.getId(), role, Map.of(target.getId(), target), saved);
    }

    public ProjectDtos.MemberView updateRole(Long userId, Long projectId, Long memberUserId,
                                             ProjectDtos.UpdateMemberRoleRequest req) {
        Project project = projectService.requireProject(userId, projectId, ProjectService.ROLE_OWNER);
        String role = req.role() == null ? "" : req.role().trim();
        if (!ProjectService.isValidRole(role) || ProjectService.ROLE_OWNER.equals(role)) {
            throw BizException.badRequest("角色只能是 EDITOR 或 VIEWER");
        }
        if (memberUserId.equals(project.getUserId())) {
            throw BizException.badRequest("不能修改项目所有者的角色");
        }
        ProjectMember member = requireMember(projectId, memberUserId);
        member.setRole(role);
        memberMapper.updateById(member);
        // 角色变了就断开他的协同连接：重连时会按新角色重新鉴权（降成只读立即生效）
        collabHub.evictUser(projectId, memberUserId, "你在项目里的角色已变更，请重新进入画布");
        User target = userMapper.selectById(memberUserId);
        return viewOf(memberUserId, role, target == null ? Map.of() : Map.of(memberUserId, target), member);
    }

    @Transactional
    public void remove(Long userId, Long projectId, Long memberUserId) {
        Project project = projectService.requireProject(userId, projectId, ProjectService.ROLE_OWNER);
        if (memberUserId.equals(project.getUserId())) {
            throw new BizException(ErrorCode.BAD_REQUEST, "不能移除项目所有者");
        }
        requireMember(projectId, memberUserId);
        memberMapper.delete(new LambdaQueryWrapper<ProjectMember>()
                .eq(ProjectMember::getProjectId, projectId)
                .eq(ProjectMember::getUserId, memberUserId));
        collabHub.evictUser(projectId, memberUserId, "你已被移出该项目");
    }

    private ProjectMember requireMember(Long projectId, Long memberUserId) {
        ProjectMember member = memberMapper.selectOne(new LambdaQueryWrapper<ProjectMember>()
                .eq(ProjectMember::getProjectId, projectId)
                .eq(ProjectMember::getUserId, memberUserId)
                .last("limit 1"));
        if (member == null) {
            throw BizException.notFound("项目成员");
        }
        return member;
    }

    private ProjectDtos.MemberView viewOf(Long memberUserId, String role, Map<Long, User> users,
                                          ProjectMember member) {
        User user = users.get(memberUserId);
        if (user == null) {
            // 用户被删除时成员行会残留，直接跳过，不给前端一个空白账号
            return null;
        }
        return new ProjectDtos.MemberView(user.getId(), user.getUsername(), user.getNickname(), user.getAvatarUrl(),
                role, member == null ? null : member.getCreatedAt());
    }
}
