package com.soartv.desktop;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.soartv.common.BizException;
import com.soartv.common.ErrorCode;
import com.soartv.config.AppProperties;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.context.ApplicationContext;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 公网中继的隧道客户端：主机主动连出到中继（WebSocket），中继把外部访客的 TCP 连接按帧塞进这条
 * 长连接，这边再原样打到本机的后端端口。
 *
 * <p>为什么是 TCP 隧道而不是「中继转发 REST/WS 消息」：中继一旦理解业务就要跟着业务改协议、
 * 还要在公网存票据；而字节级透传让后端完全不用为公网做任何改动 —— HTTP、WebSocket 升级、
 * 素材上传、断点续传都是同一条管道，中继只认识 room 和 sid。
 *
 * <p>帧格式（中继与客户端共用）：{@code [type:1][sid:4 大端][payload]}，
 * type 1=OPEN 2=DATA 3=CLOSE。
 */
@Service
@ConditionalOnProperty(prefix = "app.desktop", name = "enabled", havingValue = "true")
public class RelayTunnelService {

    private static final Logger log = LoggerFactory.getLogger(RelayTunnelService.class);

    private static final byte FRAME_OPEN = 1;
    private static final byte FRAME_DATA = 2;
    private static final byte FRAME_CLOSE = 3;
    private static final int MAX_BRIDGES = 64;
    private static final int BRIDGE_QUEUE = 256;
    private static final int SOCKET_BUFFER = 32 * 1024;

    private final AppProperties props;
    private final ObjectMapper mapper;
    private final ApplicationContext context;
    private final Path configFile;

    private final Object lock = new Object();
    private volatile Config config;
    private volatile Tunnel tunnel;
    private volatile Thread worker;
    private volatile boolean running;
    private volatile String lastError;
    private volatile boolean connected;

    public RelayTunnelService(AppProperties props, ObjectMapper mapper, ApplicationContext context,
                              @Value("${SOARTV_DATA_DIR:${user.home}/.soartv}") String dataDir) {
        this.props = props;
        this.mapper = mapper;
        this.context = context;
        this.configFile = Path.of(dataDir, "relay.json");
    }

    @PostConstruct
    void boot() {
        Config stored = load();
        AppProperties.Desktop.Relay defaults = props.getDesktop().getRelay();
        if (stored == null) {
            stored = new Config(defaults.isEnabled(), trim(defaults.getUrl()), trim(defaults.getRoom()),
                    trim(defaults.getToken()), defaults.getPublicPort());
        }
        config = stored;
        if (stored.enabled() && isConfigured(stored)) {
            log.info("按上次的状态重连公网中继：{}（room={}）", stored.url(), stored.room());
            start();
        }
    }

    @PreDestroy
    void shutdown() {
        stop();
    }

    public DesktopDtos.RelayView status() {
        Config current = config;
        return new DesktopDtos.RelayView(
                current != null && isConfigured(current),
                current != null && current.enabled(),
                connected,
                current == null ? null : current.url(),
                current == null ? null : current.room(),
                publicPort(),
                publicUrl(),
                lastError);
    }

    /** 前端保存配置 + 开关；保存后立刻按新配置生效，不需要重启应用。 */
    public DesktopDtos.RelayView update(DesktopDtos.RelayRequest req) {
        synchronized (lock) {
            Config current = config == null ? new Config(false, null, null, null, null) : config;
            String url = req.url() != null ? trim(req.url()) : current.url();
            String room = req.room() != null ? trim(req.room()) : current.room();
            // token 传空字符串表示「保持不变」，避免前端为了改端口把密钥回显出来
            String token = req.token() != null && !req.token().isBlank() ? trim(req.token()) : current.token();
            Integer publicPort = req.publicPort() != null ? req.publicPort() : current.publicPort();
            boolean enabled = req.enabled() != null ? req.enabled() : current.enabled();
            Config next = new Config(enabled, url, room, token, publicPort);
            if (enabled && !isConfigured(next)) {
                throw new BizException(ErrorCode.BAD_REQUEST, "请先填写中继地址、房间号与访问令牌");
            }
            config = next;
            persist(next);
            if (enabled) {
                start();
            } else {
                stop();
            }
            return status();
        }
    }

    private int publicPort() {
        Tunnel current = tunnel;
        return current == null ? 0 : current.publicPort;
    }

    private String publicUrl() {
        Config current = config;
        int port = publicPort();
        if (current == null || port <= 0 || current.url() == null) {
            return null;
        }
        try {
            URI uri = URI.create(current.url());
            String scheme = "wss".equalsIgnoreCase(uri.getScheme()) ? "https" : "http";
            return scheme + "://" + uri.getHost() + ":" + port;
        } catch (Exception e) {
            return null;
        }
    }

