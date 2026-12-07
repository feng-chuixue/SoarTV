package com.soartv.skill;

import com.soartv.common.ApiResponse;
import com.soartv.security.SecurityUtils;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/skills")
public class SkillController {

    private final SkillService skillService;

    public SkillController(SkillService skillService) {
        this.skillService = skillService;
    }

    @GetMapping
    public ApiResponse<List<SkillDtos.SkillView>> market(@RequestParam(required = false) String keyword,
                                                        @RequestParam(required = false) String category) {
        return ApiResponse.ok(skillService.market(SecurityUtils.currentUserId(), keyword, category));
    }

    @GetMapping("/mine")
    public ApiResponse<List<SkillDtos.MySkillView>> mine() {
        return ApiResponse.ok(skillService.mine(SecurityUtils.currentUserId()));
    }

    @GetMapping("/{id}")
    public ApiResponse<SkillDtos.SkillDetail> detail(@PathVariable Long id,
                                                    @RequestParam(required = false) String version) {
        return ApiResponse.ok(skillService.detail(SecurityUtils.currentUserId(), id, version));
    }

    /** 导入本地 Markdown 技能：落成当前用户的私有技能并自动安装。精确路径优先于 /{id} 匹配。 */
    @PostMapping("/import")
    public ApiResponse<SkillDtos.SkillView> importSkill(@RequestBody SkillDtos.ImportRequest req) {
        return ApiResponse.ok(skillService.importSkill(SecurityUtils.currentUserId(), req));
    }

    @PostMapping("/{id}/install")
    public ApiResponse<SkillDtos.SkillView> install(@PathVariable Long id,
                                                   @RequestBody(required = false) SkillDtos.InstallRequest req) {
        return ApiResponse.ok(skillService.install(SecurityUtils.currentUserId(), id,
                req == null ? null : req.version()));
    }

    @PatchMapping("/{id}/status")
    public ApiResponse<Void> setStatus(@PathVariable Long id, @RequestBody SkillDtos.StatusRequest req) {
        skillService.setStatus(SecurityUtils.currentUserId(), id, req.status());
        return ApiResponse.ok();
    }

    @PostMapping("/{id}/rollback")
    public ApiResponse<SkillDtos.MySkillView> rollback(@PathVariable Long id,
                                                       @RequestBody SkillDtos.InstallRequest req) {
        return ApiResponse.ok(skillService.rollback(SecurityUtils.currentUserId(), id, req.version()));
    }

    @PostMapping("/{id}/fork")
    public ApiResponse<SkillDtos.SkillView> fork(@PathVariable Long id) {
        return ApiResponse.ok(skillService.fork(SecurityUtils.currentUserId(), id));
    }

    @PutMapping("/{id}/content")
    public ApiResponse<SkillDtos.SkillDetail> updateContent(@PathVariable Long id,
                                                           @RequestBody SkillDtos.ContentRequest req) {
        return ApiResponse.ok(skillService.updateContent(SecurityUtils.currentUserId(), id,
                req.contentMd(), req.changelog()));
    }

    @DeleteMapping("/{id}/install")
    public ApiResponse<Void> uninstall(@PathVariable Long id) {
        skillService.uninstall(SecurityUtils.currentUserId(), id);
        return ApiResponse.ok();
    }
}
