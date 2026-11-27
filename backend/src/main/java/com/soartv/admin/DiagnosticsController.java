package com.soartv.admin;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.soartv.asset.FileStorageService;
import com.soartv.common.ApiResponse;
import com.soartv.job.entity.GenerationJob;
import com.soartv.job.mapper.GenerationJobMapper;
import com.soartv.model.entity.ModelChannel;
import com.soartv.model.mapper.ModelChannelMapper;
import com.soartv.security.SecurityUtils;
import com.soartv.skill.entity.UserSkill;
import com.soartv.skill.mapper.UserSkillMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/** 设置页的诊断面板：只暴露当前用户可见的运行状态，不含密钥。 */
@RestController
@RequestMapping("/api/diagnostics")
public class DiagnosticsController {

    private final JdbcTemplate jdbcTemplate;
    private final FileStorageService storageService;
    private final GenerationJobMapper jobMapper;
    private final ModelChannelMapper channelMapper;
    private final UserSkillMapper userSkillMapper;

    @Value("${spring.application.name:soartv}")
    private String appName;

    @Value("${spring.datasource.url:}")
    private String datasourceUrl;

    @Value("${app.storage.max-file-mb:200}")
    private int maxFileMb;

    public DiagnosticsController(JdbcTemplate jdbcTemplate, FileStorageService storageService,
                                 GenerationJobMapper jobMapper, ModelChannelMapper channelMapper,
                                 UserSkillMapper userSkillMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.storageService = storageService;
        this.jobMapper = jobMapper;
        this.channelMapper = channelMapper;
        this.userSkillMapper = userSkillMapper;
    }

    @GetMapping
    public ApiResponse<Diagnostics> get() {
        Long userId = SecurityUtils.currentUserId();
        String dbName = "unknown";
        String dbVersion = "unknown";
        // 用 JDBC 元数据而不是 SELECT DATABASE()/VERSION()：桌面端跑的是 H2，
        // MySQL 方言的查询会抛异常并让 H2 写一份 trace 文件。
        DataSource dataSource = jdbcTemplate.getDataSource();
        if (dataSource != null) {
            try (Connection connection = dataSource.getConnection()) {
                DatabaseMetaData meta = connection.getMetaData();
                dbName = meta.getDatabaseProductName();
                String catalog = connection.getCatalog();
                if (catalog != null && !catalog.isBlank()) {
                    dbName = dbName + " · " + catalog;
                }
                dbVersion = meta.getDatabaseProductVersion();
            } catch (Exception ignored) {
                // 数据库不可用时依然返回其余诊断信息
            }
        }

        long files = 0;
        long bytes = 0;
        String storagePath = "未配置";
        try {
            Path root = storageService.root();
            storagePath = root.toAbsolutePath().toString();
            if (Files.isDirectory(root)) {
                try (Stream<Path> walk = Files.walk(root)) {
                    // 缩略图是可重建的缓存，不参与「素材占用」统计
                    List<Path> items = walk
                            .filter(Files::isRegularFile)
                            .filter(item -> {
                                Path relative = root.relativize(item);
                                return relative.getNameCount() < 2 || !".thumbs".equals(relative.getName(0).toString());
                            })
                            .toList();
                    files = items.size();
                    for (Path item : items) {
                        try {
                            bytes += Files.size(item);
                        } catch (IOException ignored) {
                            // 单个文件读失败不影响整体统计
                        }
                    }
                }
            }
        } catch (Exception ignored) {
            // 存储目录不可读时保持默认值
        }

        long running = jobMapper.selectCount(new LambdaQueryWrapper<GenerationJob>()
                .eq(GenerationJob::getUserId, userId)
                .in(GenerationJob::getStatus, "QUEUED", "RUNNING"));
        long failed = jobMapper.selectCount(new LambdaQueryWrapper<GenerationJob>()
                .eq(GenerationJob::getUserId, userId).eq(GenerationJob::getStatus, "FAILED"));
        long succeeded = jobMapper.selectCount(new LambdaQueryWrapper<GenerationJob>()
                .eq(GenerationJob::getUserId, userId).eq(GenerationJob::getStatus, "SUCCEEDED"));
        long channels = channelMapper.selectCount(new LambdaQueryWrapper<ModelChannel>()
                .eq(ModelChannel::getUserId, userId));
        long enabledChannels = channelMapper.selectCount(new LambdaQueryWrapper<ModelChannel>()
                .eq(ModelChannel::getUserId, userId).eq(ModelChannel::getEnabled, 1));
        long skills = userSkillMapper.selectCount(new LambdaQueryWrapper<UserSkill>()
                .eq(UserSkill::getUserId, userId).eq(UserSkill::getStatus, 1));

        return ApiResponse.ok(new Diagnostics(appName, System.getProperty("java.version"),
                dbName, dbVersion, maskUrl(datasourceUrl), storagePath, files, bytes, maxFileMb,
                running, succeeded, failed, channels, enabledChannels, skills));
    }

    private String maskUrl(String url) {
        if (url == null || url.isBlank()) {
            return "未配置";
        }
        int idx = url.indexOf('?');
        return idx > 0 ? url.substring(0, idx) : url;
    }

    public record Diagnostics(String appName, String javaVersion, String database, String databaseVersion,
                              String jdbcUrl, String storagePath, long storageFiles, long storageBytes,
                              int maxFileMb, long jobsRunning, long jobsSucceeded, long jobsFailed,
                              long channels, long channelsEnabled, long skills) {
    }
}
