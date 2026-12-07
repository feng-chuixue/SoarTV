package com.soartv.project;

import com.soartv.common.BizException;
import com.soartv.common.ErrorCode;
import com.soartv.project.entity.Canvas;
import com.soartv.project.mapper.CanvasMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 画布导出任务：把「打包」从同步下载改成后台任务，前端才能显示进度条。
 *
 * <p>原来的 /export 是一次性流式响应，浏览器只知道「转了多久」，不知道
 * 「还有几个素材没下载」，进度条没法做。这里改成：
 * <pre>
 * POST /export/task    → 返回 taskId，后台开始打包
 * GET  /export/task/x  → 轮询 {state, phase, done, total}
 * GET  /export/task/x/file → 打包完成后下载 zip
 * </pre>
 *
 * <p>任务表和临时文件都只在内存/临时目录里，1 小时后自动清掉；进程重启即丢，
 * 这是有意的——重来一次即可，不需要持久化。
 */
@Service
public class CanvasExportTaskService {

    private static final Logger log = LoggerFactory.getLogger(CanvasExportTaskService.class);
    /** 临时 zip 保留时长：足够用户点下载，又不会把磁盘堆满。 */
    private static final long KEEP_MILLIS = 60L * 60 * 1000;

    public enum State {
        RUNNING, DONE, FAILED
    }

    public static final class Task {
        public String id;
        public Long userId;
        public Long canvasId;
        public String filename;
        public volatile State state = State.RUNNING;
        public volatile String phase = "准备中";
        public volatile int done;
        public volatile int total;
        public volatile Path file;
        public volatile String error;
        public long createdAt = System.currentTimeMillis();
    }

    private final CanvasExportService exportService;
    private final ProjectService projectService;
    private final CanvasMapper canvasMapper;
    private final ConcurrentHashMap<String, Task> tasks = new ConcurrentHashMap<>();
    private final ExecutorService executor = Executors.newFixedThreadPool(2, runnable -> {
        Thread thread = new Thread(runnable, "canvas-export");
        thread.setDaemon(true);
        return thread;
    });

    public CanvasExportTaskService(CanvasExportService exportService, ProjectService projectService,
                                   CanvasMapper canvasMapper) {
        this.exportService = exportService;
        this.projectService = projectService;
        this.canvasMapper = canvasMapper;
    }

    /** 建任务并开始打包；返回 taskId。 */
    public String start(Long userId, Long canvasId, Set<String> types) {
        // 权限和存在性在入队前先校验一次，别让后台线程才发现没权限
        projectService.requireCanvas(userId, canvasId, ProjectService.ROLE_VIEWER);
        Canvas canvas = canvasMapper.selectById(canvasId);

        Task task = new Task();
        task.id = UUID.randomUUID().toString();
        task.userId = userId;
        task.canvasId = canvasId;
        task.filename = exportService.fileName(canvas == null ? null : canvas.getName());
        tasks.put(task.id, task);
        executor.execute(() -> run(task, types));
        return task.id;
    }

    private void run(Task task, Set<String> types) {
        Path file = null;
        try {
            file = Files.createTempFile("soartv-export-", ".zip");
            task.phase = "准备中";
            try (OutputStream out = Files.newOutputStream(file)) {
                exportService.writeZip(task.userId, task.canvasId, out, types,
                        (phase, done, total) -> {
                            task.phase = phase;
                            task.done = done;
                            task.total = total;
                        });
            }
            task.file = file;
            task.state = State.DONE;
            task.phase = "完成";
            log.info("导出任务完成 task={} canvas={}", task.id, task.canvasId);
        } catch (Exception e) {
            task.state = State.FAILED;
            task.error = e.getMessage() == null ? "导出失败" : e.getMessage();
            log.warn("导出任务失败 task={}: {}", task.id, task.error);
            if (file != null) {
                try {
                    Files.deleteIfExists(file);
                } catch (Exception ignored) {
                    // 清理失败不影响状态
                }
            }
        }
    }

    /** 取任务（带归属校验：别人的任务一律当不存在）。 */
    public Task require(String taskId, Long userId) {
        Task task = tasks.get(taskId);
        if (task == null || !task.userId.equals(userId)) {
            throw new BizException(ErrorCode.NOT_FOUND, "导出任务不存在或已过期");
        }
        return task;
    }

    /** 已完成任务的 zip 文件。 */
    public Task requireFile(String taskId, Long userId) {
        Task task = require(taskId, userId);
        if (task.state == State.FAILED) {
            throw new BizException(ErrorCode.BAD_REQUEST, "导出失败：" + task.error);
        }
        if (task.state != State.DONE || task.file == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "导出还没完成");
        }
        return task;
    }

    /** 定期清掉过期任务和临时文件。 */
    @Scheduled(fixedDelay = 600_000L)
    public void cleanup() {
        long now = System.currentTimeMillis();
        tasks.entrySet().removeIf(entry -> {
            Task task = entry.getValue();
            if (now - task.createdAt < KEEP_MILLIS) {
                return false;
            }
            if (task.file != null) {
                try {
                    Files.deleteIfExists(task.file);
                } catch (Exception ignored) {
                    // ignore
                }
            }
            return true;
        });
    }
}
