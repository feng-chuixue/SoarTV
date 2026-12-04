package com.soartv.plugin;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.soartv.common.BizException;
import com.soartv.plugin.PluginDtos.ConfigField;
import com.soartv.plugin.PluginDtos.InstallRequest;
import com.soartv.plugin.PluginDtos.PluginDetail;
import com.soartv.plugin.PluginDtos.PluginInterfaceItem;
import com.soartv.plugin.PluginDtos.PluginModelItem;
import com.soartv.plugin.PluginDtos.PluginView;
import com.soartv.plugin.PluginDtos.PresetView;
import com.soartv.plugin.PluginDtos.ProtocolView;
import com.soartv.plugin.PluginDtos.ProviderDef;
import com.soartv.plugin.entity.PluginRegistry;
import com.soartv.plugin.mapper.PluginRegistryMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 插件注册表：随应用发布的接口、用户安装的接口包、启停状态与配置。
 * 内置接口不写入 manifest 列，始终从 classpath 加载，升级应用即可获得新版本。
 */
@Service
public class PluginService {

    private static final Logger log = LoggerFactory.getLogger(PluginService.class);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final long UPLOAD_LIMIT = 48L * 1024 * 1024;
    private static final Set<String> SOURCES = Set.of("builtin", "package", "manual");
    private static final Set<String> ORIGINS = Set.of("official", "custom", "thirdParty");

    private final PluginRegistryMapper mapper;
    private final BuiltinCatalog builtins;
    /** 实时模型目录缓存：源站价格随时会变，只缓存 5 分钟，refresh=true 时强制重拉。 */
    private static final long CATALOG_TTL_MILLIS = 5 * 60_000L;
    private static final HttpClient CATALOG_CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    private final java.util.Map<String, CachedCatalog> catalogCache = new ConcurrentHashMap<>();
    /** 模型名 → 插件目录条目：参数面板/估价按名字找模型时不再每次遍历全部插件。 */
    private volatile java.util.Map<String, PluginModelItem> modelIndex;
    private volatile long modelIndexAt;
    private static final long MODEL_INDEX_TTL_MILLIS = 5 * 60_000L;

    private record CachedCatalog(List<PluginModelItem> items, long fetchedAt) {
    }
    private final ObjectMapper json;

    public PluginService(PluginRegistryMapper mapper, BuiltinCatalog builtins, ObjectMapper json) {
        this.mapper = mapper;
        this.builtins = builtins;
        this.json = json;
    }

    /**
     * 首次访问时把随应用发布的内置接口补进当前用户的注册表；用户已有的启停状态不覆盖。
     *
     * <p>版本策略（A 方案）：内置插件允许同 id 覆盖，覆盖清单存在 manifest 列；
     * 一旦应用发布的官方版本更高，就回收覆盖层回到官方清单，保证所有人始终跟官方最新。
     * 用户自己的版本如果不低于官方，覆盖层保留，不打断他的手工修改。
     */
    public synchronized void ensureBuiltins(Long userId) {
        Set<String> builtinIds = new HashSet<>();
        for (BuiltinCatalog.Builtin item : builtins.items()) {
            builtinIds.add(item.id());
        }
        Map<String, PluginRegistry> existing = new LinkedHashMap<>();
        List<Long> retired = new ArrayList<>();
        for (PluginRegistry row : rows(userId)) {
            // 随应用下线或合并进新插件的旧内置 id：清掉残留行，
            // 否则老用户的插件中心会留下没有清单、点开一片空白的空壳。
            if ("builtin".equals(row.getSource()) && !builtinIds.contains(row.getPluginId())) {
                retired.add(row.getId());
                continue;
            }
            existing.put(row.getPluginId(), row);
        }
        if (!retired.isEmpty()) {
            mapper.deleteBatchIds(retired);
        }
        for (BuiltinCatalog.Builtin item : builtins.items()) {
            PluginRegistry current = existing.get(item.id());
            if (current != null && "builtin".equals(current.getSource())) {
                syncBuiltin(current, item);
                continue;
            }
            if (current != null) {
                continue;
            }
            PluginRegistry row = new PluginRegistry();
            row.setUserId(userId);
            row.setPluginId(item.id());
            row.setSource("builtin");
            row.setOrigin("official");
            row.setName(item.name());
            row.setVersion(item.version());
            row.setAuthor(item.author());
            row.setDescription(item.description());
            row.setEnabled(1);
            row.setInstalledAt(LocalDateTime.now());
            row.setUpdatedAt(LocalDateTime.now());
            try {
                mapper.insert(row);
            } catch (DuplicateKeyException ignored) {
                // 并发请求下同一个人重复播种，已有行保留。
            }
        }
    }

