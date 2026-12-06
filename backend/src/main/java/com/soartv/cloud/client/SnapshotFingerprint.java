package com.soartv.cloud.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * 快照内容指纹：判断「这次保存到底有没有改画布」。
 *
 * <p>为什么不用版本号：{@code canvas.version} 是本地写库次数，云端对齐、拉取覆盖、
 * 自动融合、恢复历史版本都会 bump 它，但内容可能一字未变。用版本号判断「有改动才推」，
 * 结果是内部落库也产出新快照（线上出现过 363/364 两版 payload 逐字节相同的现场）。
 *
 * <p>这里只把「画面/生成会不一样」的部分规范化后哈希：
 * <ul>
 *   <li>节点：key / type / title / 位置 / 尺寸 / 层级 + data（剔除过程量与 UI 状态）；</li>
 *   <li>连线：key / source / target / handle / label / data；</li>
 *   <li>墓碑：删过的节点、连线 key（排序去重，删除能否传播要算内容）；</li>
 *   <li><b>视口不参与</b>：滚动、缩放只记位置，不算内容改动（用户明确要求）。</li>
 * </ul>
 *
 * <p>两个指纹相等 = 画布内容一致；推送端据此跳过，不再产生「内容相同的相邻版本」。
 * 计算失败（payload 不是合法 JSON 等）返回 {@code null}，调用方按「无法判断」处理，
 * 走原来的推送路径，宁可多推一版也不静默丢改动。
 */
public final class SnapshotFingerprint {

    /**
     * 过程量与 UI 状态：变了不代表画布内容变了。
     *
     * <p>与前端 {@code SYNC_SKIP} 保持一致，另外补上 {@code uploaded}（是否已上云）与
     * {@code promptOpen}（面板展开）这类纯状态字段——真上云时 {@code url} 会变，
     * 由 url 负责表达内容差异。
     */
    private static final Set<String> IGNORED_DATA_KEYS = Set.of(
            "updatedAt", "updatedBy",
            "status", "progress", "error", "jobId", "genStage",
            "promptOpen", "selected", "collapsed", "uploaded");

    private SnapshotFingerprint() {
    }

    /** 整图 payload（JSON 字符串）的指纹；解析失败返回 null。 */
    public static String of(ObjectMapper mapper, String payload) {
        if (payload == null || payload.isBlank()) {
            return null;
        }
        try {
            return of(mapper, mapper.readTree(payload));
        } catch (Exception ex) {
            return null;
        }
    }

    /** 整图 payload（已解析）的指纹；结构不对返回 null。 */
    public static String of(ObjectMapper mapper, JsonNode payload) {
        if (payload == null || payload.isMissingNode() || payload.isNull()) {
            return null;
        }
        try {
            ObjectNode normalized = mapper.createObjectNode();
            normalized.set("nodes", normalizeNodes(mapper, payload.path("nodes")));
            normalized.set("edges", normalizeEdges(mapper, payload.path("edges")));
            normalized.set("tombstones", normalizeTombstones(mapper, payload.path("tombstones")));
            // viewport 刻意不参与：滚动 / 缩放 / 平移从来不算内容改动
            return sha256(mapper.writeValueAsString(normalized));
        } catch (Exception ex) {
            return null;
        }
    }

    /**
     * 节点级内容指纹：融合时判断「这个节点到底是谁改的」，只比真正会改变画面的部分
     * （key/type/title/位置/尺寸/层级 + data 剔除过程量）。
     */
    public static String ofNode(ObjectMapper mapper, JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        try {
            return sha256(mapper.writeValueAsString(normalizeNode(mapper, node)));
        } catch (Exception ex) {
            return null;
        }
    }

    /** 节点（任意 POJO / Map）的内容指纹。 */
    public static String ofNode(ObjectMapper mapper, Object node) {
        return ofNode(mapper, node == null ? null : mapper.valueToTree(node));
    }

    /**
     * 节点级内容指纹基线：节点 key → 节点内容指纹（相对上次成功同步）。
     *
     * <p>整图指纹落在 {@code canvas.content_hash}；这张表只解决「融合时这个节点是谁改的」，
     * 所以只存节点，不重复存整图。payload 解析失败返回 {@code null}（调用方按「无基线」处理）。
     */
    public static Map<String, String> nodeBaselineOf(ObjectMapper mapper, String payload) {
        if (payload == null || payload.isBlank()) {
            return null;
        }
        try {
            JsonNode root = mapper.readTree(payload);
            Map<String, String> base = new java.util.TreeMap<>();
            JsonNode nodes = root.path("nodes");
            if (nodes.isArray()) {
                for (JsonNode node : nodes) {
                    String key = text(node, "key");
                    String fingerprint = ofNode(mapper, node);
                    if (!key.isEmpty() && fingerprint != null) {
                        base.put(key, fingerprint);
                    }
                }
            }
            return base;
        } catch (Exception ex) {
            return null;
        }
    }

    /** 云端最新快照对象（含 payload 字段，payload 可能是字符串或对象）的指纹。 */
    public static String ofSnapshot(ObjectMapper mapper, JsonNode snapshot) {
        if (snapshot == null || snapshot.isMissingNode() || snapshot.isNull()) {
            return null;
        }
        JsonNode payload = snapshot.path("payload");
        if (payload.isTextual()) {
            return of(mapper, payload.asText());
        }
        if (payload.isObject()) {
            return of(mapper, payload);
        }
        return null;
    }

