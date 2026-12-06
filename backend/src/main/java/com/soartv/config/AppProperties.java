package com.soartv.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.List;

@Data
@Component
@ConfigurationProperties(prefix = "app")
public class AppProperties {

    private Jwt jwt = new Jwt();
    private Cors cors = new Cors();
    private Admin admin = new Admin();
    private Media media = new Media();
    private Job job = new Job();
    private Desktop desktop = new Desktop();
    private Cloud cloud = new Cloud();
    private CloudSync cloudSync = new CloudSync();

    @Data
    public static class Jwt {
        private String secret;
        private long accessTokenMinutes = 30;
        private long refreshTokenDays = 14;
        private String issuer = "soartv";
    }

    @Data
    public static class Cors {
        private List<String> allowedOrigins = List.of("http://localhost:5173");
    }

    @Data
    public static class Admin {
        private String initUsername = "admin";
        private String initPassword = "Admin@123456";
    }

    @Data
    public static class Media {
        private int defaultPageSize = 20;
        private int maxPageSize = 100;
    }

    @Data
    public static class Job {
        /** 视频类任务轮询总超时（秒），默认 15 分钟。 */
        private long videoTimeoutSeconds = 2160;
        /** 两次轮询之间的间隔（毫秒）。 */
        private long pollIntervalMillis = 3000;
    }

    /** 桌面端专属能力（局域网共享、公网中继、优雅退出），只在 app.desktop.enabled=true 时装配。 */
    @Data
    public static class Desktop {
        private boolean enabled = false;
        /** 局域网共享端口；<=0 表示每次开启时自动挑一个空闲端口。 */
        private int sharePort = 0;
        /** 桌面壳退出前调用 /api/desktop/quit 的令牌；为空则关闭该端点。 */
        private String token;
        private Relay relay = new Relay();

        @Data
        public static class Relay {
            /** 中继服务地址，如 wss://relay.example.com/agent */
            private String url;
            private String room;
            private String token;
            /** 希望中继暴露的公网端口，留空由中继分配 */
            private Integer publicPort;
            /** 上次是否处于开启状态，重启后自动重连 */
            private boolean enabled = false;
        }
    }

    /**
     * 云端模式（服务器部署）：账户、项目元数据、成员权限、协同中转、画布快照。
     *
     * <p>画布内容仍以桌面端本地库为准，这里只留最近若干版快照，用于换机恢复与备份。
     */
    @Data
    public static class Cloud {
        private boolean enabled = false;
        /** 每张画布保留多少版快照；旧的随新快照写入一起裁掉。 */
        private int snapshotKeep = 200;
        /** 单个快照体积上限（字节），超出直接拒绝，避免有人把库撑爆。 */
        private long snapshotMaxBytes = 33_554_432L;
        /**
         * 是否允许自助注册。公网默认关闭，靠管理员建号或邀请，
         * 否则一个开放域名很快会被注册机器人扫到。
         */
        private boolean openRegistration = false;
    }

    /**
     * 本地后端 → 云端的同步客户端（桌面端侧配置）。云端侧不用它。
     *
     * <p>本地库是真相：保存立即落 H2，快照按去抖异步推到云端；云端只存快照不做权威。
     */
    @Data
    public static class CloudSync {
        private boolean enabled = false;
        /** 云端地址，如 https://tv.example.com */
        private String url;
        /** 云端账号（本地后端代整个桌面端向云端登录，不是每个浏览器标签各登各的） */
        private String username;
        private String password;
        /** 保存后延迟这么多毫秒才推送，把连续编辑合并成一次快照 */
        private long pushDebounceMillis = 8000;
        /** 保存后多久推云端快照（分钟）：协同实时性靠 op，快照不需要实时，几分钟推一版即可 */
        private long pushDelayMinutes = 2;
    }
}
