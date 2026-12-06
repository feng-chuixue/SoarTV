package com.soartv.collab;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.soartv.project.mapper.CanvasMapper;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 房间生命周期：桥接旁听者（RoomListener）是桌面 ↔ 云桥接把本机 op 转发上云的唯一入口。
 * 它注册在 Room 实例上，而 Room 在最后一个成员离开时会被回收——如果回收时连 listener
 * 一起丢掉，用户关掉画布再打开，本机操作就再也转发不到云端（对方看不到），
 * 但云端下发的 op 仍能注入，表现成「单向/双向都收不到」。
 */
class CanvasCollabHubTest {

    @Test
    void listenerStillReceivesOpsAfterRoomWasEmptiedAndRejoined() throws Exception {
        CanvasCollabHub hub = new CanvasCollabHub(new ObjectMapper(), mock(CanvasMapper.class));
        List<String> events = new ArrayList<>();
        hub.addListener(100L, (canvasId, json) -> events.add(json));

        // 打开画布 → 离开（最后一个成员走了，房间本该回收）
        hub.join(100L, member("c1"), null);
        hub.leave(100L, "c1");
        events.clear();

        // 重新打开画布
        hub.join(100L, member("c2"), null);
        events.clear();

        hub.publishOp(100L, "c2", new ObjectMapper().readTree("{\"k\":\"node.add\",\"id\":\"n1\",\"node\":{}}"));

        assertTrue(events.stream().anyMatch(event -> event.contains("\"t\":\"op\"")),
                "房间空过一轮再重进，桥接监听器仍然要收到本机 op");
    }

    @Test
    void resyncsWhenClientSeqIsAheadOfServer() throws Exception {
        CanvasCollabHub hub = new CanvasCollabHub(new ObjectMapper(), mock(CanvasMapper.class));
        List<String> inbox = new ArrayList<>();
        WebSocketSession session = mock(WebSocketSession.class);
        when(session.getId()).thenReturn("c1");
        when(session.isOpen()).thenReturn(true);
        doAnswer(inv -> {
            inbox.add(((TextMessage) inv.getArgument(0)).getPayload());
            return null;
        }).when(session).sendMessage(any());

        hub.join(200L, new CanvasCollabHub.Member("c1", 1L, "u", "nick", "#fff", "EDITOR", session), null);
        inbox.clear();

        // 服务端重启后 seq 归零，客户端却还带着旧的大 since：必须回 resync，让前端重新拉整图。
        // 旧实现只在 since < seq 时处理，这里会既不补发也不 resync → 断线期间的 op 永久缺失。
        hub.join(200L, new CanvasCollabHub.Member("c1", 1L, "u", "nick", "#fff", "EDITOR", session), 500L);

        assertTrue(inbox.stream().anyMatch(m -> m.contains("\"t\":\"welcome\"") && m.contains("\"resync\":true")),
                "客户端 since 大于服务端 seq 时必须 resync");
    }

    @Test
    void oversizedOpIsRejectedInsteadOfBroadcast() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        CanvasCollabHub hub = new CanvasCollabHub(mapper, mock(CanvasMapper.class));
        List<String> editorInbox = new ArrayList<>();
        List<String> peerInbox = new ArrayList<>();
        hub.join(300L, member("editor", editorInbox), null);
        hub.join(300L, member("peer", peerInbox), null);
        peerInbox.clear();

        String big = "x".repeat(300 * 1024);
        JsonNode op = mapper.readTree("{\"k\":\"node.add\",\"id\":\"n1\",\"node\":{\"data\":{\"text\":\"" + big + "\"}}}");
        hub.publishOp(300L, "editor", op);

        assertFalse(peerInbox.stream().anyMatch(m -> m.contains("\"t\":\"op\"")),
                "超过单条上限的 op 不能进广播和历史（否则 400 条历史能把堆打爆）");
        assertTrue(editorInbox.stream().anyMatch(m -> m.contains("OP_TOO_LARGE")),
                "发送方要收到明确错误，而不是静默丢包");
    }

    private CanvasCollabHub.Member member(String clientId, List<String> inbox) {
        WebSocketSession session = mock(WebSocketSession.class);
        when(session.getId()).thenReturn(clientId);
        when(session.isOpen()).thenReturn(true);
        try {
            doAnswer(inv -> {
                inbox.add(((TextMessage) inv.getArgument(0)).getPayload());
                return null;
            }).when(session).sendMessage(any());
        } catch (Exception ignored) {
            // mock 不会真的写，这里的受检异常只在编译期需要处理
        }
        return new CanvasCollabHub.Member(clientId, 1L, "u", "nick", "#fff", "EDITOR", session);
    }

    private CanvasCollabHub.Member member(String clientId) {
        WebSocketSession session = mock(WebSocketSession.class);
        when(session.getId()).thenReturn(clientId);
        when(session.isOpen()).thenReturn(true);
        return new CanvasCollabHub.Member(clientId, 1L, "u", "nick", "#fff", "EDITOR", session);
    }
}