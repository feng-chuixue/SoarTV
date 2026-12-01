package com.soartv.project;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.LocalDateTime;
import java.util.List;

public final class ProjectDtos {

    private ProjectDtos() {
    }

    public record CreateProjectRequest(
            @NotBlank(message = "不能为空") @Size(max = 200, message = "最多 200 个字符") String name,
            @Size(max = 1000, message = "最多 1000 个字符") String description,
            @Size(max = 128, message = "最多 128 个字符") String folder) {
    }

    public record UpdateProjectRequest(
            @Size(max = 200, message = "最多 200 个字符") String name,
            @Size(max = 1000, message = "最多 1000 个字符") String description,
            @Size(max = 128, message = "最多 128 个字符") String folder,
            @Size(max = 512, message = "最多 512 个字符") String coverUrl,
            String status) {
    }

    /** role 是当前登录用户在项目里的角色：OWNER/EDITOR/VIEWER，前端据此决定是否可编辑。 */
    public record ProjectView(Long id, String name, String description, String coverUrl, String folder,
                              String status, long canvasCount, String role,
                              LocalDateTime createdAt, LocalDateTime updatedAt,
                              /** 绑定的云端项目 id：非空表示这是一个协同项目 */
                              Long cloudProjectId,
                              /** 最后打开的画布 id：项目库再次进入时回到这张 */
                              Long lastCanvasId) {
    }

    public record CanvasView(Long id, Long projectId, String name, String viewport, Integer sort, Integer version,
                             Long cloudCanvasId) {
    }

    public record RenameCanvasRequest(
            @NotBlank(message = "不能为空") @Size(max = 120, message = "最多 120 个字符") String name) {
    }

    public record NodeView(String key, String type, String title, double x, double y, Double width, Double height,
                           int zIndex, String status, Object data) {
    }

    public record EdgeView(String key, String source, String target, String sourceHandle, String targetHandle,
                           String label, Object data) {
    }

    public record CanvasDetail(CanvasView canvas, List<NodeView> nodes, List<EdgeView> edges, String role) {
    }

    /**
     * baseVersion 为 null 表示不校验（导入、老客户端）；带上则做乐观锁比对，
     * 库里版本已经变了就返回 409，避免两个人同时编辑时后保存的覆盖前者。
     */
    public record SaveGraphRequest(List<NodeView> nodes, List<EdgeView> edges, String viewport, Integer baseVersion) {
    }

    public record SaveGraphResult(int version) {
    }

    // ---------- 成员 ----------

    public record MemberView(Long userId, String username, String nickname, String avatarUrl, String role,
                             LocalDateTime joinedAt) {
    }

    public record AddMemberRequest(
            @NotBlank(message = "不能为空") @Size(max = 64, message = "最多 64 个字符") String username,
            String role) {
    }

    public record UpdateMemberRoleRequest(String role) {
    }
}
