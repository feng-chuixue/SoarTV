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
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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
    private final ObjectMapper json;

    public PluginService(PluginRegistryMapper mapper, BuiltinCatalog builtins, ObjectMapper json) {
        this.mapper = mapper;
        this.builtins = builtins;
        this.json = json;
    }

    /** 首次访问时把随应用发布的内置接口补进当前用户的注册表；用户已有的启停状态不覆盖。 */
    public synchronized void ensureBuiltins(Long userId) {
        Set<String> existing = new HashSet<>();
        for (PluginRegistry row : rows(userId)) {
            existing.add(row.getPluginId());
        }
        for (BuiltinCatalog.Builtin item : builtins.items()) {
            if (existing.contains(item.id())) {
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
        JsonNode root = builtins.resource(pluginId, "models.json");
        String wanted = capability == null || capability.isBlank() ? "" : capability.toUpperCase(Locale.ROOT);
        List<PluginModelItem> out = new ArrayList<>();
        for (JsonNode node : root.path("models")) {
            String cap = node.path("capability").asText("TEXT").toUpperCase(Locale.ROOT);
            if (!wanted.isEmpty() && !wanted.equals(cap)) {
                continue;
            }
            out.add(new PluginModelItem(
                    node.path("id").asText(""),
                    node.path("name").asText(""),
                    node.path("displayName").asText(""),
                    node.path("provider").asText(""),
                    node.path("providerName").asText(""),
                    cap,
                    node.path("interfaceType").asText(""),
                    strings(node.path("alternates")),
                    strings(node.path("params")),
                    node.path("featured").asBoolean(false)));
        }
        return out;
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
        if (builtins.find(id) != null) {
            throw BizException.badRequest("同名内置接口已随应用发布，无需安装；如需换用自定义版本请先停用内置接口");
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
        } else if (isBuiltin(row)) {
            throw BizException.badRequest("内置接口不可被覆盖，可先停用再安装自定义版本");
        }
        row.setName(manifest.path("name").asText(id));
        row.setVersion(manifest.path("version").asText("1.0.0"));
        row.setAuthor(manifest.path("author").asText(""));
        row.setDescription(manifest.path("description").asText(""));
        row.setManifest(manifestText);
        row.setLoadError(loadError);
        row.setOrigin(origin);
        row.setEnabled(1);
        row.setUpdatedAt(LocalDateTime.now());
        if (row.getId() == null) {
            mapper.insert(row);
        } else {
            mapper.updateById(row);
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
            group = isEnabled(row) ? PluginDtos.GROUP_BUILTIN : PluginDtos.GROUP_INTERFACE;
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
        if (isBuiltin(row)) {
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