    private boolean isConfigured(Config c) {
        return c != null && c.url() != null && !c.url().isBlank()
                && c.room() != null && !c.room().isBlank()
                && c.token() != null && !c.token().isBlank();
    }

    private void start() {
        synchronized (lock) {
            Config current = config;
            if (!isConfigured(current)) {
                return;
            }
            if (running) {
                // 配置变了：先断开旧隧道，由下面的循环用新配置重连
                closeTunnel();
            }
            running = true;
            lastError = null;
            Thread thread = new Thread(this::loop, "relay-tunnel");
            thread.setDaemon(true);
            worker = thread;
            thread.start();
        }
    }

    private void stop() {
        synchronized (lock) {
            running = false;
            closeTunnel();
            Thread thread = worker;
            worker = null;
            if (thread != null) {
                thread.interrupt();
            }
            connected = false;
        }
    }

    private void closeTunnel() {
        Tunnel current = tunnel;
        tunnel = null;
        connected = false;
        if (current != null) {
            current.close();
        }
    }

    /** 断线自动重连：指数退避到 20 秒，中继重启或本机换网都不用用户管。 */
    private void loop() {
        long backoff = 2000;
        while (running) {
            Config current = config;
            Tunnel attempt = null;
            try {
                attempt = new Tunnel(current, localPort());
                tunnel = attempt;
                attempt.open();
                connected = true;
                lastError = null;
                backoff = 2000;
                log.info("公网中继已连通：room={} 公网端口={}", current.room(), attempt.publicPort);
                attempt.awaitClose();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (Exception e) {
                lastError = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                log.warn("公网中继连接失败：{}", lastError);
            } finally {
                connected = false;
                if (attempt != null) {
                    attempt.close();
                }
                if (tunnel == attempt) {
                    tunnel = null;
                }
            }
            if (!running) {
                break;
            }
            try {
                Thread.sleep(backoff);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            backoff = Math.min(backoff * 2, 20_000);
        }
    }

    private int localPort() {
        if (context instanceof WebServerApplicationContext web && web.getWebServer() != null) {
            return web.getWebServer().getPort();
        }
        throw new BizException(ErrorCode.INTERNAL_ERROR, "拿不到本机服务端口");
    }

    /* ---------------- 配置持久化 ---------------- */

    private Config load() {
        try {
            if (!Files.exists(configFile)) {
                return null;
            }
            JsonNode node = mapper.readTree(Files.readString(configFile, StandardCharsets.UTF_8));
            Integer port = node.hasNonNull("publicPort") ? node.get("publicPort").asInt() : null;
            return new Config(node.path("enabled").asBoolean(false), text(node, "url"), text(node, "room"),
                    text(node, "token"), port);
        } catch (Exception e) {
            log.warn("读取中继配置失败：{}", e.getMessage());
            return null;
        }
    }

    private void persist(Config value) {
        try {
            Files.createDirectories(configFile.getParent());
            ObjectNode node = mapper.createObjectNode();
            node.put("enabled", value.enabled());
            node.put("url", value.url());
            node.put("room", value.room());
            node.put("token", value.token());
            if (value.publicPort() != null) {
                node.put("publicPort", value.publicPort());
            }
            Files.writeString(configFile, mapper.writerWithDefaultPrettyPrinter().writeValueAsString(node),
                    StandardCharsets.UTF_8);
        } catch (Exception e) {
            log.warn("保存中继配置失败：{}", e.getMessage());
        }
    }

    private static String text(JsonNode node, String field) {
        return node.hasNonNull(field) ? node.get(field).asText() : null;
    }

    private static String trim(String value) {
        return value == null ? null : value.trim();
    }

    private record Config(boolean enabled, String url, String room, String token, Integer publicPort) {
    }

    /* ---------------- 隧道 ---------------- */

    private final class Tunnel implements WebSocket.Listener {

        private final Config config;
        private final int localPort;
        private final HttpClient http;
        private final Map<Integer, Bridge> bridges = new ConcurrentHashMap<>();
        private final BlockingQueue<byte[]> outbox = new LinkedBlockingQueue<>(2048);
        private final AtomicInteger sequence = new AtomicInteger();
        private final AtomicBoolean closed = new AtomicBoolean();
        private final CountDownLatch done = new CountDownLatch(1);
        private final ExecutorService io;
        private final ByteArrayOutputStream partial = new ByteArrayOutputStream();

        private volatile WebSocket socket;
        private volatile int publicPort;
        private volatile Thread sender;

        Tunnel(Config config, int localPort) {
            this.config = config;
            this.localPort = localPort;
            this.http = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(10))
                    .version(HttpClient.Version.HTTP_1_1)
                    .build();
            this.io = Executors.newCachedThreadPool(runnable -> {
                Thread thread = new Thread(runnable, "relay-bridge");
                thread.setDaemon(true);
                return thread;
            });
        }

        void open() throws Exception {
            String target = agentUri();
            WebSocket established = http.newWebSocketBuilder()
                    .connectTimeout(Duration.ofSeconds(10))
                    .buildAsync(URI.create(target), this)
                    .get(15, TimeUnit.SECONDS);
            socket = established;
            sender = new Thread(this::pump, "relay-sender");
            sender.setDaemon(true);
            sender.start();
        }

        /** 中继地址可以直接填 ws(s)://host:port，也可以是完整的 .../agent 路径。 */
        private String agentUri() {
            String url = config.url().trim();
            if (!url.startsWith("ws://") && !url.startsWith("wss://")) {
                url = "wss://" + url;
            }
            StringBuilder sb = new StringBuilder(url);
            if (url.contains("/agent")) {
                sb.append('?');
            } else {
                sb.append(url.endsWith("/") ? "" : "/").append("agent?");
            }
            sb.append("room=").append(encode(config.room()));
            sb.append("&token=").append(encode(config.token()));
            if (config.publicPort() != null && config.publicPort() > 0) {
                sb.append("&port=").append(config.publicPort());
            }
            return sb.toString();
        }

        private String encode(String value) {
            return java.net.URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
        }

        void awaitClose() throws InterruptedException {
            while (!closed.get()) {
                if (done.await(500, TimeUnit.MILLISECONDS)) {
                    return;
                }
            }
        }

        void close() {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            done.countDown();
            WebSocket current = socket;
            if (current != null) {
                try {
                    current.sendClose(WebSocket.NORMAL_CLOSURE, "bye").orTimeout(2, TimeUnit.SECONDS);
                } catch (Exception ignored) {
                    // 已经断了就不用管
                }
                current.abort();
            }
            for (Integer sid : bridges.keySet().toArray(new Integer[0])) {
                closeBridge(sid, false);
            }
            io.shutdownNow();
        }

        /* --- WebSocket.Listener --- */

        @Override
        public void onOpen(WebSocket webSocket) {
            socket = webSocket;
            webSocket.request(1);
        }

        @Override
        public java.util.concurrent.CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            try {
                JsonNode node = mapper.readTree(data.toString());
                if ("ready".equals(node.path("t").asText())) {
                    publicPort = node.path("port").asInt(0);
                    log.info("中继已分配公网端口 {}", publicPort);
                } else if ("error".equals(node.path("t").asText())) {
                    lastError = node.path("message").asText("中继拒绝了连接");
                    log.warn("中继返回错误：{}", lastError);
                    close();
                }
            } catch (Exception e) {
                log.debug("中继文本消息无法解析：{}", data);
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public java.util.concurrent.CompletionStage<?> onBinary(WebSocket webSocket, ByteBuffer data, boolean last) {
            byte[] chunk = new byte[data.remaining()];
            data.get(chunk);
            byte[] frame;
            synchronized (partial) {
                partial.writeBytes(chunk);
                if (!last) {
                    webSocket.request(1);
                    return null;
                }
                frame = partial.toByteArray();
                partial.reset();
            }
            try {
                dispatch(frame);
            } catch (Exception e) {
                log.debug("处理中继帧失败：{}", e.getMessage());
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public java.util.concurrent.CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            if (!closed.get()) {
                lastError = "中继连接已断开（" + statusCode + "）";
                log.info("中继连接关闭：{} {}", statusCode, reason);
            }
            close();
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            if (!closed.get()) {
                lastError = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
                log.warn("中继连接异常：{}", lastError);
            }
            close();
        }

        /* --- 帧处理 --- */

        private void dispatch(byte[] frame) {
            if (frame.length < 5) {
                return;
            }
            byte type = frame[0];
            int sid = ((frame[1] & 0xFF) << 24) | ((frame[2] & 0xFF) << 16)
                    | ((frame[3] & 0xFF) << 8) | (frame[4] & 0xFF);
            switch (type) {
                case FRAME_OPEN -> openBridge(sid);
                case FRAME_DATA -> {
                    Bridge bridge = bridges.get(sid);
                    if (bridge != null) {
                        byte[] payload = new byte[frame.length - 5];
                        System.arraycopy(frame, 5, payload, 0, payload.length);
                        // 队列满说明本机后端跟不上，直接断开这一条，别在内存里越堆越多
                        if (!bridge.inbox.offer(payload)) {
                            closeBridge(sid, true);
                        }
                    }
                }
                case FRAME_CLOSE -> closeBridge(sid, false);
                default -> log.debug("未知中继帧类型 {}", type);
            }
        }

        private void openBridge(int sid) {
            if (bridges.size() >= MAX_BRIDGES) {
                send(FRAME_CLOSE, sid, null);
                return;
            }
            try {
                Socket socket = new Socket();
                socket.setTcpNoDelay(true);
                socket.setSoTimeout(0);
                socket.connect(new InetSocketAddress("127.0.0.1", localPort), 5000);
                Bridge bridge = new Bridge(sid, socket);
                bridges.put(sid, bridge);
                bridge.start();
            } catch (IOException e) {
                log.debug("回连本机端口失败：{}", e.getMessage());
                send(FRAME_CLOSE, sid, null);
            }
        }

        private void closeBridge(int sid, boolean notify) {
            Bridge bridge = bridges.remove(sid);
            if (bridge != null) {
                bridge.close();
            }
            if (notify) {
                send(FRAME_CLOSE, sid, null);
            }
        }

        void send(byte type, int sid, byte[] payload) {
            if (closed.get() || outbox.remainingCapacity() == 0) {
                return;
            }
            int length = 5 + (payload == null ? 0 : payload.length);
            byte[] frame = new byte[length];
            frame[0] = type;
            frame[1] = (byte) (sid >>> 24);
            frame[2] = (byte) (sid >>> 16);
            frame[3] = (byte) (sid >>> 8);
            frame[4] = (byte) sid;
            if (payload != null) {
                System.arraycopy(payload, 0, frame, 5, payload.length);
            }
            outbox.offer(frame);
        }

        /** 单线程发：WebSocket 的发送顺序只按调用顺序保证，多线程并发发会把帧序打乱。 */
        private void pump() {
            while (!closed.get()) {
                byte[] frame;
                try {
                    frame = outbox.poll(500, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                if (frame == null) {
                    continue;
                }
                WebSocket current = socket;
                if (current == null || current.isOutputClosed()) {
                    return;
                }
                try {
                    current.sendBinary(ByteBuffer.wrap(frame), true).get(30, TimeUnit.SECONDS);
                } catch (Exception e) {
                    if (!closed.get()) {
                        lastError = "发送到中继失败：" + e.getMessage();
                    }
                    close();
                    return;
                }
            }
        }

        private final class Bridge {
            private final int sid;
            private final Socket socket;
            private final BlockingQueue<byte[]> inbox = new LinkedBlockingQueue<>(BRIDGE_QUEUE);
            private final AtomicBoolean stopped = new AtomicBoolean();

            Bridge(int sid, Socket socket) {
                this.sid = sid;
                this.socket = socket;
            }

            void start() {
                io.execute(this::drain);
                io.execute(this::read);
            }

            /** 中继 → 本机后端。 */
            private void drain() {
                try {
                    OutputStream out = socket.getOutputStream();
                    while (!stopped.get()) {
                        byte[] payload = inbox.poll(500, TimeUnit.MILLISECONDS);
                        if (payload == null) {
                            continue;
                        }
                        out.write(payload);
                        out.flush();
                    }
                } catch (Exception ignored) {
                    // 连接被对端关掉是常态
                } finally {
                    closeFromIo();
                }
            }

            /** 本机后端 → 中继。 */
            private void read() {
                try {
                    InputStream in = socket.getInputStream();
                    byte[] buffer = new byte[SOCKET_BUFFER];
                    int read;
                    while (!stopped.get() && (read = in.read(buffer)) > 0) {
                        byte[] payload = new byte[read];
                        System.arraycopy(buffer, 0, payload, 0, read);
                        send(FRAME_DATA, sid, payload);
                    }
                } catch (Exception ignored) {
                    // 同上
                } finally {
                    closeFromIo();
                }
            }

            private void closeFromIo() {
                if (!stopped.compareAndSet(false, true)) {
                    return;
                }
                bridges.remove(sid);
                try {
                    socket.close();
                } catch (IOException ignored) {
                    // 已关
                }
                send(FRAME_CLOSE, sid, null);
            }

            void close() {
                if (!stopped.compareAndSet(false, true)) {
                    return;
                }
                try {
                    socket.close();
                } catch (IOException ignored) {
                    // 已关
                }
            }
        }
    }

    /** 给测试与诊断用：隧道当前建立了多少条桥接。 */
    public int activeBridges() {
        Tunnel current = tunnel;
        return current == null ? 0 : current.bridges.size();
    }
}