    /**
     * 内置插件与官方清单对齐：没有覆盖层时刷新元数据；有覆盖层时按版本决定保留还是回收。
     * 只在字段真的变化时写库，避免每个请求都 UPDATE 一遍。
     */
    private void syncBuiltin(PluginRegistry row, BuiltinCatalog.Builtin item) {
        boolean dirty = false;
        boolean overridden = row.getManifest() != null && !row.getManifest().isBlank();
        if (overridden && compareVersion(item.version(), row.getVersion()) > 0) {
            log.info("内置插件升级到 {}，回收本地覆盖 id={} 覆盖版本={}",
                    item.version(), item.id(), row.getVersion());
            row.setManifest(null);
            row.setLoadError(null);
            overridden = false;
            dirty = true;
        }
        if (!overridden) {
            if (!Objects.equals(item.version(), row.getVersion())) {
                row.setVersion(item.version());
                dirty = true;
            }
            if (!Objects.equals(item.name(), row.getName())) {
                row.setName(item.name());
                dirty = true;
            }
            if (!Objects.equals(item.author(), row.getAuthor())) {
                row.setAuthor(item.author());
                dirty = true;
            }
            if (!Objects.equals(item.description(), row.getDescription())) {
                row.setDescription(item.description());
                dirty = true;
            }
            if (!"official".equals(row.getOrigin())) {
                row.setOrigin("official");
                dirty = true;
            }
        }
        if (dirty) {
            row.setUpdatedAt(LocalDateTime.now());
            mapper.updateById(row);
        }
    }

    /** 语义化版本比较：2.10.0 > 2.9.0；非数字段按 0 处理。 */
    private static int compareVersion(String left, String right) {
        String[] a = left == null ? new String[0] : left.trim().split("\\.");
        String[] b = right == null ? new String[0] : right.trim().split("\\.");
        int size = Math.max(a.length, b.length);
        for (int i = 0; i < size; i++) {
            int x = i < a.length ? versionPart(a[i]) : 0;
            int y = i < b.length ? versionPart(b[i]) : 0;
            if (x != y) {
                return Integer.compare(x, y);
            }
        }
        return 0;
    }

