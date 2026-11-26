package com.soartv.collab;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.server.standard.ServletServerContainerFactoryBean;

/**
 * 协同通道挂在 /ws/canvas/{canvasId}。走同源：开发期 Vite 代理，生产期和 REST 同端口，
 * 桌面端的主机模式将来也是同一份代码跑在本机回环地址上。
 */
@Configuration
@EnableWebSocket
public class CollabWebSocketConfig implements WebSocketConfigurer {

    private final CanvasCollabWebSocketHandler handler;
    private final CollabHandshakeInterceptor interceptor;

    public CollabWebSocketConfig(CanvasCollabWebSocketHandler handler, CollabHandshakeInterceptor interceptor) {
        this.handler = handler;
        this.interceptor = interceptor;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(handler, "/ws/canvas/*")
                .addInterceptors(interceptor)
                .setAllowedOriginPatterns("*");
    }

    /**
     * 单条 op 里可能带整段文本数据（分镜表、提示词），默认 8KB 的文本缓冲不够用。
     * 会话不设空闲超时，前端自己用心跳判断死链。
     */
    @Bean
    public ServletServerContainerFactoryBean webSocketContainer() {
        ServletServerContainerFactoryBean container = new ServletServerContainerFactoryBean();
        container.setMaxTextMessageBufferSize(2 * 1024 * 1024);
        container.setMaxBinaryMessageBufferSize(2 * 1024 * 1024);
        container.setMaxSessionIdleTimeout(0L);
        return container;
    }
}
