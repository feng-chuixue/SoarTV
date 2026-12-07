package com.soartv.asset;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.soartv.asset.entity.Asset;
import com.soartv.asset.mapper.AssetMapper;
import com.soartv.cloud.client.CloudSyncService;
import com.soartv.common.BizException;
import com.soartv.common.ErrorCode;
import com.soartv.common.PageResult;
import com.soartv.project.entity.Canvas;
import com.soartv.project.entity.CanvasNode;
import com.soartv.project.mapper.CanvasMapper;
import com.soartv.project.mapper.CanvasNodeMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.net.URI;
import java.util.Arrays;
import java.util.stream.Stream;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.concurrent.TimeUnit;

@Service
public class AssetService {

    private static final Logger log = LoggerFactory.getLogger(AssetService.class);

    private final AssetMapper assetMapper;
    private final FileStorageService storageService;
    private final CloudAssetPublisher cloudPublisher;
    /** 上云后回写画布节点，并按需把新快照推给云端（协同方重新拉图才能看到云端地址）。 */
    private final CanvasMapper canvasMapper;
    private final CanvasNodeMapper nodeMapper;
    private final ObjectProvider<CloudSyncService> cloudSyncProvider;
    /** 后台上云完成后把新地址推给正在看这张画布的人，本机与协作者一起换掉。 */
    private final com.soartv.collab.CanvasCollabHub collabHub;
    private final ObjectMapper objectMapper;
    private final String ffmpegPath;
    private final String ffprobePath;

    public AssetService(AssetMapper assetMapper, FileStorageService storageService,
                        CloudAssetPublisher cloudPublisher, CanvasMapper canvasMapper,
                        CanvasNodeMapper nodeMapper, ObjectProvider<CloudSyncService> cloudSyncProvider,
                        com.soartv.collab.CanvasCollabHub collabHub,
                        ObjectMapper objectMapper,
                        @Value("${app.ffmpeg.path:ffmpeg}") String ffmpegPath,
                        @Value("${app.ffmpeg.probe-path:ffprobe}") String ffprobePath) {
        this.assetMapper = assetMapper;
        this.storageService = storageService;
        this.cloudPublisher = cloudPublisher;
        this.canvasMapper = canvasMapper;
        this.nodeMapper = nodeMapper;
        this.cloudSyncProvider = cloudSyncProvider;
        this.collabHub = collabHub;
        this.objectMapper = objectMapper;
        this.ffmpegPath = resolveBundledTool(ffmpegPath, "ffmpeg");
        this.ffprobePath = resolveBundledTool(ffprobePath, "ffprobe");
    }

    /**
     * 配置的是命令名（默认 ffmpeg/ffprobe）时，优先用随包的 Resources/bin 下的静态版本：
     * 桌面端 jar 在 Contents/Resources/app/ 里，同级的 bin/ 就是随包二进制。
     * 找不到再退回 PATH 里的系统命令。
     */
    private static String resolveBundledTool(String configured, String name) {
        if (configured == null || configured.isBlank()) {
            configured = name;
        }
        if (Paths.get(configured).isAbsolute()) {
            return configured;
        }
        try {
            String classPath = System.getProperty("java.class.path", "");
            for (String entry : classPath.split(File.pathSeparator)) {
                Path jar = Paths.get(entry);
                if ("soartv-backend.jar".equals(String.valueOf(jar.getFileName()))) {
                    Path resources = jar.toAbsolutePath().getParent().getParent();
                    Path bundled = resources.resolve("bin").resolve(name);
                    if (Files.isExecutable(bundled)) {
                        return bundled.toString();
                    }
                }
            }
        } catch (Exception ignored) {
            // 探测失败就用 PATH 里的命令
        }
        return configured;
    }

    /**
     * 云素材发布：设置里启用了云存储就上传并返回公开 URL（协同方直接读云存储），
     * 未启用或超限返回本地 URL。本地副本始终保留。
     */
    private String publishOrLocal(Long userId, FileStorageService.StoredFile stored) {
        String remote = cloudPublisher.publish(userId, stored.path(), stored.mime(), stored.originalName());
        return remote != null ? remote : stored.url();
    }

    /**
     * 生成产物落盘后上云：协同桥接在线且云存储启用时返回云端地址，否则保持本地。
     *
     * <p>与 {@link #publishOrLocal} 的区别是失败不抛：视频已经生成好了，
     * 上传失败只该退回本地地址并记日志，不能让整个生成任务判失败。
     * 之后仍可在画布点「素材上云」补传。
     */
    public String publishGenerated(Long userId, FileStorageService.StoredFile stored) {
        try {
            String remote = cloudPublisher.publish(userId, stored.path(), stored.mime(), stored.originalName());
            return remote != null ? remote : stored.url();
        } catch (Exception e) {
            log.warn("生成产物上云失败，保留本地地址 {}: {}", stored.url(), e.getMessage());
            return stored.url();
        }
    }

    public AssetDtos.AssetView upload(Long userId, Long projectId, MultipartFile file) {
        // 公用资产库与画布素材完全隔离：
        // - 资产页上传（不带项目）→ 存 library/ 独立目录，来源 LIBRARY，只有它出现在资产库；
        // - 画布上传（带项目）→ 存画布素材目录，来源 CANVAS，不进资产库列表。
        boolean library = projectId == null;
        FileStorageService.StoredFile stored = library ? storageService.storeLibrary(file) : storageService.store(file);
        Asset asset = new Asset();
        asset.setUserId(userId);
        asset.setProjectId(projectId);
        asset.setType(typeOf(stored.mime()));
        asset.setName(stored.originalName());
        // 先返回本地地址：视频动辄几十上百 MB，同步等云端转传会让前端请求挂到超时。
        // 云端转传放后台，完成后回写资产与引用它的节点，再推一版快照。
        asset.setUrl(stored.url());
        asset.setMime(stored.mime());
        asset.setSizeBytes(stored.size());
        asset.setSource(library ? "LIBRARY" : "CANVAS");
        assetMapper.insert(asset);
        scheduleCloudPublish(userId, asset.getId());
        return toView(asset);
    }

    /**
     * 后台上云：本地已可用，转传完成后把资产地址换成云端地址，
     * 并把画布节点里写死的本地地址一起改掉（否则协作者拿到的还是本机路径）。
     */
    private void scheduleCloudPublish(Long userId, Long assetId) {
        CompletableFuture.runAsync(() -> {
            Asset current = assetMapper.selectById(assetId);
            if (current == null || !isLocalFileUrl(current.getUrl())) {
                return;
            }
            String oldUrl = current.getUrl();
            String remote;
            try {
                remote = publishAssetUrl(userId, oldUrl);
            } catch (Exception e) {
                log.warn("后台上云失败 assetId={}: {}", assetId, e.getMessage());
                return;
            }
            if (remote == null) {
                return;
            }
            current.setUrl(remote);
            assetMapper.updateById(current);
            int touched = rewriteNodesByUrl(oldUrl, remote);
            log.info("后台上云完成 assetId={} {} -> {}，回写节点 {} 个", assetId, oldUrl, remote, touched);
        });
    }

