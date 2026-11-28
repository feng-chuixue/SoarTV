package com.soartv.project;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.soartv.project.entity.ProjectInvite;
import com.soartv.project.mapper.ProjectInviteMapper;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;

/**
 * 项目邀请码服务（仅云端）：按项目生成一个短码，不同云端账号凭码发起加入申请；
 * 申请由 {@link ProjectJoinRequestService} 落库，项目所有者批准后才成为成员。
 * 邀请码只锁定「哪个项目 + 什么角色」，不含密码。
 */
@Service
@Profile("cloud")
public class ProjectInviteService {

    /** 去掉了 0/O/1/I/l 等易混淆字符，方便口头/文字传播。 */
    private static final char[] ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789".toCharArray();
    private static final SecureRandom RANDOM = new SecureRandom();

    private final ProjectInviteMapper inviteMapper;
    private final ProjectService projectService;

    public ProjectInviteService(ProjectInviteMapper inviteMapper, ProjectService projectService) {
        this.inviteMapper = inviteMapper;
        this.projectService = projectService;
    }

    /** 生成/获取项目邀请码：只有项目所有者能操作。已存在则复用（reset=true 时重置为新码）。 */
    @Transactional
    public InviteView create(Long userId, Long projectId, String role, boolean reset) {
        projectService.requireProject(userId, projectId, ProjectService.ROLE_OWNER);
        String finalRole = ProjectService.isValidRole(role) && !ProjectService.ROLE_OWNER.equals(role)
                ? role : ProjectService.ROLE_EDITOR;

        ProjectInvite existing = inviteMapper.selectOne(new LambdaQueryWrapper<ProjectInvite>()
                .eq(ProjectInvite::getProjectId, projectId)
                .eq(ProjectInvite::getActive, 1)
                .last("limit 1"));
        String code;
        if (existing != null && !reset) {
            code = existing.getCode();
        } else {
            code = generateCode();
            if (existing != null) {
                // 重置：作废旧码，插新码（唯一键 project_id 冲突，先删再插）
                inviteMapper.deleteById(existing.getId());
            }
            ProjectInvite invite = new ProjectInvite();
            invite.setProjectId(projectId);
            invite.setCode(code);
            invite.setRole(finalRole);
            invite.setCreatedBy(userId);
            invite.setActive(1);
            inviteMapper.insert(invite);
        }
        return new InviteView(code, projectId, finalRole);
    }

    /** 查询当前项目的邀请码（所有者用，进入协作面板时回显）。没有则 null。 */
    public InviteView current(Long userId, Long projectId) {
        projectService.requireProject(userId, projectId, ProjectService.ROLE_OWNER);
        ProjectInvite invite = inviteMapper.selectOne(new LambdaQueryWrapper<ProjectInvite>()
                .eq(ProjectInvite::getProjectId, projectId)
                .eq(ProjectInvite::getActive, 1)
                .last("limit 1"));
        return invite == null ? null : new InviteView(invite.getCode(), projectId, invite.getRole());
    }

    private static String generateCode() {
        StringBuilder sb = new StringBuilder(8);
        for (int i = 0; i < 8; i++) {
            sb.append(ALPHABET[RANDOM.nextInt(ALPHABET.length)]);
        }
        return sb.toString();
    }

    public record InviteView(String code, Long projectId, String role) {
    }
}
