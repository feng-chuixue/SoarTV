package com.soartv.plugin;

import com.soartv.common.ApiResponse;
import com.soartv.common.BizException;
import com.soartv.plugin.PluginDtos.ActivationRequest;
import com.soartv.plugin.PluginDtos.ConfigRequest;
import com.soartv.plugin.PluginDtos.InstallRequest;
import com.soartv.plugin.PluginDtos.PluginDetail;
import com.soartv.plugin.PluginDtos.PluginInterfaceItem;
import com.soartv.plugin.PluginDtos.PluginModelItem;
import com.soartv.plugin.PluginDtos.ParamCheckResult;
import com.soartv.plugin.PluginDtos.PluginView;
import com.soartv.plugin.PluginDtos.PresetView;
import com.soartv.plugin.PluginDtos.ProtocolView;
import com.soartv.plugin.PluginDtos.ProviderDef;
import com.soartv.plugin.PluginDtos.TryRequest;
import com.soartv.plugin.PluginDtos.TryResult;
import com.soartv.security.SecurityUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.List;

/** 插件中心：列表、目录、安装、启停、配置、卸载、导出与离线试跑。 */
@RestController
@RequestMapping("/api/plugins")
public class PluginController {

    private final PluginService plugins;
    private final PluginRuntime runtime;
    private final PluginParamGuard paramGuard;

    public PluginController(PluginService plugins, PluginRuntime runtime, PluginParamGuard paramGuard) {
        this.plugins = plugins;
        this.runtime = runtime;
        this.paramGuard = paramGuard;
    }

    @GetMapping
    public ApiResponse<List<PluginView>> list() {
        return ApiResponse.ok(plugins.list(SecurityUtils.currentUserId()));
    }

    /** 接口格式目录：模型设置里的下拉、能力筛选都从这里取。 */
    @GetMapping("/catalog")
    public ApiResponse<List<ProtocolView>> catalog(@RequestParam(required = false) String capability) {
        return ApiResponse.ok(plugins.catalog(SecurityUtils.currentUserId(), capability));
    }

    /** 更多服务商：协议 presets 展开。 */
    @GetMapping("/presets")
    public ApiResponse<List<PresetView>> presets() {
        return ApiResponse.ok(plugins.presets(SecurityUtils.currentUserId()));
    }

    /** 插件自带的模型目录：按能力筛出模型 ID、显示名与推荐接口类型。 */
    @GetMapping("/{pluginId}/models")
    public ApiResponse<List<PluginModelItem>> models(@PathVariable String pluginId,
                                                     @RequestParam(required = false) String capability,
                                                     @RequestParam(defaultValue = "false") boolean refresh) {
        return ApiResponse.ok(plugins.modelCatalog(pluginId, capability, refresh));
    }

    /** 插件自带的接口类型目录：文档里的调用方式与对应 provider。 */
    @GetMapping("/{pluginId}/interfaces")
    public ApiResponse<List<PluginInterfaceItem>> interfaces(@PathVariable String pluginId) {
        return ApiResponse.ok(plugins.interfaceCatalog(pluginId));
    }

    @GetMapping("/{pluginId}")
    public ApiResponse<PluginDetail> detail(@PathVariable String pluginId) {
        return ApiResponse.ok(plugins.detail(SecurityUtils.currentUserId(), pluginId));
    }

    @PostMapping("/install")
    public ApiResponse<PluginView> install(@RequestBody InstallRequest request) {
        return ApiResponse.ok(plugins.install(SecurityUtils.currentUserId(), request));
    }

    @PostMapping("/upload")
    public ApiResponse<PluginView> upload(@RequestParam("file") MultipartFile file) {
        return ApiResponse.ok(plugins.upload(SecurityUtils.currentUserId(), file));
    }

    @PutMapping("/{pluginId}/activation")
    public ApiResponse<PluginView> activation(@PathVariable String pluginId,
                                              @RequestBody ActivationRequest request) {
        return ApiResponse.ok(plugins.activation(SecurityUtils.currentUserId(), pluginId, request.enabled()));
    }

    @PutMapping("/{pluginId}/config")
    public ApiResponse<PluginView> config(@PathVariable String pluginId,
                                          @RequestBody ConfigRequest request) {
        return ApiResponse.ok(plugins.saveConfig(SecurityUtils.currentUserId(), pluginId, request.config()));
    }

    @DeleteMapping("/{pluginId}")
    public ApiResponse<Void> remove(@PathVariable String pluginId) {
        plugins.remove(SecurityUtils.currentUserId(), pluginId);
        return ApiResponse.ok(null);
    }

    @GetMapping("/{pluginId}/package")
    public ResponseEntity<byte[]> export(@PathVariable String pluginId) {
        byte[] body = plugins.export(SecurityUtils.currentUserId(), pluginId);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"" + pluginId.replaceAll("[^a-zA-Z0-9._-]", "_") + ".json\"")
                .contentType(MediaType.APPLICATION_JSON)
                .body(body);
    }

    /**
     * 提交流程第二步的可见版本：用插件清单核对待发字段，返回归一后的参数与丢弃/纠正明细。
     * 生成任务在服务端自己也会跑一遍同样的核对，这里只是让人能提前看到结果。
     */
    @PostMapping("/param-check")
    public ApiResponse<ParamCheckResult> checkParams(@RequestBody TryRequest request) {
        Long userId = SecurityUtils.currentUserId();
        ProviderDef def = request.protocol() == null || request.protocol().isBlank()
                ? null : plugins.providerFor(userId, request.protocol());
        java.util.Map<String, Object> options = request.options() == null
                ? java.util.Map.of() : request.options();
        PluginParamGuard.Report report = paramGuard.verify(def, request.model(), request.baseUrl(),
                request.capability(), options);
        return ApiResponse.ok(new ParamCheckResult(report.params(), report.dropped(), report.fixed(),
                report.notes(), report.byPlugin(), report.providerId()));
    }

    /** 离线试跑：按插件清单拼出将要发出的请求，核对字段位置，不产生费用。 */
    @PostMapping("/try")
    public ApiResponse<TryResult> tryProtocol(@RequestBody TryRequest request) {
        Long userId = SecurityUtils.currentUserId();
        ProviderDef def = plugins.providerFor(userId, request.protocol());
        if (def == null) {
            throw BizException.badRequest("接口类型未安装或已停用：" + request.protocol());
        }
        return ApiResponse.ok(runtime.preview(def, request));
    }

    /** 前端下载用：把一份清单文本当成插件包上传前的校验（返回纯文本）。 */
    @GetMapping("/{pluginId}/manifest")
    public ResponseEntity<String> manifest(@PathVariable String pluginId) {
        byte[] body = plugins.export(SecurityUtils.currentUserId(), pluginId);
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_JSON)
                .body(new String(body, StandardCharsets.UTF_8));
    }
}
