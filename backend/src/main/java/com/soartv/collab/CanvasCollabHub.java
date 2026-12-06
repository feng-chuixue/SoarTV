package com.soartv.collab;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.soartv.project.entity.Canvas;
import com.soartv.project.mapper.CanvasMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 画布协同的房间表：谁在线、谁的光标在哪、以及最近一段操作流。
 *
 * <p>这里刻意不存业务真相——画布内容仍由 REST 快照（canvas_node / canvas_edge + version）负责。
 * 中继只做三件事：把一个人的操作转给同一张画布的其他人、广播在线状态、广播保存后的新版本号。
 * 这样服务端挂了也不会丢数据，桌面端将来把中继放进本机（主机模式）也不影响一致性。
 */
@Component
public class CanvasCollabHub {

    private static final Logger log = LoggerFactory.getLogger(CanvasCollabHub.class);

    /** 断线重连最多补发这么多条操作；更旧的就让客户端重新拉整图，避免无限内存。 */
    private static final int HISTORY_LIMIT = 400;
    /** 历史只按条数限还不够：一条大 op（带整段文本）就能占满堆，这里再按字节兜一层。 */
    private static final long HISTORY_BYTE_LIMIT = 8L * 1024 * 1024;
    /** 单条 op 的上限。容器允许 2MB，但实时通道不是传大包的地方，超限直接拒绝。 */
    private static final int MAX_OP_CHARS = 256 * 1024;
    private static final int MAX_SELECTION_ITEMS = 400;
    /** 选区里单个节点 id 的长度上限，防止有人拿超长字符串当广播管道。 */
    private static final int MAX_SELECTION_KEY_CHARS = 128;
    /** 桥接转发的节点状态：nodeKey 与 data 的体积上限，防止一个客户端把房间当广播管道用。 */
    private static final int MAX_NODE_KEY_CHARS = 128;
    private static final int MAX_NODE_DATA_CHARS = 64 * 1024;

    private static final String[] COLORS = {
            "#7c9cff", "#f2994a", "#27ae60", "#eb5757", "#9b51e0", "#2d9cdb", "#f2c94c", "#56ccf2"
    };

    private final ObjectMapper objectMapper;
    private final CanvasMapper canvasMapper;
    private final Map<Long, Room> rooms = new ConcurrentHashMap<>();

    public CanvasCollabHub(ObjectMapper objectMapper, CanvasMapper canvasMapper) {
        this.objectMapper = objectMapper;
        this.canvasMapper = canvasMapper;
    }

    /** 一个连接（一个浏览器标签页）就是一位成员。 */
    public static final class Member {
        private final String clientId;
        private final Long userId;
        private final String username;
        private final String nickname;
        private final String color;
        private final String role;
        private final WebSocketSession session;
        private volatile double cursorX = Double.NaN;
        private volatile double cursorY = Double.NaN;
        private volatile List<String> selection = List.of();
        private volatile long lastSeen = System.currentTimeMillis();

        Member(String clientId, Long userId, String username, String nickname, String color, String role,
               WebSocketSession session) {
            this.clientId = clientId;
            this.userId = userId;
            this.username = username;
            this.nickname = nickname;
            this.color = color;
            this.role = role;
            this.session = session;
        }

        public String clientId() {
            return clientId;
        }

        public String role() {
            return role;
        }

        public WebSocketSession session() {
            return session;
        }

        Map<String, Object> brief() {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("clientId", clientId);
            view.put("userId", userId);
            view.put("username", username);
            view.put("nickname", nickname);
            view.put("color", color);
            view.put("role", role);
            if (!Double.isNaN(cursorX)) {
                view.put("cursor", Map.of("x", cursorX, "y", cursorY));
            }
            view.put("selection", selection);
            return view;
        }
    }

    private record HistoryEntry(long seq, String json) {
    }

    /**
     * 房间旁听者：只收「本机成员产生的事件」（op / presence / join / leave / node），
     * 不收由 ingest* 注入的远端事件——桥接器用这个口子把本地事件转发到云端，
     * 注入回来的远端事件绝不能再触发转发，否则 A→云→A→云 无限循环。
     */
    public interface RoomListener {
        void onLocalEvent(long canvasId, String json);
    }

