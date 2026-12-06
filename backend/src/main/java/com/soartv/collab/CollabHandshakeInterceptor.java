package com.soartv.collab;

import com.soartv.project.ProjectService;
import com.soartv.security.AuthUser;
import com.soartv.security.JwtService;
import com.soartv.user.entity.User;
import com.soartv.user.mapper.UserMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.Map;

/**
 * 握手鉴权：/ws/canvas/{canvasId}?ticket=...&client=...
 * 票据是 REST 换来的短时 token（绑了 canvasId），这里校验票据 + 项目成员关系，
 * 一并把昵称和颜色算好塞进 session attributes，后面的消息就不用反复查库。
 */
@Component
public class CollabHandshakeInterceptor implements HandshakeInterceptor {

    private static final Logger log = LoggerFactory.getLogger(CollabHandshakeInterceptor.class);

    private final JwtService jwtService;
    private final ProjectService projectService;
    private final UserMapper userMapper;

    public CollabHandshakeInterceptor(JwtService jwtService, ProjectService projectService, UserMapper userMapper) {
        this.jwtService = jwtService;
        this.projectService = projectService;
        this.userMapper = userMapper;
    }

    @Override
    public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                   WebSocketHandler wsHandler, Map<String, Object> attributes) {
        Long canvasId = canvasIdOf(request);
        var query = UriComponentsBuilder.fromUri(request.getURI()).build().getQueryParams();
        String ticket = first(query.getFirst("ticket"));
        String clientId = first(query.getFirst("client"));
        if (canvasId == null || ticket == null) {
            response.setStatusCode(HttpStatus.UNAUTHORIZED);
            return false;
        }
        try {
            AuthUser user = jwtService.parseCollabTicket(ticket, canvasId);
            String role = projectService.roleForCanvas(user.id(), canvasId);
            User entity = userMapper.selectById(user.id());
            String nickname = entity == null || entity.getNickname() == null || entity.getNickname().isBlank()
                    ? user.username() : entity.getNickname();

            attributes.put("canvasId", canvasId);
            attributes.put("userId", user.id());
            attributes.put("username", user.username());
            attributes.put("nickname", nickname);
            attributes.put("role", role);
            attributes.put("color", CanvasCollabHub.colorFor(user.id()));
            attributes.put("clientId", normalizeClientId(clientId, user.id()));
            attributes.put("sinceSeq", parseLong(first(query.getFirst("since"))));
            return true;
        } catch (Exception ex) {
            log.debug("协同握手被拒 canvas={}: {}", canvasId, ex.getMessage());
            response.setStatusCode(HttpStatus.FORBIDDEN);
            return false;
        }
    }

    @Override
    public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response,
                               WebSocketHandler wsHandler, Exception exception) {
        // 无需处理
    }

    private Long canvasIdOf(ServerHttpRequest request) {
        String path = request.getURI().getPath();
        int at = path.lastIndexOf('/');
        if (at < 0 || at == path.length() - 1) {
            return null;
        }
        try {
            return Long.parseLong(path.substring(at + 1));
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private String first(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    /**
     * 客户端自带 id 只用于「同一标签页重连顶掉旧连接」。
     * 限制长度，避免有人拿超长 clientId 把每一帧广播都放大一次；
     * 空值/超长时退回服务端生成的 id。
     */
    private String normalizeClientId(String value, Long userId) {
        String fallback = "c-" + userId + "-" + System.nanoTime();
        if (value == null || value.isBlank()) {
            return fallback;
        }
        return value.length() > 64 ? fallback : value;
    }

    private Long parseLong(String value) {
        if (value == null) {
            return null;
        }
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}