    private static int versionPart(String part) {
        String digits = part.replaceAll("\\D", "");
        if (digits.isEmpty()) {
            return 0;
        }
        try {
            return Integer.parseInt(digits);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    public List<PluginView> list(Long userId) {
        ensureBuiltins(userId);
        List<PluginView> out = new ArrayList<>();
        for (PluginRegistry row : rows(userId)) {
            out.add(view(row));
        }
        out.sort(Comparator.comparing(PluginView::group).thenComparing(PluginView::name));
        return out;
    }

    public PluginDetail detail(Long userId, String pluginId) {
        ensureBuiltins(userId);
        PluginRegistry row = require(userId, pluginId);
        JsonNode manifest = manifestOf(row);
        List<ConfigField> fields = configFields(manifest);
        Map<String, Object> config = readConfig(row);
        List<String> permissions = strings(manifest.path("permissions"));
        List<String> addresses = new ArrayList<>();
        for (JsonNode provider : providers(manifest)) {
            JsonNode create = provider.path("create");
            String method = create.path("method").asText("POST").toUpperCase(Locale.ROOT);
            String path = create.path("path").asText("/");
            String base = provider.path("baseUrl").asText("https://api.example.com");
            String item = method + " " + ChannelUrl.join(base, path, defaultPrefix(create));
            if (create.has("pathTemplate")) {
                item += "（有参考素材时动态切换）";
            }
            addresses.add(item);
        }
        return new PluginDetail(view(row), manifest, manifest.path("documentation").asText(""),
                fields, config, permissions, addresses);
    }

    /** 接口格式目录：只投影已启用插件的 provider，模型设置据此列出可选接口格式。 */
    public List<ProtocolView> catalog(Long userId, String capability) {
        ensureBuiltins(userId);
        String wanted = capability == null || capability.isBlank() ? "" : capability.toUpperCase(Locale.ROOT);
        List<ProtocolView> out = new ArrayList<>();
        for (PluginRegistry row : rows(userId)) {
            if (!isEnabled(row)) {
                continue;
            }
            JsonNode manifest = manifestOf(row);
            for (JsonNode provider : providers(manifest)) {
                List<String> caps = upper(provider.path("capabilities"));
                if (!wanted.isEmpty() && !caps.contains(wanted)) {
                    continue;
                }
                String id = provider.path("id").asText("");
                if (id.isBlank()) {
                    continue;
                }
                JsonNode create = provider.path("create");
                String path = create.path("path").asText(create.has("module") ? "(由插件代码提供)" : "/");
                String method = create.path("method").asText("POST").toUpperCase(Locale.ROOT);
                List<PresetView> presets = new ArrayList<>();
                for (JsonNode preset : provider.path("presets")) {
                    presets.add(new PresetView(preset.path("id").asText(""),
                            preset.path("label").asText(""), preset.path("baseUrl").asText(""), id,
                            row.getPluginId()));
                }
                String request = method + " " + path + (create.has("pathTemplate") ? " · 动态路径" : "");
                out.add(new ProtocolView(
                        id,
                        row.getPluginId(),
                        provider.path("label").asText(row.getName()),
                        caps,
                        caps.isEmpty() ? "TEXT" : caps.get(0),
                        request,
                        path,
                        create.path("contentType").asText("application/json"),
                        provider.path("auth").path("type").asText("bearer"),
                        provider.path("baseUrl").asText(""),
                        presets,
                        strings(provider.path("legacyAliases")),
                        provider.has("module") || create.has("module"),
                        isBuiltin(row),
                        row.getSource()));
            }
        }
        out.sort(Comparator.comparing(ProtocolView::label, String.CASE_INSENSITIVE_ORDER));
        return out;
    }

    /** 服务商预设：协议 presets 展开成一键带出名称与地址的服务商列表。 */
    public List<PresetView> presets(Long userId) {
        Map<String, PresetView> unique = new LinkedHashMap<>();
        for (ProtocolView protocol : catalog(userId, "")) {
            for (PresetView preset : protocol.presets()) {
                unique.putIfAbsent(preset.id(), preset);
            }
        }
        return new ArrayList<>(unique.values());
    }

    /**
     * 插件自带的模型目录（聚创等服务商的公开模型清单快照）。
     * 模型向导「读取模型」据此列出模型、能力与每个模型适用的接口类型。
     */
    public List<PluginModelItem> modelCatalog(String pluginId, String capability) {
        return modelCatalog(pluginId, capability, false);
    }

    /**
     * 插件模型目录。清单里声明了 {@code modelCatalogUrl} 的插件（如 IOOAI）优先**实时**拉源站：
     * 价格、模型上下线都以源站为准；拉取失败回退上次成功结果，再回退内置快照。
     *
     * @param refresh true = 忽略 5 分钟缓存，强制重拉
     */
    public List<PluginModelItem> modelCatalog(String pluginId, String capability, boolean refresh) {
        List<PluginModelItem> items = null;
        String url = builtins.modelCatalogUrl(pluginId);
        if (url != null) {
            CachedCatalog cached = catalogCache.get(pluginId);
            long now = System.currentTimeMillis();
            if (!refresh && cached != null && now - cached.fetchedAt() < CATALOG_TTL_MILLIS) {
                items = cached.items();
            } else {
                List<PluginModelItem> fetched = fetchModelCatalog(pluginId, url);
                if (fetched != null) {
                    items = fetched;
                    catalogCache.put(pluginId, new CachedCatalog(fetched, now));
                } else if (cached != null) {
                    items = cached.items();
                }
            }
        }
        if (items == null) {
            items = new ArrayList<>();
            for (JsonNode node : builtins.resource(pluginId, "models.json").path("models")) {
                items.add(toModelItem(node, pluginId));
            }
        }
        String wanted = capability == null || capability.isBlank() ? "" : capability.toUpperCase(Locale.ROOT);
        if (wanted.isEmpty()) {
            return items;
        }
        List<PluginModelItem> filtered = new ArrayList<>();
        for (PluginModelItem item : items) {
            if (wanted.equals(item.capability())) {
                filtered.add(item);
            }
        }
        return filtered;
    }

    /** 从源站拉模型目录（超时 10 秒）；失败返回 null，由调用方回退缓存/快照。 */
    private List<PluginModelItem> fetchModelCatalog(String pluginId, String url) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(10))
                    .header("Accept", "application/json")
                    .GET().build();
            HttpResponse<String> response = CATALOG_CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                log.warn("实时模型目录返回 {}：{}", response.statusCode(), url);
                return null;
            }
            JsonNode root = json.readTree(response.body());
            List<PluginModelItem> out = new ArrayList<>();
            for (JsonNode node : root.path("models")) {
                out.add(toModelItem(node, pluginId));
            }
            return out;
        } catch (Exception ex) {
            log.warn("实时模型目录拉取失败 {}：{}", url, ex.getMessage());
            return null;
        }
    }

    /** 统一映射：内置快照与源站结构略有差异（capability/kind、priceText/price_text）。 */
    private PluginModelItem toModelItem(JsonNode node, String pluginId) {
        String cap = node.path("capability").asText("").toUpperCase(Locale.ROOT);
        if (cap.isEmpty()) {
            String kind = node.path("kind").asText("").toLowerCase(Locale.ROOT);
            cap = "image".equals(kind) ? "IMAGE" : "video".equals(kind) ? "VIDEO" : "TEXT";
        }
        String interfaceType = node.path("interfaceType").asText("");
        if (interfaceType.isBlank()) {
            String endpoint = node.path("endpoint").asText("");
            interfaceType = endpoint.contains("/images/") ? pluginId + "-image" : pluginId;
        }
        String priceText = node.path("priceText").asText(node.path("price_text").asText(""));
        String priceRange = node.path("priceRange").asText(node.path("price_range").asText(""));
        return new PluginModelItem(
                node.path("id").asText(node.path("name").asText("")),
                node.path("name").asText(""),
                node.path("displayName").asText(node.path("name").asText("")),
                node.path("provider").asText(pluginId),
                node.path("providerName").asText(pluginId),
                cap,
                interfaceType,
                strings(node.path("alternates")),
                strings(node.path("params")),
                node.path("featured").asBoolean(false),
                node.path("price").asText(""),
                priceText,
                node.path("billing").asText(""),
                priceRange,
                durationValues(node),
                stringValues(node.path("ratios")),
                stringValues(node.path("resolutions")));
    }

    /** 字符串数组字段（ratios / resolutions 等）。 */
    private List<String> stringValues(JsonNode node) {
        List<String> out = new ArrayList<>();
        if (node != null && node.isArray()) {
            for (JsonNode item : node) {
                String value = item.asText("");
                if (!value.isBlank() && !out.contains(value)) {
                    out.add(value);
                }
            }
        }
        return out;
    }

    /** 时长档位：源站是 seconds_allowed，内置快照是 seconds，两种都认。 */
    private List<String> durationValues(JsonNode node) {
        JsonNode list = node.path("seconds_allowed");
        if (!list.isArray() || list.isEmpty()) {
            list = node.path("seconds");
        }
        List<String> out = new ArrayList<>();
        if (list.isArray()) {
            for (JsonNode item : list) {
                String value = item.isNumber() ? String.valueOf(item.asInt()) : item.asText("");
                if (!value.isBlank() && !out.contains(value)) {
                    out.add(value);
                }
            }
        }
        return out;
    }

    /** 在所有插件的模型目录里按模型名找一条（画布参数面板要拿档位，估价要拿价格）。 */
    public List<PluginModelItem> findModelCatalogItem(String modelKey) {
        if (modelKey == null || modelKey.isBlank()) {
            return List.of();
        }
        java.util.Map<String, PluginModelItem> index = modelIndex();
        PluginModelItem item = index.get(modelKey);
        return item == null ? List.of() : List.of(item);
    }

    /** 插件模型索引：只扫带 models.json 的插件，5 分钟重建一次（目录本身另有缓存）。 */
    private java.util.Map<String, PluginModelItem> modelIndex() {
        long now = System.currentTimeMillis();
        java.util.Map<String, PluginModelItem> index = modelIndex;
        if (index != null && now - modelIndexAt < MODEL_INDEX_TTL_MILLIS) {
            return index;
        }
        synchronized (this) {
            if (modelIndex != null && now - modelIndexAt < MODEL_INDEX_TTL_MILLIS) {
                return modelIndex;
            }
            java.util.Map<String, PluginModelItem> fresh = new java.util.HashMap<>();
            for (BuiltinCatalog.Builtin item : builtins.items()) {
                if (!builtins.hasResource(item.id(), "models.json")) {
                    continue;
                }
                for (PluginModelItem model : modelCatalog(item.id(), null)) {
                    fresh.putIfAbsent(model.id(), model);
                    fresh.putIfAbsent(model.name(), model);
                    fresh.putIfAbsent(model.displayName(), model);
                }
            }
            modelIndex = fresh;
            modelIndexAt = now;
            return fresh;
        }
    }

    /** 插件自带的接口类型目录：文档里的每种调用方式与对应 provider。 */
    public List<PluginInterfaceItem> interfaceCatalog(String pluginId) {
        JsonNode root = builtins.resource(pluginId, "interfaces.json");
        List<PluginInterfaceItem> out = new ArrayList<>();
        for (JsonNode node : root) {
            out.add(new PluginInterfaceItem(
                    node.path("id").asText(""),
                    node.path("providerId").asText(""),
                    node.path("name").asText(""),
                    node.path("format").asText(""),
                    node.path("method").asText(""),
                    node.path("path").asText(""),
                    node.path("appliesTo").asText(""),
                    node.path("poll").path("path").asText("")));
        }
        return out;
    }

    /** 生成器按协议 ID（含 legacyAliases）查找已启用的插件协议。 */
    public ProviderDef providerFor(Long userId, String protocolId) {
        if (protocolId == null || protocolId.isBlank()) {
            return null;
        }
        ensureBuiltins(userId);
        ProviderDef aliasHit = null;
        for (PluginRegistry row : rows(userId)) {
            if (!isEnabled(row)) {
                continue;
            }
            JsonNode manifest = manifestOf(row);
            for (JsonNode provider : providers(manifest)) {
                String id = provider.path("id").asText("");
                if (protocolId.equals(id)) {
                    return def(row, id, provider, manifest);
                }
                if (aliasHit == null && strings(provider.path("legacyAliases")).contains(protocolId)) {
                    aliasHit = def(row, id, provider, manifest);
                }
            }
        }
        return aliasHit;
    }

    public PluginView install(Long userId, InstallRequest request) {
        ensureBuiltins(userId);
        JsonNode manifest;
        try {
            manifest = request.manifest() != null && !request.manifest().isMissingNode()
                    ? request.manifest()
                    : json.readTree(request.manifestText() == null ? "" : request.manifestText());
        } catch (Exception e) {
            throw BizException.badRequest("插件清单不是合法的 JSON：" + e.getMessage());
        }
        String id = manifest.path("id").asText("").trim();
        if (!id.matches("^[a-z0-9][a-z0-9._-]{0,95}$")) {
            throw BizException.badRequest("插件 ID 不合法：只支持小写字母、数字、点、下划线和连字符");
        }
        if (manifest.path("name").asText("").isBlank()) {
            throw BizException.badRequest("插件清单缺少 name");
        }
        String manifestText;
        try {
            manifestText = json.writeValueAsString(manifest);
        } catch (Exception e) {
            throw BizException.badRequest("插件清单无法序列化");
        }
        if (manifestText.length() > 1_000_000) {
            throw BizException.badRequest("插件清单过大");
        }
        String loadError = moduleWarning(manifest);
        String requestedSource = request.source();
        String source = requestedSource != null && SOURCES.contains(requestedSource)
                ? requestedSource : "package";
        if ("builtin".equals(source)) {
            source = "package";
        }
        String requestedOrigin = request.origin();
        String origin = requestedOrigin != null && ORIGINS.contains(requestedOrigin)
                ? requestedOrigin : "custom";
        PluginRegistry row = find(userId, id);
        if (row == null) {
            row = new PluginRegistry();
            row.setUserId(userId);
            row.setPluginId(id);
            row.setSource(source);
            row.setEnabled(1);
            row.setInstalledAt(LocalDateTime.now());
        }
        // 内置插件允许同 id 覆盖：清单写进 manifest 作为覆盖层，source 仍是 builtin，
        // 插件中心仍归「内置接口」组；官方版本更高时 ensureBuiltins 自动回收（版本策略 A）。
        row.setName(manifest.path("name").asText(id));
        row.setVersion(manifest.path("version").asText("1.0.0"));
        row.setAuthor(manifest.path("author").asText(""));
        row.setDescription(manifest.path("description").asText(""));
        row.setManifest(manifestText);
        row.setLoadError(loadError);
        if (!isBuiltin(row)) {
            row.setOrigin(origin);
        }
        row.setEnabled(1);
        row.setUpdatedAt(LocalDateTime.now());
        if (row.getId() == null) {
            mapper.insert(row);
        } else {
            mapper.updateById(row);
        }
        // 同 id 覆盖内置时立刻按版本策略过一遍：上传的版本比官方低就别留覆盖层，
        // 否则用户会看到"装成功了"，下一次刷新又被官方版本顶回去。
        BuiltinCatalog.Builtin builtin = builtins.find(id);
        if (builtin != null && "builtin".equals(row.getSource())) {
            syncBuiltin(row, builtin);
        }
        log.info("安装插件 userId={} id={} version={}", userId, id, row.getVersion());
        return view(row);
    }

    /** 上传 .json / .beeftv-plugin（zip）/ .zip 包，读取根目录的 manifest.json。 */
    public PluginView upload(Long userId, MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw BizException.badRequest("请选择插件文件");
        }
        if (file.getSize() > UPLOAD_LIMIT) {
            throw BizException.badRequest("插件包不能超过 48 MiB");
        }
        String filename = file.getOriginalFilename() == null ? "" : file.getOriginalFilename().toLowerCase(Locale.ROOT);
        String text;
        try {
            if (filename.endsWith(".json")) {
                text = new String(file.getBytes(), StandardCharsets.UTF_8);
            } else if (filename.endsWith(".beeftv-plugin") || filename.endsWith(".zip")) {
                text = readZipManifest(file.getInputStream());
            } else if (filename.endsWith(".tgz") || filename.endsWith(".tar.gz")) {
                throw BizException.badRequest("本项目只安装声明式接口插件，暂不支持含代码的 npm .tgz 包");
            } else {
                throw BizException.badRequest("只支持 .beeftv-plugin / .zip / .json 插件包");
            }
        } catch (BizException e) {
            throw e;
        } catch (IOException e) {
            throw BizException.badRequest("插件包读取失败：" + e.getMessage());
        }
        if (text == null || text.isBlank()) {
            throw BizException.badRequest("插件包里没有找到 manifest.json");
        }
        return install(userId, new InstallRequest(null, text, "package", "thirdParty"));
    }

    public PluginView activation(Long userId, String pluginId, boolean enabled) {
        ensureBuiltins(userId);
        PluginRegistry row = require(userId, pluginId);
        row.setEnabled(enabled ? 1 : 0);
        mapper.updateById(row);
        return view(row);
    }

    public PluginView saveConfig(Long userId, String pluginId, Map<String, Object> config) {
        ensureBuiltins(userId);
        PluginRegistry row = require(userId, pluginId);
        try {
            row.setConfig(json.writeValueAsString(config == null ? Map.of() : config));
        } catch (Exception e) {
            throw BizException.badRequest("插件配置无法序列化");
        }
        mapper.updateById(row);
        return view(row);
    }

    /** 生成时读取插件配置（configuration.fields 的填写值），放进 providerOptions 命名空间。 */
    public Map<String, Object> configFor(Long userId, String pluginId) {
        ensureBuiltins(userId);
        PluginRegistry row = find(userId, pluginId);
        return row == null ? Map.of() : readConfig(row);
    }

    public void remove(Long userId, String pluginId) {
        ensureBuiltins(userId);
        PluginRegistry row = require(userId, pluginId);
        if (isBuiltin(row)) {
            // 覆盖过的内置插件：撤掉覆盖层回到官方清单；官方版本来就没覆盖层，只能停用。
            if (row.getManifest() != null && !row.getManifest().isBlank()) {
                BuiltinCatalog.Builtin item = builtins.find(pluginId);
                row.setManifest(null);
                row.setLoadError(null);
                if (item != null) {
                    row.setVersion(item.version());
                    row.setName(item.name());
                    row.setAuthor(item.author());
                    row.setDescription(item.description());
                }
                row.setOrigin("official");
                row.setUpdatedAt(LocalDateTime.now());
                mapper.updateById(row);
                return;
            }
            throw BizException.badRequest("内置接口不能卸载，停用后它就不再出现在接口格式里");
        }
        mapper.deleteById(row.getId());
    }

    public byte[] export(Long userId, String pluginId) {
        ensureBuiltins(userId);
        PluginRegistry row = require(userId, pluginId);
        JsonNode manifest = manifestOf(row);
        return json.valueToTree(manifest).toString().getBytes(StandardCharsets.UTF_8);
    }

    /* ---------------- 内部工具 ---------------- */

    private ProviderDef def(PluginRegistry row, String id, JsonNode provider, JsonNode manifest) {
        return new ProviderDef(row.getPluginId(), id, provider, manifest, isBuiltin(row), row.getSource());
    }

    private String moduleWarning(JsonNode manifest) {
        for (JsonNode provider : providers(manifest)) {
            if (provider.has("module") || provider.path("create").has("module")) {
                return "该接口声明了 JS module 生成服务；当前后端只执行声明式协议，请改用 manifest.create/poll 的写法。";
            }
        }
        return null;
    }

    private PluginView view(PluginRegistry row) {
        JsonNode manifest = manifestOf(row);
        Set<String> caps = new LinkedHashSet<>();
        List<String> providerIds = new ArrayList<>();
        int presets = 0;
        boolean hasProviders = false;
        for (JsonNode provider : providers(manifest)) {
            hasProviders = true;
            providerIds.add(provider.path("id").asText(""));
            caps.addAll(upper(provider.path("capabilities")));
            presets += provider.path("presets").size();
        }
        String group;
        if (isBuiltin(row)) {
            // 带模型目录的内置插件（IOOAI、聚创引擎这类「随应用自带的服务商插件」）
            // 归到「接口插件」分组，而不是「内置接口」：后者指 OpenAI/Gemini 这类协议，
            // 前者是有自己的模型、价格、API Key 的整包插件。
            boolean carriesCatalog = !builtins.resource(row.getPluginId(), "models.json").isMissingNode();
            group = (isEnabled(row) && !carriesCatalog) ? PluginDtos.GROUP_BUILTIN : PluginDtos.GROUP_INTERFACE;
        } else {
            group = hasProviders ? PluginDtos.GROUP_INTERFACE : PluginDtos.GROUP_APP;
        }
        return new PluginView(
                row.getId(),
                row.getPluginId(),
                row.getName() == null ? row.getPluginId() : row.getName(),
                row.getVersion() == null ? "1.0.0" : row.getVersion(),
                row.getAuthor() == null ? "" : row.getAuthor(),
                row.getDescription() == null ? "" : row.getDescription(),
                row.getSource(),
                row.getOrigin(),
                isEnabled(row),
                isBuiltin(row),
                isBuiltin(row) && row.getManifest() != null && !row.getManifest().isBlank(),
                group,
                new ArrayList<>(caps),
                providerIds,
                presets,
                !configFields(manifest).isEmpty(),
                row.getInstalledAt() == null ? "" : row.getInstalledAt().format(TIME),
                row.getUpdatedAt() == null ? "" : row.getUpdatedAt().format(TIME),
                row.getLoadError());
    }

    private List<ConfigField> configFields(JsonNode manifest) {
        List<ConfigField> out = new ArrayList<>();
        JsonNode fields = manifest.path("configuration").path("fields");
        if (!fields.isArray()) {
            return out;
        }
        for (JsonNode field : fields) {
            List<String> options = new ArrayList<>();
            for (String key : new String[]{"values", "options"}) {
                JsonNode node = field.path(key);
                if (node.isArray()) {
                    for (JsonNode option : node) {
                        options.add(option.isTextual() ? option.asText() : option.path("label").asText(option.toString()));
                    }
                }
            }
            String type = field.path("type").asText("string");
            out.add(new ConfigField(
                    field.path("name").asText(""),
                    type,
                    field.path("label").asText(field.path("name").asText("")),
                    field.path("required").asBoolean(false),
                    "secret".equalsIgnoreCase(type) || field.path("secret").asBoolean(false),
                    field.has("default") ? json.convertValue(field.path("default"), Object.class) : null,
                    options));
        }
        return out;
    }

    private Map<String, Object> readConfig(PluginRegistry row) {
        if (row.getConfig() == null || row.getConfig().isBlank()) {
            return Map.of();
        }
        try {
            return json.readValue(row.getConfig(), json.getTypeFactory()
                    .constructMapType(LinkedHashMap.class, String.class, Object.class));
        } catch (Exception e) {
            return Map.of();
        }
    }

    private JsonNode manifestOf(PluginRegistry row) {
        // 内置插件默认随应用走 classpath；manifest 列有内容说明被同 id 覆盖过，按覆盖版执行。
        // 官方版本更高时 ensureBuiltins 会把覆盖层清掉，这里不用再判断。
        if (isBuiltin(row) && (row.getManifest() == null || row.getManifest().isBlank())) {
            return builtins.manifest(row.getPluginId());
        }
        if (row.getManifest() == null || row.getManifest().isBlank()) {
            return MissingNode.getInstance();
        }
        try {
            return json.readTree(row.getManifest());
        } catch (Exception e) {
            return MissingNode.getInstance();
        }
    }

    private List<JsonNode> providers(JsonNode manifest) {
        List<JsonNode> out = new ArrayList<>();
        JsonNode list = manifest.path("contributes").path("providers");
        if (list.isArray()) {
            for (JsonNode provider : list) {
                out.add(provider);
            }
        }
        return out;
    }

    private List<String> strings(JsonNode node) {
        List<String> out = new ArrayList<>();
        if (node.isArray()) {
            for (JsonNode child : node) {
                out.add(child.asText(""));
            }
        }
        return out;
    }

    private List<String> upper(JsonNode node) {
        List<String> out = new ArrayList<>();
        for (String value : strings(node)) {
            String v = value.toUpperCase(Locale.ROOT);
            if (!v.isBlank() && !out.contains(v)) {
                out.add(v);
            }
        }
        return out;
    }

    private String defaultPrefix(JsonNode create) {
        return create.path("defaultPathPrefix").asText("/v1");
    }

    private boolean isEnabled(PluginRegistry row) {
        return row.getEnabled() == null || row.getEnabled() != 0;
    }

    private boolean isBuiltin(PluginRegistry row) {
        return "builtin".equals(row.getSource());
    }

    private List<PluginRegistry> rows(Long userId) {
        return mapper.selectList(new LambdaQueryWrapper<PluginRegistry>()
                .eq(PluginRegistry::getUserId, userId));
    }

    private PluginRegistry find(Long userId, String pluginId) {
        return mapper.selectOne(new LambdaQueryWrapper<PluginRegistry>()
                .eq(PluginRegistry::getUserId, userId)
                .eq(PluginRegistry::getPluginId, pluginId)
                .last("limit 1"));
    }

    private PluginRegistry require(Long userId, String pluginId) {
        PluginRegistry row = find(userId, pluginId);
        if (row == null) {
            throw BizException.badRequest("这个插件已经不在了，刷新后再试");
        }
        return row;
    }

    private String readZipManifest(InputStream in) throws IOException {
        try (ZipInputStream zip = new ZipInputStream(in)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                String name = entry.getName().replace('\\', '/');
                if (name.endsWith("manifest.json") && !name.contains("node_modules") && !entry.isDirectory()) {
                    return new String(zip.readAllBytes(), StandardCharsets.UTF_8);
                }
            }
        }
        return null;
    }
}