    private static final class Room {
        private final Long canvasId;
        private final Map<String, Member> members = new ConcurrentHashMap<>();
        private final ArrayDeque<HistoryEntry> history = new ArrayDeque<>();
        /** history 里所有 json 的总字符数，用于按字节裁剪（只在 room 锁内读写）。 */
        private long historyBytes;
        private final java.util.concurrent.CopyOnWriteArrayList<RoomListener> listeners =
                new java.util.concurrent.CopyOnWriteArrayList<>();
        private long seq;

        private Room(Long canvasId) {
            this.canvasId = canvasId;
        }
    }

    /** 注册 / 注销本机事件旁听（目前只有桌面 ↔ 云桥接器用）。 */
    public void addListener(long canvasId, RoomListener listener) {
        rooms.computeIfAbsent(canvasId, Room::new).listeners.add(listener);
    }

    public void removeListener(long canvasId, RoomListener listener) {
        Room room = rooms.get(canvasId);
        if (room != null) {
            room.listeners.remove(listener);
            if (room.listeners.isEmpty() && room.members.isEmpty()) {
                rooms.remove(room.canvasId, room);
            }
        }
    }

    /** 从用户名散列出一个稳定颜色，同一个人刷新后还是同一个色。 */
    public static String colorFor(Long userId) {
        int index = (int) Math.floorMod(userId == null ? 0 : userId, (long) COLORS.length);
        return COLORS[index];
    }

    /**
     * 加入房间：先回 welcome（含当前在线成员），再按 sinceSeq 补发错过的操作。
     * sinceSeq 太旧时会带上 resync=true，前端据此重新拉一次整图。
     */
    public void join(Long canvasId, Member member, Long sinceSeq) {
        Room room;
        Member previous;
        long welcomeSeq;
        List<Map<String, Object>> peers = new ArrayList<>();
        List<HistoryEntry> replay = new ArrayList<>();
        boolean resync = false;

        // 入表 + 取「当前 seq / 待补发快照」放在同一把房间锁里完成：
        // 否则实时广播可能抢在 welcome 之前发给新成员，随后 replay 又补一遍（重复/乱序）；
        // 房间若在此期间被回收，就重来一次，避免新成员落进一个不在 rooms 表里的房间。
        while (true) {
            Room candidate = rooms.computeIfAbsent(canvasId, Room::new);
            synchronized (candidate) {
                if (rooms.get(canvasId) != candidate) {
                    continue;
                }
                room = candidate;
                previous = room.members.put(member.clientId(), member);
                peers.clear();
                room.members.values().stream()
                        .filter(other -> !other.clientId().equals(member.clientId()))
                        .sorted(Comparator.comparing(Member::clientId))
                        .forEach(other -> peers.add(other.brief()));
                welcomeSeq = room.seq;
                if (sinceSeq != null && sinceSeq > 0) {
                    if (sinceSeq > room.seq) {
                        // 客户端序号比服务端还大：服务端重启 / 房间被回收后 seq 归零，
                        // 这段历史已经不存在。必须让客户端重新拉整图，不能当成「已同步」。
                        resync = true;
                    } else if (sinceSeq < room.seq) {
                        long oldest = room.history.isEmpty() ? room.seq : room.history.peekFirst().seq();
                        if (sinceSeq < oldest - 1) {
                            resync = true;
                        } else {
                            for (HistoryEntry entry : room.history) {
                                if (entry.seq() > sinceSeq) {
                                    replay.add(entry);
                                }
                            }
                        }
                    }
                }
                break;
            }
        }
        // 旧连接关闭放到锁外：close 可能阻塞，不能占着房间锁。
        if (previous != null && previous != member) {
            try {
                previous.session().close();
            } catch (IOException ignored) {
                // 已经断了
            }
        }

        Map<String, Object> welcome = new LinkedHashMap<>();
        welcome.put("t", "welcome");
        welcome.put("self", member.brief());
        welcome.put("role", member.role());
        welcome.put("peers", peers);
        welcome.put("seq", welcomeSeq);
        welcome.put("resync", resync);

        Map<String, Object> joined = new LinkedHashMap<>();
        joined.put("t", "join");
        joined.put("user", member.brief());
        // 顺序固定为 welcome → replay → join 广播：先给新成员房间上下文，
        // 再按 seq 顺序补齐历史，最后通知其他人。
        send(member.session(), welcome);
        replay.forEach(entry -> sendRaw(member.session(), entry.json()));
        broadcast(canvasId, joined, member.clientId());
        notifyListeners(room, write(joined));
    }

