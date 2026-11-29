package com.soartv.job;

import com.soartv.common.ApiResponse;
import com.soartv.common.PageResult;
import com.soartv.security.SecurityUtils;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/jobs")
public class JobController {

    private final JobService jobService;

    public JobController(JobService jobService) {
        this.jobService = jobService;
    }

    @PostMapping
    public ApiResponse<JobDtos.JobView> create(@Valid @RequestBody JobDtos.CreateJobRequest req) {
        return ApiResponse.ok(jobService.create(SecurityUtils.currentUserId(), req));
    }

    @GetMapping("/{id}")
    public ApiResponse<JobDtos.JobView> get(@PathVariable Long id) {
        return ApiResponse.ok(jobService.get(SecurityUtils.currentUserId(), id));
    }

    @GetMapping
    public ApiResponse<PageResult<JobDtos.JobView>> list(@RequestParam(required = false) String status,
                                                         @RequestParam(required = false) Long canvasId,
                                                         @RequestParam(defaultValue = "1") long page,
                                                         @RequestParam(defaultValue = "20") long size) {
        return ApiResponse.ok(jobService.list(SecurityUtils.currentUserId(), status, canvasId, page, size));
    }

    public record ClearRequest(Long canvasId) {
    }

    /** 清除已完成（成功/失败/取消）的任务记录，进行中的不动。 */
    @PostMapping("/clear")
    public ApiResponse<java.util.Map<String, Object>> clear(@RequestBody(required = false) ClearRequest req) {
        int removed = jobService.clearFinished(SecurityUtils.currentUserId(),
                req == null ? null : req.canvasId());
        return ApiResponse.ok(java.util.Map.of("removed", removed));
    }

    @PostMapping("/{id}/cancel")
    public ApiResponse<Void> cancel(@PathVariable Long id) {
        jobService.cancel(SecurityUtils.currentUserId(), id);
        return ApiResponse.ok();
    }
}
