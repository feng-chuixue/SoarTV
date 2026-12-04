package com.soartv.job;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.soartv.asset.AssetDtos;
import com.soartv.asset.AssetService;
import com.soartv.common.BizException;
import com.soartv.common.ErrorCode;
import com.soartv.common.PageResult;
import com.soartv.job.entity.GenerationJob;
import com.soartv.job.mapper.GenerationJobMapper;
import com.soartv.model.entity.ModelChannel;
import com.soartv.model.entity.ModelEntry;
import com.soartv.model.mapper.ModelChannelMapper;
import com.soartv.model.mapper.ModelEntryMapper;
import com.soartv.plugin.PluginDtos.ProviderDef;
import com.soartv.plugin.PluginParamGuard;
import com.soartv.plugin.PluginProtocolResolver;
import com.soartv.plugin.PluginService;
import com.soartv.project.NodeStateService;
import com.soartv.project.ProjectService;
import com.soartv.project.entity.Canvas;
import com.soartv.project.entity.CanvasNode;
import com.soartv.project.entity.Project;
import com.soartv.project.mapper.CanvasMapper;
import com.soartv.project.mapper.CanvasNodeMapper;
import com.soartv.project.mapper.ProjectMapper;
import com.soartv.skill.SkillService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@Service
public class JobService {

    private static final Logger log = LoggerFactory.getLogger(JobService.class);

