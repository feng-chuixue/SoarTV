package com.soartv.collab;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 协同 WebSocket 入口。协议是逐行 JSON：
 * <pre>
 * c→s {"t":"op","op":{...}}                       一次画布编辑
 * c→s {"t":"presence","cursor":{"x":1,"y":2}|null,"selection":["id"]}
 * c→s {"t":"node","nodeKey":"...","status":"DONE","progress":100,"data":{...}}  生成状态（桥接转发）
 * c→s {"t":"ping"}
 * s→c welcome / join / leave / op / presence / node / saved / error / evicted
 * </pre>
 */
@Component
public class CanvasCollabWebSocketHandler extends TextWebSocketHandler {

    private static final Logger log = LoggerFactory.getLogger(CanvasCollabWebSocketHandler.class);

    private final CanvasCollabHub hub;
    private final ObjectMapper objectMapper;

    public CanvasCollabWebSocketHandler(CanvasCollabHub hub, ObjectMapper objectMapper) {
        this.hub = hub;
        this.objectMapper = objectMapper;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        Map<String, Object> attrs = session.getAttributes();
        Long canvasId = (Long) attrs.get("canvasId");
        if (canvasId == null) {
            closeQuietly(session);
            return;
        }
        // 同一 session 可能被广播线程和心跳同时写，装饰器负责串行化
        WebSocketSession safe = new ConcurrentWebSocketSessionDecorator(session, 8000, 512 * 1024);
        CanvasCollabHub.Member member = new CanvasCollabHub.Member(
                String.valueOf(attrs.getOrDefault("clientId", "c-unknown")),
                (Long) attrs.get("userId"),
                String.valueOf(attrs.get("username")),
                String.valueOf(attrs.get("nickname")),
                String.valueOf(attrs.get("color")),
                String.valueOf(attrs.get("role")),
                safe);
        Long since = (Long) attrs.get("sinceSeq");
        // 留在 session 里：关闭时用它判断“关的是不是当前这条连接”
        attrs.put("member", member);
        hub.join(canvasId, member, since);
        log.debug("协同加入 canvas={} client={} role={}", canvasId, member.clientId(), member.role());
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        Map<String, Object> attrs = session.getAttributes();
        Long canvasId = (Long) attrs.get("canvasId");
        String clientId = String.valueOf(attrs.get("clientId"));
        if (canvasId == null) {
            return;
        }
        hub.touch(canvasId, clientId);
        JsonNode payload;
        try {
            payload = objectMapper.readTree(message.getPayload());
        } catch (Exception ex) {
            return;
        }
        String type = payload.path("t").asText("");
        switch (type) {
            case "op" -> hub.publishOp(canvasId, clientId, payload.get("op"));
            case "presence" -> hub.publishPresence(canvasId, clientId, payload.get("cursor"), payload.get("selection"));
            case "node" -> hub.publishForwardedNodeState(canvasId, clientId, payload);
            case "ping" -> sendPong(attrs);
            default -> {
                // 未知消息直接忽略，避免旧客户端把连接搞挂
            }
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        Long canvasId = (Long) session.getAttributes().get("canvasId");
        Object member = session.getAttributes().get("member");
        if (canvasId == null || !(member instanceof CanvasCollabHub.Member peer)) {
            return;
        }
        hub.leaveMember(canvasId, peer);
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        log.debug("协同连接异常 session={}: {}", session.getId(), exception.getMessage());
        closeQuietly(session);
    }

    /**
     * pong 必须走 Member 里那个 ConcurrentWebSocketSessionDecorator：
     * 容器给的原始 session 可能与广播线程并发写（Tomcat 的 remote endpoint 同一时刻只允许一个写），
     * 并发写抛异常被吞掉后，客户端 55s 收不到任何消息就会判定半开连接并重连。
     */
    private void sendPong(Map<String, Object> attrs) {
        Object value = attrs.get("member");
        if (!(value instanceof CanvasCollabHub.Member member)) {
            return;
        }
        Map<String, Object> pong = new LinkedHashMap<>();
        pong.put("t", "pong");
        try {
            member.session().sendMessage(new TextMessage(objectMapper.writeValueAsString(pong)));
        } catch (Exception ignored) {
            // 连接已经断了，交给 afterConnectionClosed 收尾
        }
    }

    private void closeQuietly(WebSocketSession session) {
        try {
            session.close(CloseStatus.NORMAL);
        } catch (Exception ignored) {
            // 已经关闭
        }
    }
}
