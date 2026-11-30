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
 * 跨机器生成状态：发起端 Hub 的 broadcast 只覆盖本机标签页，别的机器的协作者
 * 必须靠桥接把 {@code t=node} 送进云端房间、云端再扇出（见 publishForwardedNodeState）。
 * 这里锁住三件事：能到别人、只读成员不能伪造、超大 data 不广播。
 */
class CanvasCollabHubNodeStateTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void nodeStateFromBridgeReachesOtherClients() throws Exception {
        CanvasCollabHub hub = new CanvasCollabHub(mapper, mock(CanvasMapper.class));
        List<String> bridgeInbox = new ArrayList<>();
        List<String> localInbox = new ArrayList<>();
        hub.join(100L, member("bridge-a", "EDITOR", bridgeInbox), null);
        hub.join(100L, member("c1", "EDITOR", localInbox), null);
        localInbox.clear();
        bridgeInbox.clear();

        JsonNode payload = mapper.readTree("""
                {"t":"node","nodeKey":"n1","status":"DONE","progress":100,
                 "data":{"url":"https://cdn.example.com/a.mp4"},"by":7}
                """);
        hub.publishForwardedNodeState(100L, "bridge-a", payload);

        assertTrue(localInbox.stream().anyMatch(m -> m.contains("\"t\":\"node\"")
                        && m.contains("\"status\":\"DONE\"") && m.contains("a.mp4")),
                "桥接转来的 node 必须扇出给本房间其他成员，否则跨机协作者一直转圈");
        assertTrue(bridgeInbox.isEmpty(), "不能回发给转发者：会造成两端来回转发");
    }

    @Test
    void viewerCannotForgeNodeState() throws Exception {
        CanvasCollabHub hub = new CanvasCollabHub(mapper, mock(CanvasMapper.class));
        List<String> localInbox = new ArrayList<>();
        hub.join(100L, member("viewer", "VIEWER", new ArrayList<>()), null);
        hub.join(100L, member("c1", "EDITOR", localInbox), null);
        localInbox.clear();

        hub.publishForwardedNodeState(100L, "viewer",
                mapper.readTree("{\"t\":\"node\",\"nodeKey\":\"n1\",\"status\":\"DONE\"}"));

        assertFalse(localInbox.stream().anyMatch(m -> m.contains("\"t\":\"node\"")),
                "只读成员不能推进节点状态");
    }

    @Test
    void oversizedNodeDataIsDropped() throws Exception {
        CanvasCollabHub hub = new CanvasCollabHub(mapper, mock(CanvasMapper.class));
        List<String> localInbox = new ArrayList<>();
        hub.join(100L, member("bridge-a", "EDITOR", new ArrayList<>()), null);
        hub.join(100L, member("c1", "EDITOR", localInbox), null);
        localInbox.clear();

        String big = "x".repeat(70 * 1024);
        hub.publishForwardedNodeState(100L, "bridge-a",
                mapper.readTree("{\"t\":\"node\",\"nodeKey\":\"n1\",\"status\":\"DONE\",\"data\":{\"url\":\""
                        + big + "\"}}"));

        assertFalse(localInbox.stream().anyMatch(m -> m.contains("\"t\":\"node\"")),
                "超大 data 不转发：node 通道不能被当成任意大包广播");
    }

    private CanvasCollabHub.Member member(String clientId, String role, List<String> inbox) throws Exception {
        WebSocketSession session = mock(WebSocketSession.class);
        when(session.getId()).thenReturn(clientId);
        when(session.isOpen()).thenReturn(true);
        doAnswer(invocation -> {
            inbox.add(((TextMessage) invocation.getArgument(0)).getPayload());
            return null;
        }).when(session).sendMessage(any());
        return new CanvasCollabHub.Member(clientId, 1L, "u", "nick", "#fff", role, session);
    }
}