    private final GenerationJobMapper jobMapper;
    private final ModelChannelMapper channelMapper;
    private final ModelEntryMapper entryMapper;
    private final NodeStateService nodeStateService;
    private final AssetService assetService;
    private final JobExecutor jobExecutor;
    private final SkillService skillService;
    private final ObjectMapper objectMapper;
    private final ProjectService projectService;
    private final PluginProtocolResolver pluginResolver;
    private final PluginService pluginService;
    private final PluginParamGuard paramGuard;
    /** 启动收尾要检查节点上有没有产物、以及把结果补写回节点。 */
    private final CanvasNodeMapper nodeMapper;
    /** 任务中心展示「所属项目 / 画布」。 */
    private final CanvasMapper canvasMapper;
    private final ProjectMapper projectMapper;
    /** 启动续查跑在后台串行线程：不要把上游网络请求压在应用启动事件里。 */
    private final java.util.concurrent.ExecutorService recoverExecutor =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread thread = new Thread(r, "job-recover");
                thread.setDaemon(true);
                return thread;
            });

    public JobService(GenerationJobMapper jobMapper, ModelChannelMapper channelMapper, ModelEntryMapper entryMapper,
                      NodeStateService nodeStateService, AssetService assetService, JobExecutor jobExecutor,
                      SkillService skillService, ObjectMapper objectMapper, ProjectService projectService,
                      PluginProtocolResolver pluginResolver, PluginService pluginService,
                      PluginParamGuard paramGuard, CanvasNodeMapper nodeMapper,
                      CanvasMapper canvasMapper, ProjectMapper projectMapper) {
        this.jobMapper = jobMapper;
        this.channelMapper = channelMapper;
        this.entryMapper = entryMapper;
        this.nodeStateService = nodeStateService;
        this.assetService = assetService;
        this.jobExecutor = jobExecutor;
        this.skillService = skillService;
        this.objectMapper = objectMapper;
        this.projectService = projectService;
        this.pluginResolver = pluginResolver;
        this.pluginService = pluginService;
        this.paramGuard = paramGuard;
        this.nodeMapper = nodeMapper;
        this.canvasMapper = canvasMapper;
        this.projectMapper = projectMapper;
    }

    /** 「重启打断」的固定文案：只用于收尾，不覆盖真正的渠道错误。 */
    private static final String RESTART_INTERRUPT = "应用重启导致生成中断，请重新生成";
    /** 保存了上游任务号的视频任务：文案提示可以去任务中心「查询结果」续上。 */
    private static final String RESTART_INTERRUPT_RESUMABLE =
            "应用重启导致生成中断；上游任务号已保存，任务中心点「查询结果」可续上";
    /** 启动续查的上限：逐个查上游，避免启动时打太多外部请求。 */
    private static final int RECOVER_RESUME_LIMIT = 20;
    /** 启动时回填节点的扫描上限：只补最近一周的成功任务，避免大库启动变慢。 */
    private static final int NODE_BACKFILL_LIMIT = 50;

    /**
     * 应用启动：收尾上次进程退出时没跑完的任务。
     *
     * <p>任务跑在内存执行器里，进程一死就没人接手。但「没跑完」不等于「没生成」：
     * 结果可能在崩溃前已经落盘 / 入库 / 写进节点。所以收尾按产物分三档：
     * <ol>
     *   <li>已有产物（result_asset_id / result_text / 节点上有媒体）→ 恢复成成功，回填节点；</li>
     *   <li>确实没有产物 → 标失败，节点推到 ERROR（否则永远转圈）；</li>
     *   <li>历史上被旧版收尾误判成「重启中断」、但其实有产物的任务 → 一并恢复。</li>
     * </ol>
     * 另有一档「任务已成功但节点没回写」（崩溃在 SUCCEEDED 与 syncNode 之间），
     * 启动时按最近一周补写节点，避免「任务中心显示成功、画布上却没有视频」。
     */
    @EventListener(ApplicationReadyEvent.class)
    public void recoverInterruptedJobs() {
        try {
            recoverRunningJobs();
            recoverMisjudgedRestartJobs();
            backfillSucceededNodes();
        } catch (Exception ex) {
            log.warn("启动收尾中断任务失败：{}", ex.getMessage());
        }
    }

    private void recoverRunningJobs() {
        List<GenerationJob> stale = jobMapper.selectList(new LambdaQueryWrapper<GenerationJob>()
                .in(GenerationJob::getStatus, "QUEUED", "RUNNING"));
        if (stale.isEmpty()) {
            return;
        }
        int recovered = 0;
        int failed = 0;
        int discarded = 0;
        List<GenerationJob> resumable = new java.util.ArrayList<>();
        for (GenerationJob job : stale) {
            if (hasResult(job) || nodeHasMedia(job)) {
                // 视频/图片已经生成好，只是状态没来得及落库：救回来，不要逼用户重新生成
                job.setStatus("SUCCEEDED");
                job.setProgress(100);
                job.setFinishedAt(LocalDateTime.now());
                job.setErrorMessage(null);
                jobMapper.updateById(job);
                restoreNode(job);
                recovered++;
            } else if (neverStarted(job)) {
                // 执行器还没取到就重启了：它从没提交给模型，不该在任务中心留下一条失败记录
                discardNeverStarted(job);
                discarded++;
            } else if (canResume(job) && resumable.size() < RECOVER_RESUME_LIMIT) {
                // 有上游任务号：先标成「可续查」，后台拿任务号去问上游，完成就自动恢复
                job.setStatus("FAILED");
                job.setErrorMessage(RESTART_INTERRUPT_RESUMABLE);
                job.setFinishedAt(LocalDateTime.now());
                jobMapper.updateById(job);
                markNodeError(job, "应用重启，正在尝试续查结果");
                resumable.add(job);
                failed++;
            } else {
                job.setStatus("FAILED");
                job.setErrorMessage(RESTART_INTERRUPT);
                job.setFinishedAt(LocalDateTime.now());
                jobMapper.updateById(job);
                markNodeError(job, RESTART_INTERRUPT);
                failed++;
            }
        }
        for (GenerationJob job : resumable) {
            long jobId = job.getId();
            recoverExecutor.execute(() -> resumeInterruptedJob(jobId));
        }
        log.info("启动收尾：恢复已完成任务 {} 个、标失败 {} 个、删除未开始 {} 个（原本 QUEUED/RUNNING），其中 {} 个将后台续查",
                recovered, failed, discarded, resumable.size());
    }

    /** 从未开始执行：执行器没取到（started_at 为空），没有产物、也没有上游任务号。 */
    private boolean neverStarted(GenerationJob job) {
        return "QUEUED".equals(job.getStatus()) && job.getStartedAt() == null
                && !hasResult(job)
                && !nodeHasMedia(job)
                && (job.getRemoteTaskId() == null || job.getRemoteTaskId().isBlank());
    }

    /** 未开始的任务：删掉记录，把节点从「生成中」恢复成空闲。 */
    private void discardNeverStarted(GenerationJob job) {
        try {
            if (job.getCanvasId() != null && job.getNodeKey() != null) {
                Map<String, Object> extra = new java.util.LinkedHashMap<>();
                extra.put("error", "");
                extra.put("jobId", null);
                extra.put("progress", 0);
                nodeStateService.update(job.getCanvasId(), job.getNodeKey(), "IDLE", extra, job.getUserId());
            }
            jobMapper.deleteById(job.getId());
            log.info("启动收尾：删除未开始的任务 #{}（从未提交给模型）", job.getId());
        } catch (Exception ex) {
            log.warn("删除未开始任务失败 jobId={}: {}", job.getId(), ex.getMessage());
        }
    }

    /** 视频任务且保存过上游任务号，才能续查（插件/内置视频都走 requery）。 */
    private boolean canResume(GenerationJob job) {
        return "VIDEO".equals(job.getCapability())
                && job.getRemoteTaskId() != null && !job.getRemoteTaskId().isBlank()
                && job.getChannelId() != null;
    }

    /** 后台续查一个中断任务：上游完成就落库并回填节点；还在跑/失败就保留可查询提示。 */
    private void resumeInterruptedJob(long jobId) {
        try {
            GenerationJob job = jobMapper.selectById(jobId);
            if (job == null || job.getUserId() == null) {
                return;
            }
            Map<String, Object> out = jobExecutor.requery(jobId, job.getUserId());
            Object status = out.get("status");
            log.info("启动续查任务 #{} 结果：{}", jobId, status);
            if (!"SUCCEEDED".equals(String.valueOf(status))) {
                GenerationJob latest = jobMapper.selectById(jobId);
                if (latest != null) {
                    latest.setErrorMessage("应用重启导致生成中断；上游仍在生成，稍后可在任务中心点「查询结果」");
                    jobMapper.updateById(latest);
                }
            }
        } catch (Exception ex) {
            log.info("启动续查任务 #{} 失败：{}", jobId, ex.getMessage());
        }
    }

    @jakarta.annotation.PreDestroy
    public void shutdownRecoverExecutor() {
        recoverExecutor.shutdownNow();
    }

    /** 旧版收尾一律标失败：把「其实有产物」的那批救回来（含本次升级前已经产生的误判）。 */
    private void recoverMisjudgedRestartJobs() {
        List<GenerationJob> misjudged = jobMapper.selectList(new LambdaQueryWrapper<GenerationJob>()
                .eq(GenerationJob::getStatus, "FAILED")
                .like(GenerationJob::getErrorMessage, "应用重启导致生成中断")
                .isNotNull(GenerationJob::getResultAssetId)
                .orderByDesc(GenerationJob::getId)
                .last("limit " + NODE_BACKFILL_LIMIT));
        int fixed = 0;
        for (GenerationJob job : misjudged) {
            job.setStatus("SUCCEEDED");
            job.setProgress(100);
            job.setErrorMessage(null);
            jobMapper.updateById(job);
            restoreNode(job);
            fixed++;
        }
        if (fixed > 0) {
            log.info("启动收尾：修正 {} 个被误判为重启中断的任务（已有产物）", fixed);
        }
    }

    /** 任务已成功但节点没回写（崩溃在 SUCCEEDED 与 syncNode 之间）：按最近一周补一次。 */
    private void backfillSucceededNodes() {
        List<GenerationJob> done = jobMapper.selectList(new LambdaQueryWrapper<GenerationJob>()
                .eq(GenerationJob::getStatus, "SUCCEEDED")
                .isNotNull(GenerationJob::getResultAssetId)
                .isNotNull(GenerationJob::getCanvasId)
                .isNotNull(GenerationJob::getNodeKey)
                .ge(GenerationJob::getFinishedAt, LocalDateTime.now().minusDays(7))
                .orderByDesc(GenerationJob::getId)
                .last("limit " + NODE_BACKFILL_LIMIT));
        int fixed = 0;
        for (GenerationJob job : done) {
            if (nodeNeedsRestore(job)) {
                restoreNode(job);
                fixed++;
            }
        }
        if (fixed > 0) {
            log.info("启动收尾：给 {} 个已完成任务补写画布节点", fixed);
        }
    }

    /** 有产物：资产已入库或文本结果已落库。 */
    private boolean hasResult(GenerationJob job) {
        if (job.getResultAssetId() != null) {
            return true;
        }
        return job.getResultText() != null && !job.getResultText().isBlank();
    }

    private CanvasNode findNode(GenerationJob job) {
        if (job.getCanvasId() == null || job.getNodeKey() == null) {
            return null;
        }
        try {
            return nodeMapper.selectOne(new LambdaQueryWrapper<CanvasNode>()
                    .eq(CanvasNode::getCanvasId, job.getCanvasId())
                    .eq(CanvasNode::getNodeKey, job.getNodeKey())
                    .last("limit 1"));
        } catch (Exception ex) {
            return null;
        }
    }

    /** 节点上已经有可播放的媒体（url 非空）。 */
    private boolean nodeHasMedia(GenerationJob job) {
        CanvasNode node = findNode(job);
        return node != null && !nodeUrl(node).isBlank();
    }

    /** 成功任务但节点还没产物：url 为空，或状态仍停在 RUNNING。 */
    private boolean nodeNeedsRestore(GenerationJob job) {
        CanvasNode node = findNode(job);
        if (node == null) {
            return false;
        }
        return nodeUrl(node).isBlank() || "RUNNING".equals(node.getStatus());
    }

    private String nodeUrl(CanvasNode node) {
        if (node == null || node.getData() == null || node.getData().isBlank()) {
            return "";
        }
        try {
            return objectMapper.readTree(node.getData()).path("url").asText("");
        } catch (Exception ex) {
            return "";
        }
    }

    /** 把任务产物回填到画布节点（DONE）。节点已有 url 时保留，只清错误、补状态。 */
    private void restoreNode(GenerationJob job) {
        if (job.getCanvasId() == null || job.getNodeKey() == null) {
            return;
        }
        try {
            CanvasNode node = findNode(job);
            Map<String, Object> extra = new java.util.LinkedHashMap<>();
            extra.put("jobId", job.getId());
            extra.put("error", "");
            extra.put("progress", 100);
            if (job.getResultText() != null) {
                extra.put("text", job.getResultText());
            }
            // 产物归属校验（AGENTS.md 3.5）：只有资产名带着本次任务号（「生成的视频 #34」）
            // 才允许覆盖节点。协同对齐补下载的素材会占 asset id，resultAssetId 一旦错位，
            // 不加校验的回填会把旧素材 url 写进节点——画布上就是「新片被旧片替换」。
            AssetDtos.AssetView produced = null;
            if (job.getResultAssetId() != null) {
                produced = assetService.listByIds(job.getUserId(), List.of(job.getResultAssetId()))
                        .stream().findFirst().orElse(null);
                if (produced != null && !JobProductGuard.belongsTo(job.getId(), produced.name())) {
                    log.warn("任务产物归属校验失败，跳过节点覆盖 jobId={} assetId={} name={}",
                            job.getId(), produced.id(), produced.name());
                    produced = null;
                }
            }
            // 复制出来的副本：带着旧产物，但这次生成成功后要把旧产物（含版本历史）清掉，
            // 节点上只留新生成的。否则旧视频会一直挂在 2/2 这类版本条里。
            // 只有归属校验通过才清：否则副本的旧产物被清空、新产物又补不进来，节点直接变空。
            boolean duplicated = isDuplicated(node);
            if (duplicated && produced != null) {
                extra.put("versions", List.of());
                extra.put("versionIndex", 0);
                extra.put("mediaSize", "");
                extra.put("duplicated", false);
            }
            if ((nodeUrl(node).isBlank() || duplicated) && produced != null) {
                extra.put("assetId", produced.id());
                extra.put("url", produced.url());
            }
            nodeStateService.update(job.getCanvasId(), job.getNodeKey(), "DONE", extra, job.getUserId());
        } catch (Exception ex) {
            log.warn("回填节点失败 jobId={}: {}", job.getId(), ex.getMessage());
        }
    }

    /** 节点 data 里是否带 duplicated 标记（复制出来的副本）。 */
    private boolean isDuplicated(CanvasNode node) {
        try {
            String raw = node.getData();
            if (raw == null || raw.isBlank()) {
                return false;
            }
            com.fasterxml.jackson.databind.JsonNode data = objectMapper.readTree(raw);
            return data.path("duplicated").asBoolean(false);
        } catch (Exception e) {
            return false;
        }
    }

    private void markNodeError(GenerationJob job, String reason) {
        if (job.getCanvasId() == null || job.getNodeKey() == null) {
            return;
        }
        try {
            Map<String, Object> extra = new java.util.LinkedHashMap<>();
            extra.put("error", reason);
            nodeStateService.update(job.getCanvasId(), job.getNodeKey(), "ERROR", extra, job.getUserId());
        } catch (Exception ex) {
            log.warn("收尾中断任务时更新节点失败 jobId={}: {}", job.getId(), ex.getMessage());
        }
    }

    public JobDtos.JobView create(Long userId, JobDtos.CreateJobRequest req) {
        // 生成会写画布节点状态：挂在协作项目/画布上时必须是 EDITOR 及以上
        if (req.canvasId() != null) {
            projectService.requireCanvas(userId, req.canvasId(), ProjectService.ROLE_EDITOR);
        } else if (req.projectId() != null) {
            projectService.requireProject(userId, req.projectId(), ProjectService.ROLE_EDITOR);
        }
        String capability = req.capability().toUpperCase();
        if (!List.of("TEXT", "IMAGE", "VIDEO", "AUDIO").contains(capability)) {
            throw BizException.badRequest("不支持的能力类型: " + req.capability());
        }
        ModelEntry model = resolveModel(userId, capability, req.channelId(), req.modelKey());
        ModelChannel channel = channelMapper.selectById(model.getChannelId());
        if (channel == null || channel.getEnabled() != 1) {
            throw BizException.badRequest("模型渠道已停用，请到模型配置中检查");
        }

        GenerationJob job = new GenerationJob();
        job.setUserId(userId);
        job.setProjectId(req.projectId());
        job.setCanvasId(req.canvasId());
        job.setNodeKey(req.nodeKey());
        job.setCapability(capability);
        job.setChannelId(channel.getId());
        job.setModelKey(model.getModelKey());
        job.setPrompt(promptWithSkill(userId, req));
        job.setParams(writeParams(userId, channel, model.getModelKey(), capability, req));
        job.setStatus("QUEUED");
        job.setProgress(0);
        job.setRetryCount(0);
        jobMapper.insert(job);

        if (req.canvasId() != null && req.nodeKey() != null) {
            // 重新发起生成：顺手把上一次的报错清掉，节点不能带着旧错误进入新一轮
            nodeStateService.update(req.canvasId(), req.nodeKey(), "RUNNING", Map.of("error", ""), userId);
        }

        jobExecutor.runAsync(job.getId());
        return toView(job);
    }

    private ModelEntry resolveModel(Long userId, String capability, Long channelId, String modelKey) {
        LambdaQueryWrapper<ModelEntry> query = new LambdaQueryWrapper<ModelEntry>()
                .eq(ModelEntry::getCapability, capability).eq(ModelEntry::getEnabled, 1);
        if (channelId != null) {
            query.eq(ModelEntry::getChannelId, channelId);
        }
        if (modelKey != null && !modelKey.isBlank()) {
            query.eq(ModelEntry::getModelKey, modelKey);
        }
        List<ModelEntry> candidates = entryMapper.selectList(query);
        List<ModelChannel> owned = channelMapper.selectList(new LambdaQueryWrapper<ModelChannel>()
                .eq(ModelChannel::getUserId, userId).eq(ModelChannel::getEnabled, 1));
        List<Long> ownedIds = owned.stream().map(ModelChannel::getId).toList();
        List<ModelEntry> usable = candidates.stream().filter(c -> ownedIds.contains(c.getChannelId())).toList();
        if (usable.isEmpty()) {
            throw new BizException(ErrorCode.BAD_REQUEST,
                    "没有可用的 " + capability + " 模型，请先在「设置 · 模型渠道」中添加渠道与模型");
        }
        ModelEntry picked = usable.get(0);
        if (channelId == null) {
            // 优先级：能力默认模型 > 默认渠道下的模型 > 第一个可用模型
            ModelEntry preferredModel = usable.stream()
                    .filter(c -> c.getIsDefault() != null && c.getIsDefault() == 1).findFirst().orElse(null);
            if (preferredModel != null) {
                return preferredModel;
            }
            Long defaultChannel = owned.stream().filter(c -> c.getIsDefault() == 1).map(ModelChannel::getId)
                    .findFirst().orElse(null);
            if (defaultChannel != null) {
                picked = usable.stream().filter(c -> c.getChannelId().equals(defaultChannel)).findFirst()
                        .orElse(picked);
            }
        }
        return picked;
    }

    public JobDtos.JobView get(Long userId, Long jobId) {
        GenerationJob job = jobMapper.selectById(jobId);
        if (job == null) {
            throw BizException.notFound("任务");
        }
        if (!job.getUserId().equals(userId)) {
            // 协作者要能看到同一张画布上的任务：刷新后对账、看对方在跑什么
            if (job.getCanvasId() == null) {
                throw new BizException(ErrorCode.FORBIDDEN, "无权查看该任务");
            }
            projectService.requireCanvas(userId, job.getCanvasId(), ProjectService.ROLE_VIEWER);
        }
        return toView(job);
    }

    /**
     * 清除已完成的任务记录（成功 / 失败 / 取消），进行中的保留。
     * 只删任务行，不动生成的产物和素材；画布上的节点、资产都不受影响。
     */
    public int clearFinished(Long userId, Long canvasId) {
        com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<GenerationJob> update =
                new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<GenerationJob>()
                        .in(GenerationJob::getStatus, List.of("SUCCEEDED", "FAILED", "CANCELED"))
                        .eq(GenerationJob::getCleared, 0)
                        .set(GenerationJob::getCleared, 1);
        if (canvasId != null) {
            // 共享画布：任务属于画布，清理按画布来（页面上看到的就是这些）
            projectService.requireCanvas(userId, canvasId, ProjectService.ROLE_EDITOR);
            update.eq(GenerationJob::getCanvasId, canvasId);
        } else {
            update.eq(GenerationJob::getUserId, userId);
        }
        return jobMapper.update(null, update);
    }

    public PageResult<JobDtos.JobView> list(Long userId, String status, Long canvasId, long page, long size) {
        LambdaQueryWrapper<GenerationJob> query = new LambdaQueryWrapper<GenerationJob>()
                .orderByDesc(GenerationJob::getId);
        if (canvasId != null) {
            // 生成历史按画布看：共享画布上所有人的产物都在，不按发起人过滤。
            // 胶囊里「清除」过的任务只从这里隐藏，任务中心（不带 canvasId）仍然看得到。
            projectService.requireCanvas(userId, canvasId, ProjectService.ROLE_VIEWER);
            query.eq(GenerationJob::getCanvasId, canvasId).eq(GenerationJob::getCleared, 0);
        } else {
            query.eq(GenerationJob::getUserId, userId);
        }
        if (status != null && !status.isBlank()) {
            query.eq(GenerationJob::getStatus, status.toUpperCase());
        }
        Page<GenerationJob> result = jobMapper.selectPage(new Page<>(page, Math.min(size, 100)), query);
        return PageResult.of(result, this::toView);
    }

    public void cancel(Long userId, Long jobId) {
        GenerationJob job = jobMapper.selectById(jobId);
        if (job == null || !job.getUserId().equals(userId)) {
            throw BizException.notFound("任务");
        }
        if (job.getRemote() != null && job.getRemote() == 1) {
            // 镜像行只是本地的一张「对方任务」快照：标成 CANCELED 会让本机和对方状态不一致，
            // 真正的取消必须在任务所在的机器上执行
            throw BizException.badRequest("这是协作者发起的任务，请让对方在那边取消");
        }
        if (!List.of("QUEUED", "RUNNING").contains(job.getStatus())) {
            throw BizException.badRequest("任务已结束，无法取消");
        }
        job.setStatus("CANCELED");
        job.setFinishedAt(LocalDateTime.now());
        jobMapper.updateById(job);
        if (job.getCanvasId() != null && job.getNodeKey() != null) {
            nodeStateService.update(job.getCanvasId(), job.getNodeKey(), "IDLE", Map.of("error", ""), userId);
        }
    }

    JobDtos.JobView toView(GenerationJob job) {
        // 镜像任务没有本地资产行，产物地址由 node 事件带过来存在 remote_url
        String assetUrl = job.getRemoteUrl();
        String projectName = null;
        String canvasName = null;
        String nodeTitle = null;
        CanvasNode node = null;
        if (job.getCanvasId() != null && job.getNodeKey() != null) {
            node = nodeMapper.selectOne(new LambdaQueryWrapper<CanvasNode>()
                    .eq(CanvasNode::getCanvasId, job.getCanvasId())
                    .eq(CanvasNode::getNodeKey, job.getNodeKey())
                    .last("limit 1"));
        }
        if (job.getProjectId() != null) {
            Project project = projectMapper.selectById(job.getProjectId());
            projectName = project == null ? null : project.getName();
        }
        if (job.getCanvasId() != null) {
            Canvas canvas = canvasMapper.selectById(job.getCanvasId());
            canvasName = canvas == null ? null : canvas.getName();
        }
        if (node != null && node.getData() != null) {
            try {
                nodeTitle = objectMapper.readTree(node.getData()).path("title").asText(null);
            } catch (Exception ignored) {
                // 节点数据解析失败就不展示节点名
            }
        }
        if (job.getRemote() != null && job.getRemote() == 1
                && job.getCanvasId() != null && job.getNodeKey() != null) {
            // 对方把素材上云后，本机画布节点的 url 会更新成云端地址；镜像行只在收到事件时
            // 写一次 remote_url、不会跟着变，所以这里以节点当前地址为准（能播就播）。
            if (node != null && node.getData() != null) {
                try {
                    String nodeUrl = objectMapper.readTree(node.getData()).path("url").asText("");
                    if (nodeUrl.startsWith("http://") || nodeUrl.startsWith("https://")) {
                        assetUrl = nodeUrl;
                    }
                } catch (Exception ignored) {
                    // 节点数据解析失败就沿用 remote_url
                }
            }
        }
        if (assetUrl == null && job.getResultAssetId() != null) {
            assetUrl = assetService.listByIds(job.getUserId(), List.of(job.getResultAssetId()))
                    .stream().findFirst().map(a -> a.url()).orElse(null);
        }
        return new JobDtos.JobView(job.getId(), job.getCapability(), job.getStatus(),
                job.getProgress() == null ? 0 : job.getProgress(), job.getPrompt(), job.getModelKey(),
                job.getChannelId(), job.getResultAssetId(), assetUrl, job.getResultText(),
                job.getErrorMessage(), job.getNodeKey(), job.getProjectId(), job.getCanvasId(),
                job.getCreatedAt(), job.getFinishedAt(),
                job.getRemote() != null && job.getRemote() == 1,
                job.getRemoteTaskId() != null && !job.getRemoteTaskId().isBlank(),
                projectName, canvasName, nodeTitle);
    }

    /** 套用技能时把技能指令放在任务描述之前，让模型先读方法再执行。 */
    private String promptWithSkill(Long userId, JobDtos.CreateJobRequest req) {
        String base = req.prompt() == null ? "" : req.prompt();
        if (req.skillId() == null) {
            return base;
        }
        String instruction = skillService.instruction(userId, req.skillId());
        return "【技能指令】\n" + instruction + "\n\n【本次任务】\n" + base;
    }

    /**
     * 提交流程第一步的收口：先按插件清单核对字段，归一后的参数再入库。
     * 非法参数在创建任务时就报错（不会留下一个注定失败的任务），执行时还会再核对一次。
     */
    private String writeParams(Long userId, ModelChannel channel, String modelKey, String capability,
                               JobDtos.CreateJobRequest req) {
        Map<String, Object> params = new java.util.LinkedHashMap<>();
        if (req.params() != null) {
            params.putAll(req.params());
        }
        if (req.referenceAssetIds() != null && !req.referenceAssetIds().isEmpty()) {
            params.put("referenceAssetIds", req.referenceAssetIds());
        }
        if (req.skillId() != null) {
            params.put("skillId", req.skillId());
        }
        ProviderDef def = null;
        String protocol = pluginResolver.resolve(userId, channel, modelKey);
        if (protocol != null) {
            def = pluginService.providerFor(userId, protocol);
        }
        PluginParamGuard.Report report = paramGuard.verify(def, modelKey, channel.getBaseUrl(), capability, params);
        if (!report.fixed().isEmpty() || !report.dropped().isEmpty()) {
            log.info("提交前字段核对 userId={} 模型={} {}", userId, modelKey, report.summary());
        }
        params = new java.util.LinkedHashMap<>(report.params());
        try {
            return objectMapper.writeValueAsString(params);
        } catch (Exception e) {
            throw BizException.badRequest("参数格式不合法");
        }
    }
}
