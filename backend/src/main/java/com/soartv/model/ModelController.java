package com.soartv.model;

import com.soartv.common.ApiResponse;
import com.soartv.security.SecurityUtils;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api")
public class ModelController {

    private final ModelService modelService;
    private final EstimateService estimateService;
    private final ModelOptionsService modelOptionsService;

    public ModelController(ModelService modelService, EstimateService estimateService,
                           ModelOptionsService modelOptionsService) {
        this.modelService = modelService;
        this.estimateService = estimateService;
        this.modelOptionsService = modelOptionsService;
    }

    /** 生成前估价：按当前模型与配置返回 ⚡ 金额，优先用服务商实时价。 */
    @PostMapping("/models/estimate")
    public ApiResponse<ModelDtos.EstimateResult> estimate(@RequestBody ModelDtos.EstimateRequest req) {
        return ApiResponse.ok(estimateService.estimate(SecurityUtils.currentUserId(), req));
    }

    @GetMapping("/model-channels")
    public ApiResponse<List<ModelDtos.ChannelView>> channels() {
        return ApiResponse.ok(modelService.list(SecurityUtils.currentUserId()));
    }

    @PostMapping("/model-channels")
    public ApiResponse<ModelDtos.ChannelView> create(@Valid @RequestBody ModelDtos.ChannelRequest req) {
        return ApiResponse.ok(modelService.create(SecurityUtils.currentUserId(), req));
    }

    @PatchMapping("/model-channels/{id}")
    public ApiResponse<ModelDtos.ChannelView> update(@PathVariable Long id,
                                                    @Valid @RequestBody ModelDtos.ChannelRequest req) {
        return ApiResponse.ok(modelService.update(SecurityUtils.currentUserId(), id, req));
    }

    @DeleteMapping("/model-channels/{id}")
    public ApiResponse<Void> delete(@PathVariable Long id) {
        modelService.delete(SecurityUtils.currentUserId(), id);
        return ApiResponse.ok();
    }

    @PostMapping("/model-channels/{id}/test")
    public ApiResponse<ModelDtos.ChannelTestResult> test(@PathVariable Long id) {
        return ApiResponse.ok(modelService.testChannel(SecurityUtils.currentUserId(), id));
    }

    @PatchMapping("/models/{id}/default")
    public ApiResponse<ModelDtos.ModelView> setDefault(@PathVariable Long id,
                                                       @RequestBody ModelDtos.DefaultRequest req) {
        return ApiResponse.ok(modelService.setModelDefault(SecurityUtils.currentUserId(), id, req.isDefault()));
    }

    @PostMapping("/model-channels/{id}/sync-models")
    public ApiResponse<ModelDtos.SyncResult> sync(@PathVariable Long id) {
        return ApiResponse.ok(modelService.syncModels(SecurityUtils.currentUserId(), id));
    }

    @PostMapping("/model-channels/catalog")
    public ApiResponse<ModelDtos.CatalogResult> catalog(@Valid @RequestBody ModelDtos.CatalogRequest req) {
        return ApiResponse.ok(modelService.previewCatalog(SecurityUtils.currentUserId(), req));
    }

    @GetMapping("/models")
    public ApiResponse<List<ModelDtos.ModelView>> models(@RequestParam(required = false) String capability) {
        return ApiResponse.ok(modelService.listModels(SecurityUtils.currentUserId(), capability));
    }

    /** 按所选模型从官方目录返回画幅 / 清晰度 / 时长可选项。 */
    @GetMapping("/models/options")
    public ApiResponse<ModelDtos.ModelOptions> options(@RequestParam(required = false) String modelKey,
                                                       @RequestParam(required = false) String capability) {
        return ApiResponse.ok(modelOptionsService.options(modelKey, capability));
    }

    @PostMapping("/models")
    public ApiResponse<ModelDtos.ModelView> addModel(@Valid @RequestBody ModelDtos.ModelRequest req) {
        return ApiResponse.ok(modelService.addModel(SecurityUtils.currentUserId(), req));
    }

    @PatchMapping("/models/{id}")
    public ApiResponse<ModelDtos.ModelView> updateModel(@PathVariable Long id,
                                                        @Valid @RequestBody ModelDtos.ModelUpdateRequest req) {
        return ApiResponse.ok(modelService.updateModel(SecurityUtils.currentUserId(), id, req));
    }

    @DeleteMapping("/models/{id}")
    public ApiResponse<Void> deleteModel(@PathVariable Long id) {
        modelService.deleteModel(SecurityUtils.currentUserId(), id);
        return ApiResponse.ok();
    }
}
