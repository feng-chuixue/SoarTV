package com.soartv.job;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.soartv.job.entity.GenerationJob;
import com.soartv.job.mapper.GenerationJobMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 卡住任务的兜底续查。
 *
 * <p>上游其实已经出结果、但本机轮询一直拿不到完成状态（例如 IOOAI 的
 * {@code download_ready} 长时间为 false、轮询线程异常退出），任务会一直停在「生成中」，
 * 直到 36 分钟超时。这里每 2 分钟扫一遍「RUNNING 且开始超过 10 分钟、保存了上游任务号」
 * 的任务，按任务号续查一次：上游已完成就落盘并回填节点，仍在生成则下次再查。
 *
 * <p>只在后台单线程串行做，不阻塞前端请求；镜像任务（协作者机器上的任务）不处理。
 */
@Component
public class JobWatchdog {

    private static final Logger log = LoggerFactory.getLogger(JobWatchdog.class);
    /** 开始超过这么多分钟还 RUNNING 才认为「可能卡住」。 */
    private static final long STUCK_AFTER_MINUTES = 10;
    /** 每轮最多续查几个，避免上游批量请求。 */
    private static final int SCAN_LIMIT = 3;

    private final GenerationJobMapper jobMapper;
    private final JobExecutor jobExecutor;
    private final Set<Long> resuming = ConcurrentHashMap.newKeySet();
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "job-watchdog");
        thread.setDaemon(true);
        return thread;
    });

    public JobWatchdog(GenerationJobMapper jobMapper, JobExecutor jobExecutor) {
        this.jobMapper = jobMapper;
        this.jobExecutor = jobExecutor;
    }

    @Scheduled(initialDelay = 120_000, fixedDelay = 120_000)
    public void resumeStuckJobs() {
        List<GenerationJob> stuck;
        try {
            stuck = jobMapper.selectList(new LambdaQueryWrapper<GenerationJob>()
                    .eq(GenerationJob::getStatus, "RUNNING")
                    .isNotNull(GenerationJob::getRemoteTaskId)
                    .ne(GenerationJob::getRemoteTaskId, "")
                    .lt(GenerationJob::getStartedAt, LocalDateTime.now().minusMinutes(STUCK_AFTER_MINUTES))
                    .and(w -> w.ne(GenerationJob::getRemote, 1).or().isNull(GenerationJob::getRemote))
                    .orderByDesc(GenerationJob::getId)
                    .last("limit " + SCAN_LIMIT));
        } catch (Exception ex) {
            log.warn("扫描卡住任务失败：{}", ex.getMessage());
            return;
        }
        for (GenerationJob job : stuck) {
            if (!resuming.add(job.getId())) {
                continue;
            }
            executor.execute(() -> {
                try {
                    Map<String, Object> out = jobExecutor.requery(job.getId(), job.getUserId());
                    log.info("卡住任务续查 #{} 结果 {}", job.getId(), out.get("status"));
                } catch (Exception ex) {
                    log.info("卡住任务续查 #{} 未恢复：{}", job.getId(), ex.getMessage());
                } finally {
                    resuming.remove(job.getId());
                }
            });
        }
    }
}
