package com.soartv.desktop;

import com.soartv.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 桌面子进程的「跟着宿主走」保护。
 *
 * <p>正常关窗时外壳会调 /api/desktop/quit，走 Spring 的关停流程。但用户「强制退出」或外壳崩溃时，
 * 子进程会被留成孤儿：H2 的文件锁还在，下次启动就会失败，任务线程也会继续跑。
 * 这里盯着父进程，发现它没了就自己体面退出。
 *
 * <p>只在由外壳拉起时生效（外壳会传 SOARTV_DESKTOP_TOKEN）：命令行手动跑 local profile 时
 * 父进程可能是终端的 shell，写日志/退出会把开发调试搞乱。
 */
@Component
@ConditionalOnProperty(prefix = "app.desktop", name = "enabled", havingValue = "true")
public class DesktopSupervisor {

    private static final Logger log = LoggerFactory.getLogger(DesktopSupervisor.class);

    private final boolean guarded;
    private final ProcessHandle parent;

    public DesktopSupervisor(AppProperties props) {
        String token = props.getDesktop().getToken();
        this.guarded = token != null && !token.isBlank();
        this.parent = ProcessHandle.current().parent().orElse(null);
    }

    @Scheduled(fixedDelay = 5000, initialDelay = 15000)
    public void watchParent() {
        if (!guarded || parent == null) {
            return;
        }
        if (!parent.isAlive()) {
            log.warn("宿主窗口已退出（pid={}），本地服务随之关停", parent.pid());
            System.exit(0);
        }
    }
}
