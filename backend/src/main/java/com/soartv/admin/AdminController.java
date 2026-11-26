package com.soartv.admin;

import com.soartv.common.ApiResponse;
import com.soartv.common.BizException;
import com.soartv.common.ErrorCode;
import com.soartv.common.PageResult;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/admin")
public class AdminController {

    private final JdbcTemplate jdbc;
    private final PasswordEncoder passwordEncoder;

    public AdminController(JdbcTemplate jdbc, PasswordEncoder passwordEncoder) {
        this.jdbc = jdbc;
        this.passwordEncoder = passwordEncoder;
    }

    @GetMapping("/stats")
    public ApiResponse<Map<String, Object>> stats() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("users", count("SELECT COUNT(*) FROM sys_user WHERE deleted = 0"));
        body.put("projects", count("SELECT COUNT(*) FROM project WHERE deleted = 0"));
        body.put("assets", count("SELECT COUNT(*) FROM asset WHERE deleted = 0"));
        body.put("jobs", count("SELECT COUNT(*) FROM generation_job"));
        body.put("jobsSucceeded", count("SELECT COUNT(*) FROM generation_job WHERE status = 'SUCCEEDED'"));
        body.put("jobsFailed", count("SELECT COUNT(*) FROM generation_job WHERE status = 'FAILED'"));
        body.put("jobsRunning", count("SELECT COUNT(*) FROM generation_job WHERE status IN ('QUEUED','RUNNING')"));
        body.put("storageBytes", count("SELECT COALESCE(SUM(size_bytes),0) FROM asset WHERE deleted = 0"));
        body.put("recent", jdbc.queryForList("""
                SELECT id, capability, model_key, status, created_at
                FROM generation_job ORDER BY id DESC LIMIT 10
                """));
        return ApiResponse.ok(body);
    }

    @GetMapping("/users")
    public ApiResponse<PageResult<Map<String, Object>>> users(@RequestParam(required = false) String keyword,
                                                              @RequestParam(defaultValue = "1") long page,
                                                              @RequestParam(defaultValue = "20") long size) {
        long safeSize = Math.min(size, 100);
        long offset = Math.max(page - 1, 0) * safeSize;
        String like = keyword == null || keyword.isBlank() ? null : "%" + keyword.trim() + "%";
        String where = like == null ? " WHERE u.deleted = 0 " : " WHERE u.deleted = 0 AND u.username LIKE ? ";
        Object[] args = like == null ? new Object[]{safeSize, offset} : new Object[]{like, safeSize, offset};

        List<Map<String, Object>> records = jdbc.queryForList("""
                SELECT u.id, u.username, u.nickname, u.email, u.status, u.created_at,
                       (SELECT COUNT(*) FROM project p WHERE p.user_id = u.id AND p.deleted = 0) AS project_count
                FROM sys_user u
                """ + where + " ORDER BY u.id DESC LIMIT ? OFFSET ?", args);
        Long total = like == null
                ? jdbc.queryForObject("SELECT COUNT(*) FROM sys_user u WHERE u.deleted = 0", Long.class)
                : jdbc.queryForObject("SELECT COUNT(*) FROM sys_user u WHERE u.deleted = 0 AND u.username LIKE ?",
                Long.class, like);
        long totalValue = total == null ? 0 : total;
        return ApiResponse.ok(new PageResult<>(records, totalValue, page, safeSize,
                (long) Math.ceil((double) totalValue / safeSize)));
    }

    @PatchMapping("/users/{id}/status")
    public ApiResponse<Void> updateStatus(@PathVariable Long id, @Valid @RequestBody StatusRequest req) {
        Integer updated = jdbc.update("UPDATE sys_user SET status = ? WHERE id = ? AND deleted = 0",
                req.status(), id);
        if (updated == 0) {
            throw BizException.notFound("用户");
        }
        return ApiResponse.ok();
    }

    /**
     * 管理员建号。云端注册默认关闭（app.cloud.open-registration=false）时，
     * 新成员只能走这里：管理员建号 → 把用户名和初始密码线下发给同事 → 对方登录后改密。
     */
    @PostMapping("/users")
    public ApiResponse<Map<String, Object>> createUser(@Valid @RequestBody CreateUserRequest req) {
        String username = req.username() == null ? "" : req.username().trim();
        if (!username.matches("[a-zA-Z0-9_]{3,32}")) {
            throw new BizException(ErrorCode.BAD_REQUEST, "用户名只能是 3-32 位字母/数字/下划线");
        }
        if (req.password() == null || req.password().length() < 8) {
            throw new BizException(ErrorCode.BAD_REQUEST, "初始密码至少 8 位");
        }
        Long exists = jdbc.queryForObject("SELECT COUNT(*) FROM sys_user WHERE username = ? AND deleted = 0",
                Long.class, username);
        if (exists != null && exists > 0) {
            throw new BizException(ErrorCode.BAD_REQUEST, "用户名已被占用");
        }
        jdbc.update("INSERT INTO sys_user (username, password_hash, nickname, status) VALUES (?, ?, ?, 1)",
                username, passwordEncoder.encode(req.password()),
                req.nickname() == null || req.nickname().isBlank() ? username : req.nickname().trim());
        Long id = jdbc.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
        jdbc.update("INSERT IGNORE INTO sys_user_role (user_id, role_id) VALUES (?, 2)", id);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", id);
        body.put("username", username);
        return ApiResponse.ok(body);
    }

    /** 管理员重置密码：同事忘密码 / 初始密码未改时用。所有长期会话一起作废。 */
    @PostMapping("/users/{id}/password")
    public ApiResponse<Void> resetPassword(@PathVariable Long id, @Valid @RequestBody ResetPasswordRequest req) {
        if (req.password() == null || req.password().length() < 8) {
            throw new BizException(ErrorCode.BAD_REQUEST, "新密码至少 8 位");
        }
        Integer updated = jdbc.update("UPDATE sys_user SET password_hash = ? WHERE id = ? AND deleted = 0",
                passwordEncoder.encode(req.password()), id);
        if (updated == 0) {
            throw BizException.notFound("用户");
        }
        jdbc.update("DELETE FROM refresh_token WHERE user_id = ?", id);
        return ApiResponse.ok();
    }

    @GetMapping("/jobs")
    public ApiResponse<PageResult<Map<String, Object>>> jobs(@RequestParam(required = false) String status,
                                                             @RequestParam(defaultValue = "1") long page,
                                                             @RequestParam(defaultValue = "20") long size) {
        long safeSize = Math.min(size, 100);
        long offset = Math.max(page - 1, 0) * safeSize;
        boolean filtered = status != null && !status.isBlank();
        String where = filtered ? " WHERE j.status = ? " : " ";
        Object[] args = filtered ? new Object[]{status.toUpperCase(), safeSize, offset}
                : new Object[]{safeSize, offset};
        List<Map<String, Object>> records = jdbc.queryForList("""
                SELECT j.id, u.username, j.capability, j.model_key, j.status, j.progress,
                       j.error_message, j.created_at, j.finished_at
                FROM generation_job j LEFT JOIN sys_user u ON u.id = j.user_id
                """ + where + " ORDER BY j.id DESC LIMIT ? OFFSET ?", args);
        Long total = filtered
                ? jdbc.queryForObject("SELECT COUNT(*) FROM generation_job j WHERE j.status = ?", Long.class,
                status.toUpperCase())
                : jdbc.queryForObject("SELECT COUNT(*) FROM generation_job j", Long.class);
        long totalValue = total == null ? 0 : total;
        return ApiResponse.ok(new PageResult<>(records, totalValue, page, safeSize,
                (long) Math.ceil((double) totalValue / safeSize)));
    }

    private long count(String sql) {
        Long value = jdbc.queryForObject(sql, Long.class);
        return value == null ? 0 : value;
    }

    public record StatusRequest(@Min(0) @Max(1) Integer status) {
    }

    public record CreateUserRequest(String username, String nickname, String password) {
    }

    public record ResetPasswordRequest(String password) {
    }
}