    public void leave(Long canvasId, String clientId) {
        Room room = rooms.get(canvasId);
        if (room == null) {
            return;
        }
        Member removed = room.members.remove(clientId);
        if (removed != null) {
            announceLeave(room, removed);
        }
    }

    /**
     * 只在这个连接还是房间里那一个时才移除。
     * 断线重连是先连新的再关旧的，按 clientId 无条件删会把新连接一起踢掉。
     */
    public void leaveMember(Long canvasId, Member member) {
        Room room = rooms.get(canvasId);
        if (room == null) {
            return;
        }
        if (room.members.remove(member.clientId(), member)) {
            announceLeave(room, member);
        }
    }

    private void announceLeave(Room room, Member removed) {
        Map<String, Object> left = new LinkedHashMap<>();
        left.put("t", "leave");
        left.put("clientId", removed.clientId());
        left.put("userId", removed.userId);
        broadcast(room.canvasId, left, removed.clientId());
        notifyListeners(room, write(left));
        // 还有旁听者（桌面 ↔ 云桥接）时不能回收房间：listener 注册在 Room 实例上，
        // 房间一删它就跟着丢了，用户关掉画布再进来，本机 op 就再也转发不到云端。
        // 判空与移除必须和 join 用同一把房间锁：否则「判空 → 新成员入表 → 移除」
        // 会把新成员丢进一个不在 rooms 表里的房间，之后他的 op 全部静默丢弃。
        synchronized (room) {
            if (room.members.isEmpty() && room.listeners.isEmpty()) {
                rooms.remove(room.canvasId, room);
            }
        }
    }

    /** 转发一次编辑操作。只读成员在这里被挡掉，不依赖前端自觉。 */
    public void publishOp(Long canvasId, String clientId, JsonNode op) {
        Room room = rooms.get(canvasId);
        if (room == null) {
            return;
        }
        Member member = room.members.get(clientId);
        if (member == null) {
            return;
        }
        if ("VIEWER".equals(member.role())) {
            Map<String, Object> denied = new LinkedHashMap<>();
            denied.put("t", "error");
            denied.put("code", "READONLY");
            denied.put("message", "你对这个项目只有只读权限");
            send(member.session(), denied);
            return;
        }
        if (op == null || !op.isObject()) {
            return;
        }
        // 单条 op 设硬上限：容器允许 2MB，但这里没有上限的话，
        // 400 条历史最坏能常驻几百 MB，一个协作者就能把后端打到 OOM。
        String opJson = write(op);
        if (opJson.length() > MAX_OP_CHARS) {
            Map<String, Object> denied = new LinkedHashMap<>();
            denied.put("t", "error");
            denied.put("code", "OP_TOO_LARGE");
            denied.put("message", "这次改动太大，未能实时同步（保存时会整图同步）");
            send(member.session(), denied);
            return;
        }
        String json;
        synchronized (room) {
            long seq = ++room.seq;
            Map<String, Object> envelope = new LinkedHashMap<>();
            envelope.put("t", "op");
            envelope.put("seq", seq);
            envelope.put("from", clientId);
            envelope.put("userId", member.userId);
            envelope.put("user", member.brief());
            envelope.put("op", op);
            json = write(envelope);
            appendHistory(room, seq, json);
        }
        broadcastRaw(canvasId, json, clientId);
        notifyListeners(room, json);
    }

