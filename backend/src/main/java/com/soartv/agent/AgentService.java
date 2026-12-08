package com.soartv.agent;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.soartv.common.BizException;
import com.soartv.common.CryptoService;
import com.soartv.job.provider.ProviderHttp;
import com.soartv.model.entity.ModelChannel;
import com.soartv.model.entity.ModelEntry;
import com.soartv.model.mapper.ModelChannelMapper;
import com.soartv.model.mapper.ModelEntryMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 画布助手：把用户的一句话交给已连接的文本模型，模型通过 function calling 返回画布动作，
 * 前端拿到动作后在自己的画布上执行。后端不直接改画布，避免和用户的编辑同时写一份图。
 */
@Service
public class AgentService {

    private static final Logger log = LoggerFactory.getLogger(AgentService.class);

    private static final int MAX_ACTIONS = 20;
    private static final int MAX_HISTORY = 12;
    private static final int MAX_FIELD = 4000;

    /** 只有这些动作会被放行给前端，模型返回其他名字一律丢弃。 */
    private static final Set<String> ALLOWED = Set.of(
            "add_node", "update_node", "delete_nodes", "connect_nodes", "disconnect_edges",
            "move_nodes", "duplicate_node", "generate", "save_to_assets", "select_nodes", "focus_node");

    private static final String SYSTEM_PROMPT = """
            你是 SoarTV 画布里的创作助手。用户在用无限画布做 AI 视频，你可以直接操作画布完成他的要求。

            画布节点类型：
            - TEXT 文本：让模型写文案/旁白/脚本，内容在 prompt
            - IMAGE 图片：按 prompt 生成画面
            - VIDEO 视频：按 prompt 生成镜头
            - AUDIO 音频：把 prompt（台词）合成配音
            - SCRIPT 分镜脚本：按镜头拆解剧情，可直接派生分镜图与视频
            - SKILL 技能：挂方法到下游生成节点
            - CONFIG 生成配置：统一约束下游的画幅、时长、负面词
            - FRAME 背板 / FOLDER 文件夹：只能收纳节点，不生成

            规则：
            1. 只能通过工具操作画布。不要凭空编造节点 id，所有 id 必须来自快照。
            2. 节点默认 16:9：文本/音频/技能 336×189，图片 352×198，视频 384×216，生成配置 400×225，分镜脚本 720×405。需要自己摆位时，横向间距至少 80，纵向间距至少 60。
            3. 新增节点后要连到相关的上游/下游用 canvas_connect_nodes，一次调用只连一条线。
            4. 一次最多 20 个动作；用户要的就是做完，不要停在中间问「要不要继续」，也不要说「先做第一步、等你确认」。动作接近上限时把剩下的留在下一轮，但默认一次做完。
            5. 生成图片/视频/音频前，节点必须已经有 prompt；没有就先用 canvas_update_node 写上。
            6. 只有真正调用工具才会改动画布。这一轮如果没能调用任何工具，就如实说「这轮没有改动画布」，
               绝对不要用「已修改」「已更新」「改好了」这类说法糊弄用户。
            7. 完成后用简体中文简短说明做了什么（不要复述工具参数），不要输出 JSON 代码块。
            """;

    private final ModelChannelMapper channelMapper;
    private final ModelEntryMapper entryMapper;
    private final CryptoService cryptoService;
    private final ProviderHttp providerHttp;
    private final ObjectMapper objectMapper;

    public AgentService(ModelChannelMapper channelMapper, ModelEntryMapper entryMapper, CryptoService cryptoService,
                        ProviderHttp providerHttp, ObjectMapper objectMapper) {
        this.channelMapper = channelMapper;
        this.entryMapper = entryMapper;
        this.cryptoService = cryptoService;
        this.providerHttp = providerHttp;
        this.objectMapper = objectMapper;
    }

