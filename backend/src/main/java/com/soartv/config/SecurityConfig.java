package com.soartv.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.soartv.common.ApiResponse;
import com.soartv.common.ErrorCode;
import com.soartv.security.JwtAuthFilter;
import com.soartv.security.JwtService;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

import java.io.IOException;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(10);
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http,
                                                   JwtAuthFilter jwtAuthFilter,
                                                   JwtService jwtService,
                                                   ObjectMapper objectMapper) throws Exception {
        http
                .csrf(AbstractHttpConfigurer::disable)
                .cors(Customizer.withDefaults())
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        .requestMatchers("/api/auth/**", "/api/public/**").permitAll()
                        .requestMatchers("/files/**").permitAll()
                        // WebSocket 握手用 query 里的协同票据自校验，不走 Bearer 头
                        .requestMatchers("/ws/**").permitAll()
                        .requestMatchers("/health", "/ready", "/actuator/health", "/actuator/info").permitAll()
                        .requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html", "/error").permitAll()
                        // 单进程托管前端时，首页、静态资源与深链（history 路由）都是公开文件，
                        // 真正的鉴权在 /api/** 上做
                        .requestMatchers(request -> HttpMethod.GET.matches(request.getMethod())
                                && isStaticUiRequest(request.getRequestURI())).permitAll()
                        // 桌面壳的退出回调：外壳拿不到 JWT，靠启动时生成的令牌自校验
                        .requestMatchers("/api/desktop/quit").permitAll()
                        // 编辑菜单焦点状态：Tauri 外壳轮询它来切换 macOS 菜单，外壳没有登录态；
                        // 后端只监听 127.0.0.1，且这里只存一个布尔值
                        .requestMatchers("/api/desktop/edit-menu-focus").permitAll()
                        // 桌面接口（信息探测/共享/中继/热更新）对所有登录用户开放：
                        // 桌面端是单机应用，设置页的共享面板挂在普通用户下也要能加载；
                        // 真正的后台管理（用户/任务）仍在 /api/admin/** 里限管理员
                        .requestMatchers("/api/admin/**").hasRole("ADMIN")
                        .requestMatchers("/api/desktop/**").authenticated()
                        .anyRequest().authenticated())
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint((request, response, authException) -> {
                            Object errCode = request.getAttribute(JwtAuthFilter.ATTR_JWT_ERROR);
                            boolean expired = errCode instanceof Integer i && i == ErrorCode.TOKEN_EXPIRED.code();
                            ErrorCode code = expired ? ErrorCode.TOKEN_EXPIRED : ErrorCode.UNAUTHORIZED;
                            writeError(response, objectMapper, code);
                        })
                        .accessDeniedHandler((request, response, deniedException) ->
                                writeError(response, objectMapper, ErrorCode.FORBIDDEN)))
                .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }

    /**
     * 前端页面与静态资源：只放行 GET，且排除后端自己的路径前缀。
     * 这样 /canvas/12 这类深链刷新不会被 401 挡住，/api/** 仍然要带令牌。
     */
    private static boolean isStaticUiRequest(String uri) {
        if (uri == null || uri.isEmpty()) {
            return false;
        }
        return !(uri.startsWith("/api") || uri.startsWith("/ws") || uri.startsWith("/actuator")
                || uri.startsWith("/files") || uri.startsWith("/swagger") || uri.startsWith("/v3/")
                || uri.startsWith("/health") || uri.startsWith("/ready") || uri.startsWith("/error"));
    }

    private void writeError(HttpServletResponse response, ObjectMapper mapper, ErrorCode code) throws IOException {
        response.setStatus(code.status().value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        mapper.writeValue(response.getWriter(), ApiResponse.fail(code.code(), code.message()));
    }
}