    /** 光标注记与选区，纯临时状态，不落库也不进历史。 */
    public void publishPresence(Long canvasId, String clientId, JsonNode cursor, JsonNode selection) {
        Room room = rooms.get(canvasId);
        if (room == null) {
            return;
        }
        Member member = room.members.get(clientId);
        if (member == null) {
            return;
        }
        if (cursor != null && cursor.isObject()) {
            double x = cursor.path("x").asDouble(Double.NaN);
            double y = cursor.path("y").asDouble(Double.NaN);
            if (Double.isFinite(x) && Double.isFinite(y)) {
                member.cursorX = x;
                member.cursorY = y;
            } else {
                // 只带 x 或坐标不是数字时整体清掉：否则 y 是 NaN，
                // Jackson 会把它序列化成字符串 "NaN"，对端光标直接算出无效坐标。
                member.cursorX = Double.NaN;
                member.cursorY = Double.NaN;
            }
        } else if (cursor != null && cursor.isNull()) {
            member.cursorX = Double.NaN;
            member.cursorY = Double.NaN;
        }
        if (selection != null && selection.isArray()) {
            List<String> ids = new ArrayList<>();
            for (JsonNode item : selection) {
                if (ids.size() >= MAX_SELECTION_ITEMS) {
                    break;
                }
                String value = item.asText("");
                if (!value.isEmpty() && value.length() <= MAX_SELECTION_KEY_CHARS) {
                    ids.add(value);
                }
            }
            member.selection = ids;
        }
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("t", "presence");
        message.put("clientId", clientId);
        message.put("userId", member.userId);
        // 带上成员简介：对端前端要靠昵称/颜色画远端光标
        message.put("user", member.brief());
        boolean hasCursor = Double.isFinite(member.cursorX) && Double.isFinite(member.cursorY);
        message.put("cursor", hasCursor ? Map.of("x", member.cursorX, "y", member.cursorY) : null);
        message.put("selection", member.selection);
        String json = write(message);
        broadcast(canvasId, message, clientId);
        notifyListeners(room, json);
    }

    /**
     * 生成任务改写了节点状态（开始 / 完成 / 失败 / 取消）。
     *
     * <p>这几项（status / progress / jobId）刻意不进 op 流：它们是服务端的真实状态，
     * 由服务端直接广播比让发起端「转发自己的本地状态」更可靠——发起端关掉页面也照样有人收到。
     */
    public void publishNodeState(Long canvasId, String nodeKey, String status, Integer progress,
                                 Map<String, Object> data, Long actorUserId) {
        Room room = canvasId == null ? null : rooms.get(canvasId);
        if (room == null || nodeKey == null) {
            return;
        }
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("t", "node");
        message.put("nodeKey", nodeKey);
        if (status != null) {
            message.put("status", status);
        }
        if (progress != null) {
            message.put("progress", progress);
        }
        if (data != null && !data.isEmpty()) {
            message.put("data", data);
        }
        if (actorUserId != null) {
            message.put("by", actorUserId);
        }
        String json = write(message);
        broadcastRaw(canvasId, json, null);
        // 所有状态都转给云桥接：跨机协作者也要看到「开始 / 进度 / 完成」，
        // 否则节点在对方那里凭空出现产物，中途毫无反馈。进度本身由 NodeStateService
        // 按 2.5s 且值变化才发，量很小；跨机时再由云端扇出给房间其他桥接。
        notifyListeners(room, json);
    }

    /**
     * 桥接器转来「别的机器生成的节点状态」：校验来源后扇出给本房间其他成员。
     *
     * <p>生成任务跑在各机器的本地后端，发起端 Hub 的 broadcast 只覆盖本机标签页；
     * 跨机器必须由桥接器把 {@code t=node} 送进云端房间、云端再扇出给其他桥接器。
     * 这里收的正是云端房间入口那一份（桥接客户端发的 {@code t=node}）：
     *
     * <ul>
     *   <li>只读成员不转发：伪造别人的生成结果没有意义，但不能让他推进节点状态；</li>
     *   <li>只透传白名单字段，且限制长度/体积——这个口子是给桥接用的，不能变成任意大包广播；</li>
     *   <li>不触发 {@link RoomListener}：云端来的事件再触发监听器就会 A→云→B→云 回环。</li>
     * </ul>
     */
    public void publishForwardedNodeState(Long canvasId, String clientId, JsonNode payload) {
        Room room = canvasId == null ? null : rooms.get(canvasId);
        if (room == null || payload == null || !payload.isObject()) {
            return;
        }
        Member member = room.members.get(clientId);
        if (member == null || "VIEWER".equals(member.role())) {
            return;
        }
        String nodeKey = payload.path("nodeKey").asText("");
        if (nodeKey.isBlank() || nodeKey.length() > MAX_NODE_KEY_CHARS) {
            return;
        }
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("t", "node");
        message.put("nodeKey", nodeKey);
        JsonNode statusNode = payload.get("status");
        if (statusNode != null && statusNode.isTextual() && statusNode.asText().length() <= 32) {
            message.put("status", statusNode.asText());
        }
        JsonNode progressNode = payload.get("progress");
        if (progressNode != null && progressNode.isNumber()) {
            message.put("progress", Math.max(0, Math.min(100, progressNode.asInt())));
        }
        JsonNode dataNode = payload.get("data");
        if (dataNode != null && dataNode.isObject() && !dataNode.isEmpty()) {
            String dataJson = write(dataNode);
            if (dataJson.length() > MAX_NODE_DATA_CHARS) {
                // 超限整条丢弃，而不是「只发状态不发 data」：那样对端会看到完成却没有产物，
                // 比什么都不发更难排查。正常生成结果（url/assetId）远小于阈值。
                return;
            }
            message.put("data", dataNode);
        }
        JsonNode byNode = payload.get("by");
        if (byNode != null && byNode.canConvertToLong()) {
            message.put("by", byNode.asLong());
        }
        if (message.size() <= 2) {
            // 只有 nodeKey 没有任何状态：不广播，省得对端白跑一次
            return;
        }
        broadcastRaw(canvasId, write(message), clientId);
    }