    /**
     * 启动时补一次地址纠正。
     *
     * <p>上传是「先本地返回、后台上云」，历史上存在上云完成时节点还没入库的窗口，
     * 那些节点会一直停在 /files/ 本地路径（协作者打开就是空图）。这里在启动后
     * 扫一遍带本地地址的节点，按 assetId 对齐到资产表里的云端地址。
     */
    @EventListener(ApplicationReadyEvent.class)
    public void reconcileLocalAssetUrlsOnBoot() {
        CompletableFuture.runAsync(() -> {
            try {
                List<CanvasNode> nodes = nodeMapper.selectList(new LambdaQueryWrapper<CanvasNode>()
                        .eq(CanvasNode::getDeleted, 0)
                        .like(CanvasNode::getData, "/files/"));
                int fixed = 0;
                for (CanvasNode node : nodes) {
                    if (reconcileNode(node)) {
                        fixed++;
                    }
                }
                if (fixed > 0) {
                    log.info("启动纠正本地素材地址：修正 {} 个节点", fixed);
                }
            } catch (Exception e) {
                log.warn("启动纠正本地素材地址失败: {}", e.getMessage());
            }
        });
    }

    /** 自动补传的失败计数：同一素材最多重试 5 次，避免坏文件无限重传。 */
    private final java.util.Map<Long, Integer> autoPublishAttempts = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.Set<Long> autoPublishInFlight = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * 定时把画布节点里还未上云的本地素材补传云存储。
     *
     * <p>覆盖「生成/上传时桥接不在线、上传失败」的漏网素材：每 5 分钟扫一次，
     * 成功后回写节点 URL 并广播/推快照；失败按素材计数，最多重试 5 次。
     */
    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 300_000L)
    public void sweepUnpublishedAssets() {
        CompletableFuture.runAsync(() -> {
            try {
                List<CanvasNode> nodes = nodeMapper.selectList(new LambdaQueryWrapper<CanvasNode>()
                        .eq(CanvasNode::getDeleted, 0)
                        .like(CanvasNode::getData, "/files/"));
                // 只处理协同项目（绑定了云端画布）的画布：本地项目不参与云端同步，
                // 素材只留在本地，不自动上云。
                java.util.Map<Long, Boolean> collabCanvas = new java.util.HashMap<>();
                java.util.Map<Long, String> byAsset = new java.util.LinkedHashMap<>();
                for (CanvasNode node : nodes) {
                    boolean collab = collabCanvas.computeIfAbsent(node.getCanvasId(), canvasId -> {
                        Canvas canvas = canvasMapper.selectById(canvasId);
                        return canvas != null && canvas.getCloudCanvasId() != null;
                    });
                    if (!collab) {
                        continue;
                    }
                    try {
                        JsonNode root = objectMapper.readTree(node.getData());
                        JsonNode assetNode = root.path("assetId");
                        JsonNode urlNode = root.path("url");
                        if (assetNode.canConvertToLong() && urlNode.isTextual()
                                && isLocalFileUrl(urlNode.asText())) {
                            byAsset.putIfAbsent(assetNode.asLong(), urlNode.asText());
                        }
                    } catch (Exception ignored) {
                        // 单条节点数据坏了不影响其他节点
                    }
                }
                for (java.util.Map.Entry<Long, String> entry : byAsset.entrySet()) {
                    long assetId = entry.getKey();
                    if (autoPublishAttempts.getOrDefault(assetId, 0) >= 5) {
                        continue;
                    }
                    if (!autoPublishInFlight.add(assetId)) {
                        continue;
                    }
                    try {
                        Asset asset = assetMapper.selectById(assetId);
                        if (asset == null || !isLocalFileUrl(asset.getUrl())) {
                            continue;
                        }
                        String oldUrl = asset.getUrl();
                        String remote = publishAssetUrl(asset.getUserId(), oldUrl);
                        if (remote == null) {
                            continue;
                        }
                        asset.setUrl(remote);
                        assetMapper.updateById(asset);
                        int touched = rewriteNodesByUrl(oldUrl, remote);
                        autoPublishAttempts.remove(assetId);
                        log.info("自动补传素材成功 assetId={}，回写节点 {} 个", assetId, touched);
                    } catch (Exception ex) {
                        int attempts = autoPublishAttempts.merge(assetId, 1, Integer::sum);
                        log.warn("自动补传素材失败 assetId={} 第{}次: {}", assetId, attempts, ex.getMessage());
                    } finally {
                        autoPublishInFlight.remove(assetId);
                    }
                }
            } catch (Exception ex) {
                log.warn("自动补传扫描失败: {}", ex.getMessage());
            }
        });
    }

    /** 单个节点：data.url 是本地地址、assetId 指向的资产已是云端地址时替换。 */
    private boolean reconcileNode(CanvasNode node) {
        String raw = node.getData();
        if (raw == null || !raw.contains("/files/") && !raw.contains("/uploads/")) {
            return false;
        }
        try {
            JsonNode root = objectMapper.readTree(raw);
            if (!root.isObject()) {
                return false;
            }
            ObjectNode data = (ObjectNode) root;
            JsonNode urlNode = data.get("url");
            JsonNode assetNode = data.get("assetId");
            if (urlNode == null || !urlNode.isTextual() || !isLocalFileUrl(urlNode.asText())
                    || assetNode == null || !assetNode.canConvertToLong()) {
                return false;
            }
            Asset asset = assetMapper.selectById(assetNode.asLong());
            if (asset == null || asset.getUrl() == null) {
                return false;
            }
            String cloud = asset.getUrl();
            if (!cloud.startsWith("http://") && !cloud.startsWith("https://")) {
                return false;
            }
            data.put("url", cloud);
            node.setData(objectMapper.writeValueAsString(data));
            nodeMapper.updateById(node);
            Map<String, Object> patch = new LinkedHashMap<>();
            patch.put("url", cloud);
            try {
                collabHub.publishNodeState(node.getCanvasId(), node.getNodeKey(), null, null, patch, null);
            } catch (Exception ignored) {
                // 没人在线就不用管
            }
            CloudSyncService sync = cloudSyncProvider.getIfAvailable();
            if (sync != null) {
                sync.pushImmediately(node.getCanvasId());
            }
            return true;
        } catch (Exception e) {
            log.debug("纠正节点地址失败 {}: {}", node.getNodeKey(), e.getMessage());
            return false;
        }
    }

    /** 把引用某个本地地址的节点改成云端地址，并按画布推一版快照。 */
    private int rewriteNodesByUrl(String oldUrl, String newUrl) {
        List<CanvasNode> nodes = nodeMapper.selectList(new LambdaQueryWrapper<CanvasNode>()
                .eq(CanvasNode::getDeleted, 0)
                .like(CanvasNode::getData, oldUrl));
        java.util.Set<Long> canvasIds = new java.util.LinkedHashSet<>();
        for (CanvasNode node : nodes) {
            String data = node.getData();
            if (data == null || !data.contains(oldUrl)) {
                continue;
            }
            node.setData(data.replace(oldUrl, newUrl));
            nodeMapper.updateById(node);
            canvasIds.add(node.getCanvasId());
            // 正在看这张画布的人立刻换地址：否则本机仍指向本地文件，
            // 协作者那边停在一个自己机器上打不开的路径
            Map<String, Object> patch = new LinkedHashMap<>();
            patch.put("url", newUrl);
            try {
                collabHub.publishNodeState(node.getCanvasId(), node.getNodeKey(), null, null, patch, null);
            } catch (Exception e) {
                log.debug("后台上云广播节点失败 {}: {}", node.getNodeKey(), e.getMessage());
            }
        }
        CloudSyncService sync = cloudSyncProvider.getIfAvailable();
        if (sync != null) {
            for (Long canvasId : canvasIds) {
                sync.pushImmediately(canvasId);
            }
        }
        return canvasIds.size();
    }

    /**
     * 把画布上已有的素材收进资产库。资产是跨项目的公用库，收起时不带 projectId。
     * 本地存储的文件直接引用，不复制；外部链接则先落盘，避免资产库依赖别人的 URL。
     */
    public AssetDtos.AssetView importFromUrl(Long userId, String url, String name) {
        if (url == null || url.isBlank()) {
            throw BizException.badRequest("请选择要入库的素材");
        }
        String trimmed = url.trim();
        Asset exists = assetMapper.selectOne(new LambdaQueryWrapper<Asset>()
                .eq(Asset::getUserId, userId).eq(Asset::getUrl, trimmed).last("limit 1"));
        if (exists != null) {
            return toView(exists);
        }

        String mime;
        long size;
        String fileName = (name == null || name.isBlank()) ? null : name.trim();

        String localPrefix = trimmed.startsWith("/files/") ? "/files/"
                : trimmed.startsWith("/uploads/") ? "/uploads/" : null;
        Path localPath = null;
        FileStorageService.StoredFile downloaded = null;
        if (localPrefix != null) {
            Path path = storageService.root().resolve(trimmed.substring(localPrefix.length())).normalize();
            if (!path.startsWith(storageService.root()) || !Files.isRegularFile(path)) {
                throw BizException.notFound("素材文件");
            }
            try {
                size = Files.size(path);
            } catch (IOException e) {
                throw BizException.badRequest("无法读取素材文件");
            }
            mime = guessMime(path.getFileName().toString());
            localPath = path;
            if (fileName == null) {
                fileName = path.getFileName().toString();
            }
        } else if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            FileStorageService.StoredFile stored = storageService.download(trimmed, fileName == null ? "asset" : fileName);
            downloaded = stored;
            mime = stored.mime();
            size = stored.size();
            if (fileName == null) {
                fileName = stored.originalName();
            }
        } else {
            throw BizException.badRequest("只支持本机素材或 http(s) 链接");
        }

        // 文件隔离：收进资产库时把文件复制到 library/ 目录，画布素材保持原目录不动。
        Path sourcePath = localPath != null ? localPath : (downloaded != null ? downloaded.path() : null);
        FileStorageService.StoredFile libraryFile = null;
        if (sourcePath != null) {
            libraryFile = storageService.copyToLibrary(sourcePath, fileName);
            if (downloaded != null) {
                try {
                    Files.deleteIfExists(downloaded.path());
                } catch (IOException ignored) {
                    // 临时文件清理失败不影响入库
                }
            }
        }
        // 库素材也发布到云存储（library/ 前缀），与画布素材的对象前缀彻底分开
        String finalUrl;
        if (libraryFile != null) {
            String remote = cloudPublisher.publish(userId, libraryFile.path(), libraryFile.mime(),
                    libraryFile.originalName(), "library/");
            finalUrl = remote != null ? remote : libraryFile.url();
        } else {
            finalUrl = trimmed;
        }

        Asset asset = new Asset();
        asset.setUserId(userId);
        asset.setType(typeOf(mime));
        asset.setName(fileName);
        asset.setUrl(finalUrl);
        asset.setMime(mime);
        asset.setSizeBytes(size);
        asset.setSource("LIBRARY");
        assetMapper.insert(asset);
        log.info("素材入库 assetId={} url={}", asset.getId(), finalUrl);
        return toView(asset);
    }

    /**
     * 从视频提取音轨（音视频分离）：ffprobe 先探测音轨，ffmpeg 转成 mp3 落盘入库。
     * 很多 AI 生成的视频本身没有音轨，这种情况给出明确提示而不是产出空文件。
     */
    public AssetDtos.AssetView extractAudio(Long userId, Long projectId, String url, String name) {
        if (url == null || url.isBlank()) {
            throw BizException.badRequest("请选择要提取音频的视频节点");
        }
        String trimmed = url.trim();
        VideoSource videoSource = resolveVideoSource(trimmed);
        Path video = videoSource.path();

        if (!hasAudioStream(video)) {
            throw BizException.badRequest("这个视频没有音轨，无法提取音频");
        }

        Path tmp = null;
        try {
            tmp = Files.createTempFile("soartv-audio-", ".mp3");
            ProcessBuilder pb = new ProcessBuilder(ffmpegPath, "-y", "-v", "error", "-i",
                    video.toString(), "-vn", "-map", "0:a:0", "-c:a", "libmp3lame",
                    "-q:a", "4", tmp.toString());
            pb.redirectErrorStream(true);
            int code = runProcess(pb);
            if (code != 0 || !Files.isRegularFile(tmp) || Files.size(tmp) == 0) {
                throw BizException.badRequest("提取音频失败，请确认视频包含可用音轨");
            }
            byte[] data = Files.readAllBytes(tmp);
            String baseName = (name == null || name.isBlank()) ? "提取的音频" : name.trim();
            String audioName = baseName.endsWith(".mp3") ? baseName : baseName + ".mp3";
            FileStorageService.StoredFile stored = storageService.writeBytes(data, "mp3", "audio/mpeg", audioName);
            Asset asset = createGenerated(userId, projectId, "AUDIO", audioName,
                    publishOrLocal(userId, stored), "audio/mpeg", stored.size());
            log.info("提取音频 assetId={} url={} 来源={}", asset.getId(), stored.url(), trimmed);
            return toView(asset);
        } catch (IOException e) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "提取音频时读写文件失败: " + e.getMessage());
        } finally {
            if (tmp != null) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                    // 临时文件清理失败不影响主流程
                }
            }
            cleanupVideoSource(videoSource);
        }
    }

    /**
     * 视频关键帧截取：按 FIRST/CURRENT/LAST 定位时间点，用 ffmpeg 抓一帧存成图片资产。
     * CURRENT 若前端带了 time（播放器当前秒数）则按该时间抓帧，否则回退到首帧。
     */
    public AssetDtos.AssetView extractFrame(Long userId, Long projectId, String url, String name,
                                            String mode, Double time) {
        if (url == null || url.isBlank()) {
            throw BizException.badRequest("请选择要截取关键帧的视频节点");
        }
        VideoSource videoSource = resolveVideoSource(url.trim());
        Path video = videoSource.path();
        String normalizedMode = mode == null || mode.isBlank() ? "CURRENT" : mode.trim().toUpperCase(Locale.ROOT);
        double seconds;
        if ("FIRST".equals(normalizedMode)) {
            seconds = 0;
        } else if ("LAST".equals(normalizedMode)) {
            seconds = Math.max(0, probeDuration(video) - 0.08);
        } else {
            // 播放到片尾再截「当前帧」时，时间可能正好等于/超过时长，
            // 直接 -ss 到末尾会取不到帧；这里留 0.08 秒余量。
            double duration = probeDuration(video);
            double limit = Math.max(0, duration - 0.08);
            seconds = time != null && Double.isFinite(time) ? Math.min(Math.max(0, time), limit) : 0;
        }

        Path tmp = null;
        try {
            tmp = Files.createTempFile("soartv-frame-", ".jpg");
            // 尾帧要取「真正的最后一帧」：从结尾前 0.1 秒解码，剩下基本就最后一两帧；
            // -sseof -1 取到的是结尾前一秒，画面不是片尾。
            String lastSeek = "LAST".equals(normalizedMode) ? "-0.1" : null;
            ProcessBuilder pb = lastSeek != null
                    ? new ProcessBuilder(ffmpegPath, "-y", "-v", "error",
                            "-sseof", lastSeek, "-i", video.toString(),
                            "-frames:v", "1", "-q:v", "2", tmp.toString())
                    : new ProcessBuilder(ffmpegPath, "-y", "-v", "error",
                            "-ss", String.format(Locale.ROOT, "%.3f", seconds), "-i", video.toString(),
                            "-frames:v", "1", "-q:v", "2", tmp.toString());
            pb.redirectErrorStream(true);
            int code = runProcess(pb);
            boolean failed = code != 0 || !Files.isRegularFile(tmp) || Files.size(tmp) == 0;
            // 取不到帧就逐步放宽 seek（短视频、特殊封装、结尾关键帧稀疏都会遇到）：
            // 尾帧 -0.1 → -0.5 → -1，普通当前帧 → 结尾前 1 秒兜底。
            for (String fallback : "LAST".equals(normalizedMode) ? List.of("-0.5", "-1") : List.of("-1")) {
                if (!failed) {
                    break;
                }
                ProcessBuilder retry = new ProcessBuilder(ffmpegPath, "-y", "-v", "error",
                        "-sseof", fallback, "-i", video.toString(),
                        "-frames:v", "1", "-q:v", "2", tmp.toString());
                retry.redirectErrorStream(true);
                code = runProcess(retry);
                failed = code != 0 || !Files.isRegularFile(tmp) || Files.size(tmp) == 0;
            }
            if (code != 0 || !Files.isRegularFile(tmp) || Files.size(tmp) == 0) {
                throw BizException.badRequest("截取关键帧失败，请确认视频文件可用");
            }
            byte[] data = Files.readAllBytes(tmp);
            String baseName = (name == null || name.isBlank()) ? "关键帧" : name.trim();
            String frameName = baseName.endsWith(".jpg") ? baseName : baseName + ".jpg";
            FileStorageService.StoredFile stored = storageService.writeBytes(data, "jpg", "image/jpeg", frameName);
            Asset asset = createGenerated(userId, projectId, "IMAGE", frameName,
                    publishOrLocal(userId, stored), "image/jpeg", stored.size());
            log.info("截取关键帧 assetId={} url={} mode={} time={} 来源={}",
                    asset.getId(), stored.url(), normalizedMode, seconds, url.trim());
            return toView(asset);
        } catch (IOException e) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "截取关键帧时读写文件失败: " + e.getMessage());
        } finally {
            if (tmp != null) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                    // 临时文件清理失败不影响主流程
                }
            }
            cleanupVideoSource(videoSource);
        }
    }

    /**
     * 音视频截取：按 [start, end) 秒区间用 ffmpeg 裁剪，输出与原文件同类型的资产。
     * 视频保留原编码封装为 mp4；音频统一转 mp3。区间非法或超出时长直接报可读错误。
     */
    public AssetDtos.AssetView trim(Long userId, Long projectId, String url, String name,
                                    String type, Double start, Double end) {
        if (url == null || url.isBlank()) {
            throw BizException.badRequest("请选择要截取的音视频节点");
        }
        String trimmed = url.trim();
        VideoSource trimSource = resolveVideoSource(trimmed);
        Path source = trimSource.path();
        double from = start != null && Double.isFinite(start) ? Math.max(0, start) : 0;
        double to = end != null && Double.isFinite(end) ? end : 0;
        if (to <= from) {
            throw BizException.badRequest("截取结束时间必须大于开始时间");
        }
        double duration = probeDuration(source);
        if (duration > 0 && to > duration + 0.05) {
            throw BizException.badRequest(String.format(Locale.ROOT,
                    "截取区间超出素材时长（素材约 %.1f 秒）", duration));
        }
        boolean audio = "AUDIO".equalsIgnoreCase(type == null ? "" : type.trim())
                || isAudioMime(source);

        Path tmp = null;
        try {
            String ext = audio ? "mp3" : "mp4";
            tmp = Files.createTempFile("soartv-trim-", "." + ext);
            java.util.List<String> cmd = new java.util.ArrayList<>();
            cmd.add(ffmpegPath);
            cmd.addAll(java.util.List.of("-y", "-v", "error",
                    "-ss", String.format(Locale.ROOT, "%.3f", from),
                    "-to", String.format(Locale.ROOT, "%.3f", to),
                    "-i", source.toString()));
            if (audio) {
                cmd.addAll(java.util.List.of("-vn", "-c:a", "libmp3lame", "-q:a", "4"));
            } else {
                cmd.addAll(java.util.List.of("-c:v", "libx264", "-preset", "veryfast", "-crf", "23",
                        "-c:a", "aac", "-b:a", "128k", "-movflags", "+faststart"));
            }
            cmd.add(tmp.toString());
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            int code = runProcess(pb);
            if (code != 0 || !Files.isRegularFile(tmp) || Files.size(tmp) == 0) {
                throw BizException.badRequest("截取失败，请确认素材包含可用音视频轨");
            }
            byte[] data = Files.readAllBytes(tmp);
            String baseName = (name == null || name.isBlank()) ? (audio ? "截取的音频" : "截取的视频") : name.trim();
            String outName = baseName.toLowerCase(Locale.ROOT).endsWith("." + ext) ? baseName : baseName + "." + ext;
            String mime = audio ? "audio/mpeg" : "video/mp4";
            FileStorageService.StoredFile stored = storageService.writeBytes(data, ext, mime, outName);
            String finalUrl = publishOrLocal(userId, stored);
            Asset asset = createGenerated(userId, projectId, audio ? "AUDIO" : "VIDEO",
                    outName, finalUrl, mime, stored.size());
            log.info("截取{} assetId={} url={} 区间=[{}, {}] 来源={}",
                    audio ? "音频" : "视频", asset.getId(), finalUrl, from, to, trimmed);
            return toView(asset);
        } catch (IOException e) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "截取时读写文件失败: " + e.getMessage());
        } finally {
            if (tmp != null) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                    // 临时文件清理失败不影响主流程
                }
            }
        }
    }

    /** 按扩展名/魔数粗略判断是否为纯音频文件。 */
    private boolean isAudioMime(Path file) {
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.endsWith(".mp3") || name.endsWith(".wav") || name.endsWith(".aac")
                || name.endsWith(".m4a") || name.endsWith(".flac") || name.endsWith(".ogg");
    }

    /** 用 ffprobe 读视频时长（秒），用于 LAST 关键帧定位。 */
    private double probeDuration(Path video) {
        try {
            ProcessBuilder pb = new ProcessBuilder(ffprobePath, "-v", "error",
                    "-show_entries", "format=duration", "-of",
                    "default=noprint_wrappers=1:nokey=1", video.toString());
            pb.redirectErrorStream(true);
            Process process = pb.start();
            String output;
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                output = reader.lines().reduce("", String::concat).trim();
            }
            if (!process.waitFor(30, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw BizException.badRequest("探测视频时长超时");
            }
            try {
                double duration = Double.parseDouble(output);
                return Double.isFinite(duration) && duration > 0 ? duration : 0;
            } catch (NumberFormatException e) {
                throw BizException.badRequest("无法读取视频时长，请确认视频文件可用");
            }
        } catch (IOException e) {
            throw new BizException(ErrorCode.INTERNAL_ERROR,
                    "无法执行 ffprobe，请确认已安装 ffmpeg 工具: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw BizException.badRequest("探测视频时长被中断");
        }
    }

    /** 处理入口的视频来源：本机文件直接用，云端地址先下载到临时文件（处理完删除）。 */
    private record VideoSource(Path path, boolean temp) {
    }

    private VideoSource resolveVideoSource(String url) {
        String trimmed = url.trim();
        if (trimmed.startsWith("/files/") || trimmed.startsWith("/uploads/")) {
            return new VideoSource(resolveLocalVideo(trimmed), false);
        }
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            // 上云后本地副本仍保留：http 地址不代表本地没有，先按路径找本地副本，找到就不下载
            Path local = findLocalCopyOfRemote(trimmed);
            if (local != null) {
                return new VideoSource(local, false);
            }
            return new VideoSource(storageService.downloadToTemp(trimmed), true);
        }
        throw BizException.badRequest("只支持本机素材或 http(s) 视频地址");
    }

    /** 云端 URL 对应的本地副本地址（/files/...），没有就返回 null。 */
    public String findLocalCopyUrl(String url) {
        Path local = findLocalCopyOfRemote(url);
        if (local == null) {
            return null;
        }
        try {
            Path relative = storageService.root().relativize(local);
            return "/files/" + relative.toString().replace('\\', '/');
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 云端 URL 对应的本地副本。
     *
     * <p>上云时上传的就是素材目录里的相对路径（例如 2026/11/x.mp4），云端 URL 的 path
     * 只是多了一段存储前缀（soartv/）。所以按「path 的后缀段」在素材目录里找：
     * 先按完整相对路径，再逐段去掉前缀，最后才按文件名兜底。
     */
    private Path findLocalCopyOfRemote(String url) {
        Path root = storageService.root();
        try {
            String path = URI.create(url).getPath();
            if (path == null || path.isBlank()) {
                return null;
            }
            String rel = path.startsWith("/") ? path.substring(1) : path;
            Path direct = root.resolve(rel).normalize();
            if (direct.startsWith(root) && Files.isRegularFile(direct)) {
                return direct;
            }
            String[] parts = rel.split("/");
            for (int i = 1; i < parts.length; i++) {
                String suffix = String.join("/", Arrays.copyOfRange(parts, i, parts.length));
                Path candidate = root.resolve(suffix).normalize();
                if (candidate.startsWith(root) && Files.isRegularFile(candidate)) {
                    return candidate;
                }
            }
            // 兜底：按文件名在素材目录里找（跳过缩略图/回收站）
            String name = parts[parts.length - 1];
            if (name.isBlank()) {
                return null;
            }
            try (Stream<Path> walk = Files.walk(root, 6)) {
                return walk.filter(Files::isRegularFile)
                        .filter(p -> p.getFileName().toString().equals(name))
                        .filter(p -> !p.toString().contains(".thumbs") && !p.toString().contains(".trash"))
                        .findFirst()
                        .orElse(null);
            }
        } catch (Exception ignored) {
            return null;
        }
    }

    private static void cleanupVideoSource(VideoSource source) {
        if (source.temp()) {
            try {
                Files.deleteIfExists(source.path());
            } catch (IOException ignored) {
                // 临时文件清理失败不影响主流程
            }
        }
    }

    /** 只接受本机 /files/ 或 /uploads/ 下的视频文件，避免路径穿越与任意文件读取。 */
    private Path resolveLocalVideo(String url) {
        String localPrefix = url.startsWith("/files/") ? "/files/"
                : url.startsWith("/uploads/") ? "/uploads/" : null;
        if (localPrefix == null) {
            throw BizException.badRequest("只有已存入本机的视频才能进行处理");
        }
        Path path = storageService.root().resolve(url.substring(localPrefix.length())).normalize();
        if (!path.startsWith(storageService.root()) || !Files.isRegularFile(path)) {
            throw BizException.notFound("视频文件");
        }
        return path;
    }

    private boolean hasAudioStream(Path video) {
        try {
            ProcessBuilder pb = new ProcessBuilder(ffprobePath, "-v", "error", "-select_streams", "a",
                    "-show_entries", "stream=index", "-of", "csv=p=0", video.toString());
            pb.redirectErrorStream(true);
            Process process = pb.start();
            String output;
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                output = reader.lines().reduce("", String::concat).trim();
            }
            if (!process.waitFor(30, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw BizException.badRequest("探测视频音轨超时");
            }
            return !output.isEmpty();
        } catch (IOException e) {
            throw new BizException(ErrorCode.INTERNAL_ERROR,
                    "无法执行 ffprobe，请确认已安装 ffmpeg 工具: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw BizException.badRequest("探测视频音轨被中断");
        }
    }

    private int runProcess(ProcessBuilder pb) {
        try {
            Process process = pb.start();
            // 消费输出，避免缓冲区写满导致进程阻塞
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                while (reader.readLine() != null) {
                    // 仅丢弃 ffmpeg 日志
                }
            }
            if (!process.waitFor(3, TimeUnit.MINUTES)) {
                process.destroyForcibly();
                throw BizException.badRequest("视频处理超时");
            }
            return process.exitValue();
        } catch (IOException e) {
            throw new BizException(ErrorCode.INTERNAL_ERROR,
                    "无法执行 ffmpeg，请确认已安装 ffmpeg 工具: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw BizException.badRequest("视频处理被中断");
        }
    }

    private String guessMime(String fileName) {
        String lower = fileName.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".png")) {
            return "image/png";
        }
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) {
            return "image/jpeg";
        }
        if (lower.endsWith(".webp")) {
            return "image/webp";
        }
        if (lower.endsWith(".gif")) {
            return "image/gif";
        }
        if (lower.endsWith(".mp4")) {
            return "video/mp4";
        }
        if (lower.endsWith(".webm")) {
            return "video/webm";
        }
        if (lower.endsWith(".mov")) {
            return "video/quicktime";
        }
        if (lower.endsWith(".mp3")) {
            return "audio/mpeg";
        }
        if (lower.endsWith(".wav")) {
            return "audio/wav";
        }
        if (lower.endsWith(".m4a") || lower.endsWith(".aac")) {
            return "audio/aac";
        }
        return "application/octet-stream";
    }

    public Asset createGenerated(Long userId, Long projectId, String type, String name, String localUrl,
                                 String mime, long size) {
        Asset asset = new Asset();
        asset.setUserId(userId);
        asset.setProjectId(projectId);
        asset.setType(type);
        asset.setName(name);
        asset.setUrl(localUrl);
        asset.setMime(mime);
        asset.setSizeBytes(size);
        asset.setSource("GENERATED");
        assetMapper.insert(asset);
        return asset;
    }

    /**
     * 生成产物上传云存储后，把资产地址换成公网地址。
     *
     * <p>生成流程是「先入库、再上云」：入库用本地地址，保证进程被杀时任务也能凭 resultAssetId
     * 恢复；上云成功后再回来改这一行。节点回填（syncNode）读到的是这里的最终地址。
     */
    public void updateAssetUrl(Long assetId, String url) {
        if (assetId == null || url == null || url.isBlank()) {
            return;
        }
        Asset asset = assetMapper.selectById(assetId);
        if (asset == null || url.equals(asset.getUrl())) {
            return;
        }
        asset.setUrl(url);
        assetMapper.updateById(asset);
    }

    public PageResult<AssetDtos.AssetView> list(Long userId, String type, Long projectId, long page, long size) {
        // 公用资产库只显示「资产页上传 / 存素材」进来的库素材（source=LIBRARY），
        // 生成产物、画布上传的素材完全不进这里，与画布数据和文件隔离。
        LambdaQueryWrapper<Asset> query = new LambdaQueryWrapper<Asset>()
                .eq(Asset::getUserId, userId)
                .eq(Asset::getSource, "LIBRARY")
                .orderByDesc(Asset::getCreatedAt);
        if (type != null && !type.isBlank()) {
            query.eq(Asset::getType, type.toUpperCase());
        }
        if (projectId != null) {
            // 「存素材」收进的是跨项目公用库（project_id 为空），项目视图要把它们一起带上，
            // 否则画布2 里根本 @ 不到画布1 存过的素材。
            query.apply("(project_id = {0} OR project_id IS NULL)", projectId);
        }
        Page<Asset> result = assetMapper.selectPage(new Page<>(page, Math.min(size, 500)), query);
        return PageResult.of(result, this::toView);
    }

    /**
     * 协作项目里的素材：不按上传者过滤，成员都能看到同一个项目下别人传的文件。
     * 调用方必须先做项目成员校验（Controller 里已做）。
     */
    public PageResult<AssetDtos.AssetView> listInProject(Long userId, Long projectId, String type, long page, long size) {
        LambdaQueryWrapper<Asset> query = new LambdaQueryWrapper<Asset>()
                .apply("(project_id = {0} OR (project_id IS NULL AND user_id = {1}))", projectId, userId)
                .orderByDesc(Asset::getCreatedAt);
        if (type != null && !type.isBlank()) {
            query.eq(Asset::getType, type.toUpperCase());
        }
        Page<Asset> result = assetMapper.selectPage(new Page<>(page, Math.min(size, 500)), query);
        return PageResult.of(result, this::toView);
    }

    public List<AssetDtos.AssetView> listByIds(Long userId, List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        return assetMapper.selectList(new LambdaQueryWrapper<Asset>()
                        .eq(Asset::getUserId, userId).in(Asset::getId, ids))
                .stream().map(this::toView).toList();
    }

    /**
     * 清空公用资产库：只删资产登记记录，**不删画布节点、不删文件**。
     * 画布节点里的 url 仍然可用，只是「已入库」关联和资产页列表会清空。
     */
    public int clearAll(Long userId) {
        Long count = assetMapper.selectCount(new LambdaQueryWrapper<Asset>().eq(Asset::getUserId, userId));
        assetMapper.delete(new LambdaQueryWrapper<Asset>().eq(Asset::getUserId, userId));
        log.info("清空公用资产库 userId={} 删除 {} 条记录（画布节点与文件保留）", userId, count);
        return count == null ? 0 : count.intValue();
    }

    public void delete(Long userId, Long id) {
        Asset asset = assetMapper.selectById(id);
        if (asset == null) {
            throw BizException.notFound("素材");
        }
        if (!asset.getUserId().equals(userId)) {
            throw new BizException(ErrorCode.FORBIDDEN, "无权删除该素材");
        }
        assetMapper.deleteById(id);
    }

    /**
     * 手动把单个素材上云（设置里配好七牛后，协同前想先传、或某个素材对端拉不到时用）。
     * 只处理本地 /files/ 素材；已在云端或外部链接的直接返回。返回更新后的视图。
     */
    public AssetDtos.AssetView publishToCloud(Long userId, Long id) {
        Asset asset = assetMapper.selectById(id);
        if (asset == null) {
            throw BizException.notFound("素材");
        }
        if (!asset.getUserId().equals(userId)) {
            throw new BizException(ErrorCode.FORBIDDEN, "无权操作该素材");
        }
        String oldUrl = asset.getUrl();
        String remote = publishAssetUrl(userId, oldUrl);
        if (remote != null) {
            asset.setUrl(remote);
        }
        if (asset.getThumbUrl() != null && !asset.getThumbUrl().isBlank()) {
            String thumb = publishAssetUrl(userId, asset.getThumbUrl());
            if (thumb != null) {
                asset.setThumbUrl(thumb);
            }
        }
        assetMapper.updateById(asset);
        // 上云后把引用它的画布节点一起换成云端地址（并广播/推快照），
        // 否则协作者手里仍是 /files 本机路径，播放还是失败。
        if (remote != null && isLocalFileUrl(oldUrl)) {
            rewriteNodesByUrl(oldUrl, remote);
        }
        return toView(asset);
    }

    /**
     * 素材库里是否已经登记过这个公网地址（云端对齐前先去重，避免重复下载）。
     */
    public boolean hasCloudAsset(Long userId, String url) {
        if (url == null || url.isBlank()) {
            return false;
        }
        Long count = assetMapper.selectCount(new LambdaQueryWrapper<Asset>()
                .eq(Asset::getUserId, userId)
                .eq(Asset::getUrl, url));
        return count != null && count > 0;
    }

    /**
     * 云端对齐用：把云端画布引用的素材下载一份到本地素材库（已有则直接返回）。
     *
     * <p>协作者本机没有这份文件时，播放没问题，但音视频分离、截帧、裁剪这类本地处理
     * 拿不到源文件。对齐完成后由后台线程逐条补下载，失败只记日志不打断对齐。
     */
    public Long ensureCloudAsset(Long userId, String url, String name) {
        if (url == null || !(url.startsWith("http://") || url.startsWith("https://"))) {
            return null;
        }
        Asset exists = assetMapper.selectOne(new LambdaQueryWrapper<Asset>()
                .eq(Asset::getUserId, userId).eq(Asset::getUrl, url).last("limit 1"));
        if (exists != null) {
            return exists.getId();
        }
        try {
            FileStorageService.StoredFile stored = storageService.download(url,
                    name == null || name.isBlank() ? "asset" : name);
            Asset asset = new Asset();
            asset.setUserId(userId);
            asset.setType(typeOf(stored.mime()));
            asset.setName(name == null || name.isBlank() ? stored.originalName() : name);
            // 记录云端地址（与画布节点一致）：下次对齐 hasCloudAsset 直接命中，不会重复下载。
            // 本地副本按素材目录的路径后缀能被 findLocalCopyOfRemote 找到，音视频处理不用再下载。
            asset.setUrl(url);
            asset.setMime(stored.mime());
            asset.setSizeBytes(stored.size());
            asset.setSource("CANVAS");
            assetMapper.insert(asset);
            log.info("云端素材已补下载 assetId={} {} → {}", asset.getId(), url, stored.url());
            return asset.getId();
        } catch (Exception e) {
            log.warn("云端素材下载入库失败 url={}: {}", url, e.getMessage());
            return null;
        }
    }

    /**
     * 批量上云：自己名下（可按项目过滤）仍是本地 /files/ URL 的素材全部转传七牛。
     * 单个失败不中断，结果里给出成功/失败/跳过计数与失败明细。
     *
     * <p>素材表之外还要把画布节点里写死的本地地址一起换成云端地址：节点 data 里存的是
     * 上传当时的 URL，只改素材表的话，协作者拿到的画布仍然指向本机的 /files（对端 404）。
     */
    public Map<String, Object> publishAllToCloud(Long userId, Long projectId) {
        // 画布上的素材很多是从「存素材」进的公用资产库（projectId 为空）。
        // 只按项目过滤资产会把它们漏掉——节点里引用的仍是本机 /files，协作者照样看不到。
        Set<String> referencedLocalUrls = projectId == null ? Set.of() : collectReferencedLocalUrls(projectId);
        LambdaQueryWrapper<Asset> query = new LambdaQueryWrapper<Asset>()
                .eq(Asset::getUserId, userId)
                .orderByDesc(Asset::getCreatedAt);
        if (projectId != null) {
            if (referencedLocalUrls.isEmpty()) {
                query.eq(Asset::getProjectId, projectId);
            } else {
                // 项目内素材 或 被本项目画布引用的公用素材。
                // 必须用 or(Consumer)：先 .or() 再 .and(Consumer) 会被 MP 拼成 AND，
                // 把 project_id = ? 和 project_id IS NULL 收成互斥条件，结果一条都查不到。
                query.and(w -> w.eq(Asset::getProjectId, projectId)
                        .or(x -> x.isNull(Asset::getProjectId).in(Asset::getUrl, referencedLocalUrls)));
            }
        }
        List<Asset> assets = assetMapper.selectList(query);
        int published = 0;
        int failed = 0;
        int skipped = 0;
        List<String> errors = new java.util.ArrayList<>();
        // 旧本地地址 → 云端地址；按替换顺序保存，画布节点里命中的全部改写
        Map<String, String> rewrites = new LinkedHashMap<>();
        Set<Long> projectIds = new LinkedHashSet<>();
        for (Asset asset : assets) {
            if (asset.getProjectId() != null) {
                projectIds.add(asset.getProjectId());
            }
            if (!isLocalFileUrl(asset.getUrl())) {
                skipped++;
                continue;
            }
            try {
                String oldUrl = asset.getUrl();
                String remote = publishAssetUrl(userId, oldUrl);
                if (remote == null) {
                    skipped++;   // 云存储未启用 / 超限等，保持本地
                    continue;
                }
                asset.setUrl(remote);
                rewrites.put(oldUrl, remote);
                if (asset.getThumbUrl() != null && isLocalFileUrl(asset.getThumbUrl())) {
                    String oldThumb = asset.getThumbUrl();
                    String thumb = publishAssetUrl(userId, oldThumb);
                    if (thumb != null) {
                        asset.setThumbUrl(thumb);
                        rewrites.put(oldThumb, thumb);
                    }
                }
                assetMapper.updateById(asset);
                published++;
            } catch (Exception e) {
                failed++;
                errors.add(asset.getName() + "：" + e.getMessage());
            }
        }
        // 节点里引用的本地素材不一定都有资产记录：一个节点的多版本历史、参考图、
        // 缩略图都可能直接指向文件（或旧资产被删了）。只按资产表传会让「节点里有多个素材」
        // 时漏掉一部分，云端快照里仍留着 /files 地址。这里把节点里出现的本地地址补齐。
        java.util.Set<String> attempted = new java.util.HashSet<>(rewrites.keySet());
        for (String localUrl : referencedLocalUrls) {
            if (!attempted.add(localUrl)) {
                continue;
            }
            try {
                String remote = publishAssetUrl(userId, localUrl);
                if (remote == null) {
                    skipped++;
                    continue;
                }
                rewrites.put(localUrl, remote);
                published++;
            } catch (Exception e) {
                failed++;
                errors.add(localUrl + "：" + e.getMessage());
            }
        }
        int nodesUpdated = rewriteCanvasNodes(projectId == null ? projectIds : Set.of(projectId), rewrites);
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("published", published);
        out.put("failed", failed);
        out.put("skipped", skipped);
        out.put("nodesUpdated", nodesUpdated);
        // 旧本地地址 → 云端地址：前端拿它同步内存里的画布节点，
        // 免得本地仍是旧地址、下次保存又把服务端刚改好的 URL 盖回去
        out.put("rewrites", rewrites);
        out.put("errors", errors);
        return out;
    }

    /**
     * 收集项目画布节点里出现的本机素材地址。
     * 公用素材（projectId 为空）只有被这个项目的画布真正引用时才值得补传，
     * 不然会把整个公用资产库都传一遍。
     */
    private Set<String> collectReferencedLocalUrls(Long projectId) {
        Set<String> urls = new LinkedHashSet<>();
        List<Canvas> canvases = canvasMapper.selectList(new LambdaQueryWrapper<Canvas>()
                .eq(Canvas::getDeleted, 0)
                .eq(Canvas::getProjectId, projectId));
        if (canvases.isEmpty()) {
            log.info("收集素材地址 projectId={} 没查到画布", projectId);
            return urls;
        }
        List<Long> canvasIds = new java.util.ArrayList<>();
        for (Canvas canvas : canvases) {
            canvasIds.add(canvas.getId());
        }
        List<CanvasNode> nodes = nodeMapper.selectList(new LambdaQueryWrapper<CanvasNode>()
                .eq(CanvasNode::getDeleted, 0)
                .in(CanvasNode::getCanvasId, canvasIds));
        java.util.regex.Pattern pattern = java.util.regex.Pattern.compile("/(?:files|uploads)/[^\"'\\\\\\s]+");
        for (CanvasNode node : nodes) {
            String data = node.getData();
            if (data == null || data.isEmpty()) {
                continue;
            }
            java.util.regex.Matcher matcher = pattern.matcher(data);
            while (matcher.find()) {
                urls.add(matcher.group());
            }
        }
        return urls;
    }

    /**
     * 把画布节点 data 里的本地素材地址换成云端地址，并把改过的画布推一版云端快照。
     * 云同步服务按条件装配（桌面端未开云端时不存在），用 Provider 容忍缺位。
     */
    private int rewriteCanvasNodes(Set<Long> projectIds, Map<String, String> rewrites) {
        if (rewrites.isEmpty() || projectIds.isEmpty()) {
            return 0;
        }
        List<Canvas> canvases = canvasMapper.selectList(new LambdaQueryWrapper<Canvas>()
                .eq(Canvas::getDeleted, 0)
                .in(Canvas::getProjectId, projectIds));
        int changedNodes = 0;
        for (Canvas canvas : canvases) {
            List<CanvasNode> nodes = nodeMapper.selectList(new LambdaQueryWrapper<CanvasNode>()
                    .eq(CanvasNode::getCanvasId, canvas.getId())
                    .eq(CanvasNode::getDeleted, 0));
            boolean changed = false;
            for (CanvasNode node : nodes) {
                String data = node.getData();
                if (data == null || data.isEmpty()) {
                    continue;
                }
                String next = data;
                for (Map.Entry<String, String> rewrite : rewrites.entrySet()) {
                    if (next.contains(rewrite.getKey())) {
                        next = next.replace(rewrite.getKey(), rewrite.getValue());
                    }
                }
                if (!next.equals(data)) {
                    node.setData(next);
                    nodeMapper.updateById(node);
                    changedNodes++;
                    changed = true;
                }
            }
            if (changed) {
                CloudSyncService sync = cloudSyncProvider.getIfAvailable();
                if (sync != null) {
                    sync.pushImmediately(canvas.getId());
                }
                log.info("素材上云：画布 {} 的节点地址已改写并推送云端快照", canvas.getId());
            }
        }
        return changedNodes;
    }

    /** 提交给外部模型前的兜底：本地素材转公网 URL（七牛）；非本机地址或未启用云存储返回 null。 */
    public String publicUrlForLocal(Long userId, String url) {
        return publishAssetUrl(userId, url);
    }

    /** 本地 /files/ URL → 七牛公开 URL。非本地地址或未启用云存储返回 null（保持原样）。 */
    private String publishAssetUrl(Long userId, String url) {
        if (url == null || !isLocalFileUrl(url)) {
            return null;
        }
        String rel = url.startsWith("/files/") ? url.substring("/files/".length()) : url.substring("/uploads/".length());
        Path root = storageService.root();
        Path file = root.resolve(rel).normalize();
        if (!file.startsWith(root) || !Files.isRegularFile(file)) {
            return null;
        }
        String mime = Files.isDirectory(file) ? "application/octet-stream" : guessMime(file.getFileName().toString());
        return cloudPublisher.publishNow(userId, file, mime, file.getFileName().toString());
    }

    private boolean isLocalFileUrl(String url) {
        return url != null && (url.startsWith("/files/") || url.startsWith("/uploads/"));
    }

    private String typeOf(String mime) {
        if (mime.startsWith("image/")) {
            return "IMAGE";
        }
        if (mime.startsWith("video/")) {
            return "VIDEO";
        }
        if (mime.startsWith("audio/")) {
            return "AUDIO";
        }
        return "TEXT";
    }

    AssetDtos.AssetView toView(Asset asset) {
        return new AssetDtos.AssetView(asset.getId(), asset.getType(), asset.getName(), asset.getUrl(),
                asset.getThumbUrl(), asset.getMime(), asset.getSizeBytes(), asset.getWidth(), asset.getHeight(),
                asset.getDurationSeconds(), asset.getSource(), asset.getCreatedAt());
    }
}
