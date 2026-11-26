package com.soartv.desktop;

import com.soartv.common.BizException;
import com.soartv.common.ErrorCode;
import com.soartv.config.AppProperties;
import org.apache.catalina.connector.Connector;
import org.apache.catalina.startup.Tomcat;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.boot.web.embedded.tomcat.TomcatWebServer;
import org.springframework.boot.web.server.WebServer;
import org.springframework.context.ApplicationContext;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.List;

/**
 * 局域网共享：在运行中的内嵌 Tomcat 上动态挂一个监听 0.0.0.0 的 connector。
 *
 * <p>为什么不直接改 server.address：那是启动期绑定的，改了要重启进程（还会丢正在编辑的画布）。
 * Tomcat 的 Service 支持运行时 addConnector/removeConnector，开关就是「起一个监听」和「停掉它」，
 * 端口在关闭后立刻从网卡上消失，不会留一个「靠应用层 403 挡住」的假关闭。
 */
@Service
@ConditionalOnProperty(prefix = "app.desktop", name = "enabled", havingValue = "true")
public class LanShareService {

    private static final Logger log = LoggerFactory.getLogger(LanShareService.class);

    private final ApplicationContext context;
    private final AppProperties props;
    private final Object lock = new Object();

    private volatile Connector connector;
    private volatile int port;

    public LanShareService(ApplicationContext context, AppProperties props) {
        this.context = context;
        this.props = props;
    }

    public boolean isEnabled() {
        Connector current = connector;
        return current != null && current.getState().isAvailable();
    }

    public int port() {
        return isEnabled() ? port : 0;
    }

    /** 当前共享状态：未开启时也返回本机地址，前端可以提示「开启后同事用这些地址进来」。 */
    public DesktopDtos.ShareState state() {
        boolean on = isEnabled();
        return new DesktopDtos.ShareState(on, on ? port : 0, localUrls(on ? port : 0));
    }

    public DesktopDtos.ShareState enable(Integer requestedPort) {
        synchronized (lock) {
            if (isEnabled()) {
                return state();
            }
            Tomcat tomcat = tomcat();
            if (tomcat == null) {
                throw new BizException(ErrorCode.INTERNAL_ERROR, "当前不是内嵌 Tomcat，无法开启局域网共享");
            }
            int wanted = requestedPort != null && requestedPort > 0 ? requestedPort : props.getDesktop().getSharePort();
            int chosen = pickPort(wanted);
            Connector created = build(chosen);
            try {
                tomcat.getService().addConnector(created);
                if (!created.getState().isAvailable()) {
                    created.start();
                }
            } catch (Exception e) {
                safeStop(created, tomcat);
                log.warn("开启局域网共享失败：port={}", chosen, e);
                throw new BizException(ErrorCode.INTERNAL_ERROR, "端口 " + chosen + " 监听失败：" + e.getMessage());
            }
            connector = created;
            port = chosen;
            log.info("局域网共享已开启：0.0.0.0:{} → 可用地址 {}", port, localUrls(port));
            return state();
        }
    }

    public DesktopDtos.ShareState disable() {
        synchronized (lock) {
            Connector current = connector;
            connector = null;
            port = 0;
            Tomcat tomcat = tomcat();
            if (current != null && tomcat != null) {
                safeStop(current, tomcat);
                log.info("局域网共享已关闭，端口已释放");
            }
            return state();
        }
    }

    /**
     * 会先试着绑一下：端口被别的进程占着就直接换一个，而不是给用户抛一个看不懂的 BindException。
     */
    private int pickPort(int preferred) {
        if (preferred > 0 && isFree(preferred)) {
            return preferred;
        }
        try (ServerSocket socket = new ServerSocket(0)) {
            socket.setReuseAddress(true);
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "找不到可用端口：" + e.getMessage());
        }
    }

    private boolean isFree(int candidate) {
        // 不用 SO_REUSEADDR：这里要判断的是「现在有没有人在听」，复用会给出假阳性。
        try (ServerSocket socket = new ServerSocket()) {
            socket.bind(new InetSocketAddress("0.0.0.0", candidate), 1);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private Connector build(int sharePort) {
        Connector created = new Connector("org.apache.coyote.http11.Http11NioProtocol");
        created.setPort(sharePort);
        created.setScheme("http");
        created.setSecure(false);
        created.setURIEncoding(StandardCharsets.UTF_8.name());
        created.setProperty("address", "0.0.0.0");
        // 素材上传单个文件可到 200MB：额外 connector 也要放开，否则局域网里传大文件会先被 Tomcat 掐掉
        created.setProperty("maxPostSize", "-1");
        created.setProperty("maxSwallowSize", "-1");
        created.setProperty("connectionTimeout", "20000");
        created.setProperty("compression", "off");
        return created;
    }

    private void safeStop(Connector target, Tomcat tomcat) {
        try {
            target.stop();
            target.destroy();
        } catch (Exception e) {
            log.debug("停止共享 connector 时出错（可忽略）", e);
        }
        try {
            tomcat.getService().removeConnector(target);
        } catch (Exception e) {
            log.debug("移除共享 connector 时出错（可忽略）", e);
        }
    }

    private Tomcat tomcat() {
        if (!(context instanceof WebServerApplicationContext web)) {
            return null;
        }
        WebServer server = web.getWebServer();
        if (!(server instanceof TomcatWebServer embedded)) {
            return null;
        }
        return embedded.getTomcat();
    }

    /** 本机所有可用的局域网 IPv4 地址，排好序（家用/办公网段优先），前端直接展示给用户抄。 */
    public List<String> localUrls(int sharePort) {
        List<String> addresses = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces != null && interfaces.hasMoreElements()) {
                NetworkInterface nic = interfaces.nextElement();
                if (!nic.isUp() || nic.isLoopback() || nic.isVirtual()) {
                    continue;
                }
                Enumeration<InetAddress> inetAddresses = nic.getInetAddresses();
                while (inetAddresses.hasMoreElements()) {
                    InetAddress address = inetAddresses.nextElement();
                    if (address instanceof Inet4Address && !address.isLoopbackAddress()
                            && !address.isLinkLocalAddress()) {
                        addresses.add(address.getHostAddress());
                    }
                }
            }
        } catch (Exception e) {
            log.debug("枚举网卡失败", e);
        }
        addresses.sort(Comparator.comparingInt(LanShareService::addressRank)
                .thenComparing(Comparator.naturalOrder()));
        if (sharePort <= 0) {
            return addresses;
        }
        List<String> urls = new ArrayList<>(addresses.size());
        for (String address : addresses) {
            urls.add("http://" + address + ":" + sharePort);
        }
        return urls;
    }

    private static int addressRank(String address) {
        if (address.startsWith("192.168.")) {
            return 0;
        }
        if (address.startsWith("10.")) {
            return 1;
        }
        if (address.startsWith("172.")) {
            // 172.16.0.0/12 才是私有网段，172.2.x 之类是公网地址，排后面
            String[] parts = address.split("\\.");
            if (parts.length > 1) {
                try {
                    int second = Integer.parseInt(parts[1]);
                    if (second >= 16 && second <= 31) {
                        return 2;
                    }
                } catch (NumberFormatException ignored) {
                    // 落到默认分支
                }
            }
        }
        return 3;
    }
}
