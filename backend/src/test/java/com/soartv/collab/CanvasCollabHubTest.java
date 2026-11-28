package com.soartv.collab;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.soartv.project.mapper.CanvasMapper;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.WebSocketSession;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;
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

    private CanvasCollabHub.Member member(String clientId) {
        WebSocketSession session = mock(WebSocketSession.class);
        when(session.getId()).thenReturn(clientId);
        when(session.isOpen()).thenReturn(true);
        return new CanvasCollabHub.Member(clientId, 1L, "u", "nick", "#fff", "EDITOR", session);
    }
}