    /**
     * 有人保存成功：把新版本号发下去，其他人跟着更新，下一次自己保存就不会误判成冲突。
     *
     * <p>同时带上这次的节点数：保存是整图覆盖，对端如果因为 op 丢失导致节点数对不上，
     * 就据此拉一次整图对齐；数量一致时不做任何动作，避免每次别人保存都打断本地。
     */
    public void publishSaved(Long canvasId, int version, Long userId, Integer nodeCount) {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("t", "saved");
        message.put("version", version);
        message.put("by", userId);
        if (nodeCount != null) {
            message.put("nodeCount", nodeCount);
        }
        broadcast(canvasId, message, null);
    }

    /** 成员被移出项目 / 角色变更时把连接踢掉，避免旧权限还能写。只踢这个项目的画布。 */
    public void evictUser(Long projectId, Long userId, String message) {
        for (Room room : rooms.values()) {
            Canvas canvas = canvasMapper.selectById(room.canvasId);
            if (canvas == null || !projectId.equals(canvas.getProjectId())) {
                continue;
            }
            for (Member member : room.members.values()) {
                if (member.userId.equals(userId)) {
                    Map<String, Object> notice = new LinkedHashMap<>();
                    notice.put("t", "evicted");
                    notice.put("message", message);
                    send(member.session(), notice);
                    try {
                        member.session().close();
                    } catch (IOException ignored) {
                        // 已经断开就不用管
                    }
                    // 按对象身份删，避免误删同 clientId 的新连接
                    leaveMember(room.canvasId, member);
                }
            }
        }
    }

    /**
     * 关闭整张画布的房间（画布被删除）：踢掉所有成员并回收房间。
     * 否则房间会被成员/桥接 listener 挂住，已删画布上的编辑还会继续广播。
     */
    public void closeRoom(long canvasId, String message) {
        Room room = rooms.remove(canvasId);
        if (room == null) {
            return;
        }
        for (Member member : room.members.values()) {
            Map<String, Object> notice = new LinkedHashMap<>();
            notice.put("t", "evicted");
            notice.put("message", message == null || message.isBlank() ? "画布已删除" : message);
            send(member.session(), notice);
            try {
                member.session().close();
            } catch (IOException ignored) {
                // 已经断开就不用管
            }
        }
        room.members.clear();
    }

    /** 收到任何消息都算一次心跳，用来清理“拔网线”留下的幽灵成员。 */
    public void touch(Long canvasId, String clientId) {
        Room room = rooms.get(canvasId);
        Member member = room == null ? null : room.members.get(clientId);
        if (member != null) {
            member.lastSeen = System.currentTimeMillis();
        }
    }

    /**
     * 客户端每 20 秒 ping 一次；75 秒没动静说明连接已经死了（合盖、断网、进程被杀），
     * 光靠 TCP 要等很久才发现，在线人数会虚高。
     */
    @Scheduled(fixedDelay = 30000L)
    public void sweepIdle() {
        long now = System.currentTimeMillis();
        for (Room room : rooms.values()) {
            for (Member member : room.members.values()) {
                if (now - member.lastSeen > 75000L) {
                    try {
                        member.session().close();
                    } catch (IOException ignored) {
                        // 已经断了
                    }
                    // 按对象身份删：这里如果按 clientId 无条件删，
                    // 会把同一标签页刚重连上来的新连接一起删掉。
                    leaveMember(room.canvasId, member);
                }
            }
        }
    }

    public int onlineCount(Long canvasId) {
        Room room = rooms.get(canvasId);
        return room == null ? 0 : room.members.size();
    }

