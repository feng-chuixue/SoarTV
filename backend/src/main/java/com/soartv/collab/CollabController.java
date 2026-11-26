package com.soartv.collab;

import com.soartv.common.ApiResponse;
import com.soartv.project.ProjectService;
import com.soartv.security.AuthUser;
import com.soartv.security.JwtService;
import com.soartv.security.SecurityUtils;
import com.soartv.user.entity.User;
import com.soartv.user.mapper.UserMapper;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 换一张协同票据。浏览器 WebSocket 握手没法带 Authorization 头，
 * 所以先用正常的 Bearer 换一张「用户 + 画布」绑定的短时票据，塞进 ws 的 query 里。
 */
@RestController
@RequestMapping("/api/canvases")
public class CollabController {

    /** 票据比 access token 活得久一点：长会话期间断线重连不用重新换。 */
    private static final int TICKET_MINUTES = 120;

    private final JwtService jwtService;
    private final ProjectService projectService;
    private final UserMapper userMapper;

    public CollabController(JwtService jwtService, ProjectService projectService, UserMapper userMapper) {
        this.jwtService = jwtService;
        this.projectService = projectService;
        this.userMapper = userMapper;
    }

    public record SelfView(Long userId, String username, String nickname, String color) {
    }

    public record TicketView(String ticket, int ttlSeconds, String role, SelfView self) {
    }

    @PostMapping("/{id}/collab-ticket")
    public ApiResponse<TicketView> ticket(@PathVariable Long id) {
        AuthUser auth = SecurityUtils.currentUser();
        String role = projectService.roleForCanvas(auth.id(), id);
        User entity = userMapper.selectById(auth.id());
        String nickname = entity == null || entity.getNickname() == null || entity.getNickname().isBlank()
                ? auth.username() : entity.getNickname();
        String ticket = jwtService.issueCollabTicket(auth.id(), auth.username(), id, TICKET_MINUTES);
        return ApiResponse.ok(new TicketView(ticket, TICKET_MINUTES * 60, role,
                new SelfView(auth.id(), auth.username(), nickname, CanvasCollabHub.colorFor(auth.id()))));
    }
}