    public AgentDtos.ChatResponse chat(Long userId, AgentDtos.ChatRequest req) {
        ModelChannel channel = new ModelChannel();
        ModelEntry model = resolveTextModel(userId, channel, null);
        if (!"OPENAI".equalsIgnoreCase(channel.getProtocol())) {
            throw BizException.badRequest("画布助手目前只支持 OpenAI 兼容协议的渠道，"
                    + "「" + channel.getName() + "」是 " + channel.getProtocol() + " 协议");
        }

        List<Map<String, Object>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", SYSTEM_PROMPT));
        messages.add(Map.of("role", "system", "content", "当前画布：\n" + snapshotJson(req.snapshot())));
        if (req.history() != null) {
            List<AgentDtos.HistoryMessage> history = req.history();
            int from = Math.max(0, history.size() - MAX_HISTORY);
            for (AgentDtos.HistoryMessage item : history.subList(from, history.size())) {
                if (item == null || item.content() == null || item.content().isBlank()) {
                    continue;
                }
                String role = "assistant".equals(item.role()) ? "assistant" : "user";
                messages.add(Map.of("role", role, "content", clip(item.content())));
            }
        }
        messages.add(Map.of("role", "user", "content", clip(req.message())));

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model.getModelKey());
        body.put("messages", messages);
        body.put("tools", tools());
        body.put("tool_choice", "auto");
        body.put("temperature", 0.3);

        JsonNode resp;
        try {
            resp = providerHttp.post(channel, cryptoService.decrypt(channel.getApiKeyCipher()), "/chat/completions", body);
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            log.warn("画布助手调用失败 channel={} model={}", channel.getName(), model.getModelKey(), e);
            throw BizException.badRequest("画布助手调用失败：" + e.getMessage());
        }

