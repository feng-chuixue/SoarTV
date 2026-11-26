package com.soartv.config;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.soartv.user.entity.User;
import com.soartv.user.mapper.UserMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * 首次启动时准备管理员账号；已存在则不做任何修改。
 */
@Configuration
public class DataInitializer {

    private static final Logger log = LoggerFactory.getLogger(DataInitializer.class);
    private static final long ROLE_ADMIN = 1L;
    private static final long ROLE_USER = 2L;

    @Bean
    public ApplicationRunner initAdmin(AppProperties props, UserMapper userMapper,
                                       PasswordEncoder encoder, JdbcTemplate jdbc) {
        return args -> {
            String username = props.getAdmin().getInitUsername();
            Long exists = userMapper.selectCount(new LambdaQueryWrapper<User>().eq(User::getUsername, username));
            if (exists != null && exists > 0) {
                return;
            }
            User admin = new User();
            admin.setUsername(username);
            admin.setPasswordHash(encoder.encode(props.getAdmin().getInitPassword()));
            admin.setNickname("管理员");
            admin.setStatus(1);
            userMapper.insert(admin);

            Integer linked = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM sys_user_role WHERE user_id = ?", Integer.class, admin.getId());
            if (linked == null || linked == 0) {
                jdbc.update("INSERT INTO sys_user_role(user_id, role_id) VALUES (?, ?)", admin.getId(), ROLE_ADMIN);
                jdbc.update("INSERT INTO sys_user_role(user_id, role_id) VALUES (?, ?)", admin.getId(), ROLE_USER);
            }
            log.info("已创建初始管理员账号 username={}", username);
        };
    }
}