    /** 追加一条历史并按「条数 + 字节」双上限裁剪。调用方必须持有 room 锁。 */
    private void appendHistory(Room room, long seq, String json) {
        room.history.addLast(new HistoryEntry(seq, json));
        room.historyBytes += json.length();
        while (room.history.size() > HISTORY_LIMIT || room.historyBytes > HISTORY_BYTE_LIMIT) {
            HistoryEntry dropped = room.history.pollFirst();
            if (dropped == null) {
                break;
            }
            room.historyBytes -= dropped.json().length();
        }
    }

    /**
     * 桥接器把云端 op 注入本地房间：像一次普通成员操作一样拿本地 seq、进历史、广播给
     * 本机所有标签页，但【不】触发 RoomListener——本地 op 是监听器转发上云的源头，
     * 远端 op 再触发监听器就是 A→云→A→云 死循环。
     *
     * @param pseudoFrom 本机房间里的假 clientId（"cloud:" 前缀），前端据此区分远端来源
     * @param userBrief  云端成员的展示信息（nickname / color 等），本机 userId 无意义
     */
    public void ingestRemoteOp(long canvasId, JsonNode op, String pseudoFrom, Map<String, Object> userBrief) {
        Room room = rooms.get(canvasId);
        if (room == null || op == null || !op.isObject()) {
            return;
        }
        // 云端注入的 op 同样有体积上限：桥接只做白名单转发，不代表上游一定守规矩
        if (write(op).length() > MAX_OP_CHARS) {
            log.warn("丢弃超大的远端 op canvas={} from={}", canvasId, pseudoFrom);
            return;
        }
        String json;
        synchronized (room) {
            long seq = ++room.seq;
            Map<String, Object> envelope = new LinkedHashMap<>();
            envelope.put("t", "op");
            envelope.put("seq", seq);
            envelope.put("from", pseudoFrom);
            envelope.put("userId", userBrief == null ? null : userBrief.get("userId"));
            envelope.put("user", userBrief);
            envelope.put("op", op);
            json = write(envelope);
            appendHistory(room, seq, json);
        }
        broadcastRaw(canvasId, json, null);
    }

    /**
     * 桥接器把云端 presence / join / leave 注入本地房间。只广播给成员，同样不触发监听器。
     * 房间没人时直接丢弃，不要为远端事件空建房间。
     */
    public void ingestBroadcast(long canvasId, Map<String, Object> message) {
        Room room = rooms.get(canvasId);
        if (room == null || room.members.isEmpty()) {
            return;
        }
        broadcastRaw(canvasId, write(message), null);
    }

    private void notifyListeners(Room room, String json) {
        for (RoomListener listener : room.listeners) {
            try {
                listener.onLocalEvent(room.canvasId, json);
            } catch (Exception ex) {
                log.warn("协同房间监听器处理失败 canvas={}: {}", room.canvasId, ex.getMessage());
            }
        }
    }

    private void broadcast(Long canvasId, Map<String, Object> message, String exceptClientId) {
        broadcastRaw(canvasId, write(message), exceptClientId);
    }

    private void broadcastRaw(Long canvasId, String json, String exceptClientId) {
        Room room = rooms.get(canvasId);
        if (room == null) {
            return;
        }
        for (Member member : room.members.values()) {
            if (exceptClientId != null && exceptClientId.equals(member.clientId())) {
                continue;
            }
            if (!sendRaw(member.session(), json)) {
                // 只按对象身份删：按 clientId 删会把重连上来的新会话一起踢掉，
                // 新会话已经通过握手、但从此不在 members 里，op 全部静默丢弃。
                leaveMember(canvasId, member);
            }
        }
    }

    private void send(WebSocketSession session, Map<String, Object> message) {
        sendRaw(session, write(message));
    }

    private boolean sendRaw(WebSocketSession session, String json) {
        if (session == null || !session.isOpen()) {
            return false;
        }
        try {
            session.sendMessage(new TextMessage(json));
            return true;
        } catch (IOException | IllegalStateException ex) {
            log.debug("协同消息发送失败 session={}: {}", session.getId(), ex.getMessage());
            return false;
        }
    }

    private String write(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            log.warn("协同消息序列化失败", ex);
            return "{\"t\":\"error\",\"message\":\"serialize\"}";
        }
    }
}