    private static ArrayNode normalizeNodes(ObjectMapper mapper, JsonNode nodes) {
        List<JsonNode> items = new ArrayList<>();
        if (nodes != null && nodes.isArray()) {
            for (JsonNode node : nodes) {
                items.add(normalizeNode(mapper, node));
            }
        }
        return toSortedArray(mapper, items);
    }

    /** 单个节点的规范化形态：结构与内容都在，过程量不在。 */
    private static JsonNode normalizeNode(ObjectMapper mapper, JsonNode node) {
        ObjectNode item = mapper.createObjectNode();
        item.put("key", text(node, "key"));
        item.put("type", text(node, "type"));
        item.put("title", text(node, "title"));
        // 位置/尺寸：四舍五入到 0.1 / 1，拖动产生的亚像素抖动不该算改动
        item.put("x", Math.round(node.path("x").asDouble() * 10));
        item.put("y", Math.round(node.path("y").asDouble() * 10));
        item.put("w", Math.round(node.path("width").asDouble()));
        item.put("h", Math.round(node.path("height").asDouble()));
        item.put("z", node.path("zIndex").asInt());
        item.set("data", cleanData(mapper, node.path("data")));
        return item;
    }

    private static ArrayNode normalizeEdges(ObjectMapper mapper, JsonNode edges) {
        List<JsonNode> items = new ArrayList<>();
        if (edges != null && edges.isArray()) {
            for (JsonNode edge : edges) {
                ObjectNode item = mapper.createObjectNode();
                item.put("key", text(edge, "key"));
                item.put("source", text(edge, "source"));
                item.put("target", text(edge, "target"));
                item.put("sh", text(edge, "sourceHandle"));
                item.put("th", text(edge, "targetHandle"));
                item.put("label", text(edge, "label"));
                item.set("data", cleanData(mapper, edge.path("data")));
                items.add(item);
            }
        }
        return toSortedArray(mapper, items);
    }

    private static ObjectNode normalizeTombstones(ObjectMapper mapper, JsonNode tombstones) {
        ObjectNode result = mapper.createObjectNode();
        if (tombstones == null || !tombstones.isObject()) {
            return result;
        }
        for (String kind : List.of("nodes", "edges")) {
            Set<String> keys = new TreeSet<>();
            JsonNode array = tombstones.path(kind);
            if (array.isArray()) {
                for (JsonNode value : array) {
                    if (value != null && !value.isNull()) {
                        keys.add(value.asText(""));
                    }
                }
            }
            ArrayNode sorted = mapper.createArrayNode();
            keys.forEach(sorted::add);
            result.set(kind, sorted);
        }
        return result;
    }

    /** 节点内容：剔除过程量 / UI 状态，字段（含嵌套层）递归规范化。 */
    private static JsonNode cleanData(ObjectMapper mapper, JsonNode data) {
        if (data == null || data.isMissingNode() || data.isNull()) {
            return mapper.createObjectNode();
        }
        if (!data.isObject()) {
            // 老数据可能是字符串：原样参与比较，至少能反映变化
            ObjectNode raw = mapper.createObjectNode();
            raw.set("raw", canonical(mapper, data));
            return raw;
        }
        ObjectNode cleaned = (ObjectNode) canonical(mapper, data);
        // 只剔顶层的字段：references[] / params{} 里的同名字段是内容，不能跟着剔
        IGNORED_DATA_KEYS.forEach(cleaned::remove);
        return cleaned;
    }

    /**
     * 规范化任意 JSON 值，保证「同一份内容 → 同一串字节」：
     * <ul>
     *   <li>对象键递归排序——数据库 JSON、不同端序列化的键顺序不保证一致；</li>
     *   <li>整数值的浮点写法归一（{@code 1.0 → 1}）——{@code 1} 和 {@code 1.0} 是同一个数；</li>
     *   <li>对象里的 null 视为缺失（丢弃）——{@code {"prompt":null}} 与 {@code {}} 都是「没有提示词」；</li>
     *   <li>数组保持原顺序——references / versions 的顺序是内容语义的一部分。</li>
     * </ul>
     */
    private static JsonNode canonical(ObjectMapper mapper, JsonNode value) {
        if (value == null || value.isNull()) {
            return null;
        }
        if (value.isObject()) {
            ObjectNode out = mapper.createObjectNode();
            List<String> keys = new ArrayList<>();
            value.fieldNames().forEachRemaining(keys::add);
            keys.sort(String::compareTo);
            for (String key : keys) {
                JsonNode normalized = canonical(mapper, value.get(key));
                if (normalized != null) {
                    out.set(key, normalized);
                }
            }
            return out;
        }
        if (value.isArray()) {
            ArrayNode out = mapper.createArrayNode();
            for (JsonNode child : value) {
                JsonNode normalized = canonical(mapper, child);
                out.add(normalized == null ? mapper.nullNode() : normalized);
            }
            return out;
        }
        if (value.isNumber() && !value.isIntegralNumber()) {
            double number = value.asDouble();
            if (Double.isFinite(number) && number == Math.rint(number) && Math.abs(number) < 1e15) {
                return mapper.getNodeFactory().numberNode((long) number);
            }
        }
        return value;
    }

    private static ArrayNode toSortedArray(ObjectMapper mapper, List<JsonNode> items) {
        items.sort((a, b) -> a.path("key").asText("").compareTo(b.path("key").asText("")));
        ArrayNode array = mapper.createArrayNode();
        items.forEach(array::add);
        return array;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isMissingNode() || value.isNull() ? "" : value.asText("");
    }

    private static String sha256(String value) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] hash = digest.digest(value.getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(hash).substring(0, 16);
    }
}