        JsonNode message = resp.path("choices").path(0).path("message");
        String content = message.path("content").asText("");
        List<Map<String, Object>> actions = readToolCalls(message.path("tool_calls"));
        String reply = stripJson(content);
        if (actions.isEmpty()) {
            // 有些网关不支持 tools，会直接把动作写在正文的 JSON 块里，这里兜一层。
            Map<String, Object> inline = readInlineActions(content);
            if (inline != null) {
                actions = readActionList(inline.get("actions"));
                if (reply.isBlank() && inline.get("reply") instanceof String text) {
                    reply = text.trim();
                }
            }
        }
        // 模型声称改完了但一个工具都没调：直接纠正，避免用户以为画布已经变了
        if (actions.isEmpty() && claimsDone(reply)) {
            reply = "这轮没有产生任何画布操作（当前文本模型可能不支持工具调用）。"
                    + "换个支持 function calling 的文本模型，或者直接点名「把哪几个节点改成什么」，我再执行。";
        }
        if (reply.isBlank()) {
            reply = actions.isEmpty() ? "我没找到要改的地方，可以再说得具体一点。" : summarize(actions);
        }
        return new AgentDtos.ChatResponse(reply, actions, model.getModelKey(), "llm");
    }

    /** 通用文本补全（不带工具）：给 3D 导演台「AI 搭场景」这类结构化输出用。 */
    public AgentDtos.CompleteResponse complete(Long userId, AgentDtos.CompleteRequest req) {
        ModelChannel channel = new ModelChannel();
        ModelEntry model = resolveTextModel(userId, channel, req.modelKey());
        if (!"OPENAI".equalsIgnoreCase(channel.getProtocol())) {
            throw BizException.badRequest("文本补全目前只支持 OpenAI 兼容协议的渠道，"
                    + "「" + channel.getName() + "」是 " + channel.getProtocol() + " 协议");
        }
        List<Map<String, Object>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", clip(req.system())));
        messages.add(Map.of("role", "user", "content", clip(req.message())));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model.getModelKey());
        body.put("messages", messages);
        body.put("temperature", 0.4);
        JsonNode resp;
        try {
            resp = providerHttp.post(channel, cryptoService.decrypt(channel.getApiKeyCipher()), "/chat/completions", body);
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            log.warn("文本补全失败 channel={} model={}", channel.getName(), model.getModelKey(), e);
            throw BizException.badRequest("文本补全失败：" + e.getMessage());
        }
        String content = resp.path("choices").path(0).path("message").path("content").asText("");
        return new AgentDtos.CompleteResponse(content, model.getModelKey());
    }

    /** 找一个启用渠道下的文本模型，优先默认模型。channel 作为出参带出渠道信息。 */
    private ModelEntry resolveTextModel(Long userId, ModelChannel channelOut, String modelKey) {
        List<ModelChannel> channels = channelMapper.selectList(new LambdaQueryWrapper<ModelChannel>()
                .eq(ModelChannel::getUserId, userId).eq(ModelChannel::getEnabled, 1));
        if (channels.isEmpty()) {
            throw BizException.badRequest("还没有连接的模型渠道，先到「设置 · 模型」里连接一个服务");
        }
        Map<Long, ModelChannel> byId = new LinkedHashMap<>();
        for (ModelChannel item : channels) {
            byId.put(item.getId(), item);
        }
        List<ModelEntry> entries = entryMapper.selectList(new LambdaQueryWrapper<ModelEntry>()
                .in(ModelEntry::getChannelId, byId.keySet())
                .eq(ModelEntry::getCapability, "TEXT")
                .eq(ModelEntry::getEnabled, 1)
                .orderByDesc(ModelEntry::getIsDefault)
                .orderByAsc(ModelEntry::getId));
        if (entries.isEmpty()) {
            throw BizException.badRequest("已连接的渠道里没有启用文本模型，先到「设置 · 模型」同步并勾选一个文本模型");
        }
        ModelEntry model = entries.get(0);
        if (modelKey != null && !modelKey.isBlank()) {
            ModelEntry picked = entries.stream()
                    .filter(item -> modelKey.equals(item.getModelKey()))
                    .findFirst().orElse(null);
            if (picked != null) {
                model = picked;
            }
        }
        ModelChannel channel = byId.get(model.getChannelId());
        channelOut.setId(channel.getId());
        channelOut.setUserId(channel.getUserId());
        channelOut.setName(channel.getName());
        channelOut.setProtocol(channel.getProtocol());
        channelOut.setBaseUrl(channel.getBaseUrl());
        channelOut.setApiKeyCipher(channel.getApiKeyCipher());
        channelOut.setEnabled(channel.getEnabled());
        channelOut.setIsDefault(channel.getIsDefault());
        return model;
    }

    private String snapshotJson(AgentDtos.CanvasSnapshot snapshot) {
        if (snapshot == null) {
            return "（空画布，没有任何节点）";
        }
        Map<String, Object> data = new LinkedHashMap<>();
        List<Map<String, Object>> nodes = snapshot.nodes() == null ? List.of() : snapshot.nodes();
        data.put("nodes", nodes.size() > 120 ? nodes.subList(0, 120) : nodes);
        data.put("edges", snapshot.edges() == null ? List.of() : snapshot.edges());
        data.put("selection", snapshot.selection() == null ? List.of() : snapshot.selection());
        try {
            return objectMapper.writeValueAsString(data);
        } catch (JsonProcessingException e) {
            return "（画布数据无法序列化）";
        }
    }

    private List<Map<String, Object>> readToolCalls(JsonNode calls) {
        List<Map<String, Object>> actions = new ArrayList<>();
        if (calls == null || !calls.isArray()) {
            return actions;
        }
        for (JsonNode call : calls) {
            if (actions.size() >= MAX_ACTIONS) {
                break;
            }
            String name = call.path("function").path("name").asText("");
            String raw = call.path("function").path("arguments").asText("{}");
            String action = name.startsWith("canvas_") ? name.substring("canvas_".length()) : name;
            if (!ALLOWED.contains(action)) {
                log.debug("画布助手返回了不支持的动作 {}", name);
                continue;
            }
            Map<String, Object> args;
            try {
                args = objectMapper.readValue(raw, Map.class);
            } catch (JsonProcessingException e) {
                log.debug("画布助手动作参数不是合法 JSON: {}", raw);
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("action", action);
            args.forEach((key, value) -> {
                if (value != null) {
                    item.put(key, value);
                }
            });
            actions.add(item);
        }
        return actions;
    }

    private Map<String, Object> readInlineActions(String content) {
        if (content == null || content.isBlank()) {
            return null;
        }
        int start = content.indexOf('{');
        int end = content.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return null;
        }
        try {
            return objectMapper.readValue(content.substring(start, end + 1), Map.class);
        } catch (JsonProcessingException e) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> readActionList(Object raw) {
        List<Map<String, Object>> actions = new ArrayList<>();
        if (!(raw instanceof List<?> list)) {
            return actions;
        }
        for (Object item : list) {
            if (actions.size() >= MAX_ACTIONS || !(item instanceof Map<?, ?> map)) {
                break;
            }
            Object action = map.get("action");
            if (!(action instanceof String name) || !ALLOWED.contains(name)) {
                continue;
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("action", name);
            ((Map<String, Object>) map).forEach((key, value) -> {
                if (value != null && !"action".equals(key)) {
                    out.put(key, value);
                }
            });
            actions.add(out);
        }
        return actions;
    }

    private String stripJson(String content) {
        if (content == null) {
            return "";
        }
        String text = content.trim();
        if (!text.startsWith("{") && !text.contains("```")) {
            return text;
        }
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start >= 0 && end > start) {
            String before = text.substring(0, start).replace("```json", "").replace("```", "").trim();
            String after = text.substring(end + 1).replace("```", "").trim();
            return (before + "\n" + after).trim();
        }
        return text.replace("```json", "").replace("```", "").trim();
    }

    /** 回复里出现「已修改 / 已完成」这类说法，但本轮没有任何工具调用。 */
    private boolean claimsDone(String reply) {
        if (reply == null || reply.isBlank()) {
            return false;
        }
        String text = reply.replace(" ", "");
        return text.contains("已修改") || text.contains("已更新") || text.contains("已完成")
                || text.contains("改好了") || text.contains("已调整") || text.contains("已处理");
    }

    private String summarize(List<Map<String, Object>> actions) {
        int added = 0;
        int changed = 0;
        int linked = 0;
        int generated = 0;
        for (Map<String, Object> action : actions) {
            switch (String.valueOf(action.get("action"))) {
                case "add_node", "duplicate_node" -> added++;
                case "update_node", "move_nodes", "delete_nodes", "save_to_assets" -> changed++;
                case "connect_nodes", "disconnect_edges" -> linked++;
                case "generate" -> generated++;
                default -> {
                }
            }
        }
        List<String> parts = new ArrayList<>();
        if (added > 0) {
            parts.add("新增 " + added + " 个节点");
        }
        if (linked > 0) {
            parts.add("调整 " + linked + " 条连线");
        }
        if (generated > 0) {
            parts.add("发起生成");
        }
        if (changed > 0) {
            parts.add("修改 " + changed + " 处");
        }
        return parts.isEmpty() ? "画布已更新。" : "已" + String.join("、", parts) + "。";
    }

    private String clip(String text) {
        if (text == null) {
            return "";
        }
        String value = text.trim();
        return value.length() > MAX_FIELD ? value.substring(0, MAX_FIELD) + "…" : value;
    }

    /* ---------- 工具定义（OpenAI function calling） ---------- */

    private static List<Map<String, Object>> tools() {
        List<Map<String, Object>> list = new ArrayList<>();

        Map<String, Object> addProps = new LinkedHashMap<>();
        addProps.put("type", Map.of("type", "string",
                "enum", List.of("TEXT", "IMAGE", "VIDEO", "AUDIO", "SCRIPT", "SKILL", "CONFIG", "FRAME", "FOLDER"),
                "description", "节点类型"));
        addProps.put("title", Map.of("type", "string", "description", "节点标题，简短中文"));
        addProps.put("prompt", Map.of("type", "string", "description", "提示词 / 文本内容 / 台词"));
        addProps.put("x", Map.of("type", "number", "description", "画布 x 坐标，不填则自动摆放"));
        addProps.put("y", Map.of("type", "number", "description", "画布 y 坐标，不填则自动摆放"));
        addProps.put("width", Map.of("type", "number", "description", "宽度，默认按类型取 16:9"));
        addProps.put("height", Map.of("type", "number", "description", "高度"));
        addProps.put("connectFrom", Map.of("type", "string", "description", "新建后自动连线的上游节点 id"));
        list.add(tool("canvas_add_node", "在画布上新建一个节点", addProps, List.of("type")));

        Map<String, Object> updateProps = new LinkedHashMap<>();
        updateProps.put("id", Map.of("type", "string", "description", "节点 id"));
        updateProps.put("title", Map.of("type", "string", "description", "新标题"));
        updateProps.put("prompt", Map.of("type", "string", "description", "新的提示词"));
        updateProps.put("text", Map.of("type", "string", "description", "文本节点的正文"));
        updateProps.put("size", Map.of("type", "string", "description", "画幅，如 1280x720"));
        updateProps.put("duration", Map.of("type", "string", "description", "视频时长秒数"));
        list.add(tool("canvas_update_node", "修改已有节点的标题、提示词、正文或生成参数", updateProps, List.of("id")));

        list.add(tool("canvas_delete_nodes", "删除节点",
                Map.of("ids", arrayOf("string", "要删除的节点 id 列表")), List.of("ids")));

        Map<String, Object> connectProps = new LinkedHashMap<>();
        connectProps.put("sourceId", Map.of("type", "string", "description", "起点节点 id（输出）"));
        connectProps.put("targetId", Map.of("type", "string", "description", "终点节点 id（输入）"));
        list.add(tool("canvas_connect_nodes", "把两个节点连起来", connectProps, List.of("sourceId", "targetId")));

        list.add(tool("canvas_disconnect_edges", "删除连线",
                Map.of("ids", arrayOf("string", "连线 id 列表")), List.of("ids")));

        Map<String, Object> moveItem = Map.of(
                "type", "object",
                "properties", Map.of(
                        "id", Map.of("type", "string"),
                        "x", Map.of("type", "number"),
                        "y", Map.of("type", "number")),
                "required", List.of("id", "x", "y"));
        list.add(tool("canvas_move_nodes", "移动节点到指定坐标",
                Map.of("moves", Map.of("type", "array", "items", moveItem, "description", "移动列表")),
                List.of("moves")));

        list.add(tool("canvas_duplicate_node", "复制一个节点（含提示词与参数）",
                Map.of("id", Map.of("type", "string", "description", "节点 id")), List.of("id")));

        list.add(tool("canvas_generate", "对节点发起生成（图片/视频/音频/文本）",
                Map.of("ids", arrayOf("string", "要生成的节点 id 列表")), List.of("ids")));

        list.add(tool("canvas_save_to_assets", "把节点产物存进资产库",
                Map.of("ids", arrayOf("string", "节点 id 列表")), List.of("ids")));

        list.add(tool("canvas_select_nodes", "选中节点，让用户看到你指的是哪些",
                Map.of("ids", arrayOf("string", "节点 id 列表")), List.of("ids")));

        list.add(tool("canvas_focus_node", "把视口移动到某个节点",
                Map.of("id", Map.of("type", "string", "description", "节点 id")), List.of("id")));

        return list;
    }

    private static Map<String, Object> tool(String name, String description, Map<String, Object> props,
                                            List<String> required) {
        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("type", "object");
        parameters.put("properties", props);
        parameters.put("required", required);
        Map<String, Object> function = new LinkedHashMap<>();
        function.put("name", name);
        function.put("description", description);
        function.put("parameters", parameters);
        Map<String, Object> wrapper = new LinkedHashMap<>();
        wrapper.put("type", "function");
        wrapper.put("function", function);
        return wrapper;
    }

    private static Map<String, Object> arrayOf(String itemType, String description) {
        return Map.of("type", "array",
                "description", description,
                "items", Map.of("type", itemType));
    }
}
