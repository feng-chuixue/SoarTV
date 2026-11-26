package com.soartv.cloud.client;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * 云同步客户端组件的装配条件：桌面端（app.desktop.enabled=true）或
 * 显式开启云同步（app.cloud-sync.enabled=true）时装配。
 *
 * <p>桌面端装配是因为云连接配置改为设置页运行时可填——启动时可能还没配，
 * 但绑定/配置接口必须存在；服务端部署形态维持原样（自己是云端，除非显式开 sync 才需要客户端）。
 */
public class CloudSyncAvailable implements Condition {

    @Override
    public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        Boolean desktop = context.getEnvironment().getProperty("app.desktop.enabled", Boolean.class, false);
        Boolean sync = context.getEnvironment().getProperty("app.cloud-sync.enabled", Boolean.class, false);
        return Boolean.TRUE.equals(desktop) || Boolean.TRUE.equals(sync);
    }
}
