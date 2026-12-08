package com.soartv.agent;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.util.List;
import java.util.Map;

public final class AgentDtos {

    private AgentDtos() {
    }

    public record HistoryMessage(String role, String content) {
    }

    /**
     * 画布上下文：由前端把当前图压成精简快照传上来，助手只依据这份数据下判断，
     * 不额外读库，避免编辑过程中的中间态和后端不一致。
     */
    public record CanvasSnapshot(List<Map<String, Object>> nodes, List<Map<String, Object>> edges,
                                 List<String> selection) {
    }

    public record ChatRequest(
            @NotNull(message = "缺少画布") Long canvasId,
            @NotBlank(message = "请先写下想让助手做什么") String message,
            List<HistoryMessage> history,
            CanvasSnapshot snapshot) {
    }

    public record ChatResponse(String reply, List<Map<String, Object>> actions, String model, String mode) {
    }

    /** 通用文本补全：3D 导演台的「AI 搭场景」等场景传 system + message，直接拿回文本。 */
    public record CompleteRequest(
            @NotBlank(message = "缺少 system 提示") String system,
            @NotBlank(message = "请先写下描述") String message,
            String modelKey) {
    }

    public record CompleteResponse(String reply, String model) {
    }
}
