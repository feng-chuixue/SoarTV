package com.soartv.agent;

import com.soartv.common.ApiResponse;
import com.soartv.security.SecurityUtils;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/agent")
public class AgentController {

    private final AgentService agentService;

    public AgentController(AgentService agentService) {
        this.agentService = agentService;
    }

    @PostMapping("/complete")
    public ApiResponse<AgentDtos.CompleteResponse> complete(@Valid @RequestBody AgentDtos.CompleteRequest req) {
        return ApiResponse.ok(agentService.complete(SecurityUtils.currentUserId(), req));
    }

    @PostMapping("/chat")
    public ApiResponse<AgentDtos.ChatResponse> chat(@Valid @RequestBody AgentDtos.ChatRequest req) {
        return ApiResponse.ok(agentService.chat(SecurityUtils.currentUserId(), req));
    }
}
