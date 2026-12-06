package com.soartv.cloud.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 内容判重：只有「画面/生成会不一样」的变化才算改动。
 *
 * <p>最要紧的两条：
 * <ul>
 *   <li>视口（滚动/缩放/平移）变化一律不算改动——用户明确要求；</li>
 *   <li>生成状态/进度/时间戳变化不算改动——否则任务跑一轮就多一版快照。</li>
 * </ul>
 */
class SnapshotFingerprintTest {

    private final ObjectMapper mapper = new ObjectMapper();

    private String payload(String viewport, String nodes, String edges) {
        return """
                {"nodes":%s,"edges":%s,"tombstones":{"nodes":[],"edges":[]},"viewport":%s}
                """.formatted(nodes, edges, viewport);
    }

    private String node(String key, double x, double y, String extraData) {
        return """
                {"key":"%s","type":"IMAGE","title":"图","x":%s,"y":%s,"width":320,"height":200,"zIndex":1,
                 "status":"IDLE","data":{"url":"https://cdn/a.png","prompt":"海边","mediaSize":"320x200"%s}}
                """.formatted(key, x, y, extraData == null ? "" : "," + extraData);
    }

    private String graph(String viewport, String... nodes) {
        return payload(viewport, "[" + String.join(",", nodes) + "]", "[]");
    }

    @Test
    void viewportChangesAreNotContentChanges() {
        String a = graph("{\"x\":0,\"y\":0,\"zoom\":1}", node("n1", 10, 10, null));
        String b = graph("{\"x\":-800,\"y\":420,\"zoom\":2.4}", node("n1", 10, 10, null));
        assertEquals(SnapshotFingerprint.of(mapper, a), SnapshotFingerprint.of(mapper, b),
                "平移/缩放不能算改动");
    }

    @Test
    void statusProgressAndTimestampsAreNotContentChanges() {
        String a = payload("{}", "[{\"key\":\"n1\",\"type\":\"VIDEO\",\"x\":1,\"y\":2,\"width\":10,\"height\":10," +
                "\"status\":\"RUNNING\",\"data\":{\"url\":\"u1\",\"progress\":12,\"updatedAt\":100}}]", "[]");
        String b = payload("{}", "[{\"key\":\"n1\",\"type\":\"VIDEO\",\"x\":1,\"y\":2,\"width\":10,\"height\":10," +
                "\"status\":\"DONE\",\"data\":{\"url\":\"u1\",\"progress\":100,\"updatedAt\":999,\"jobId\":7}}]", "[]");
        assertEquals(SnapshotFingerprint.of(mapper, a), SnapshotFingerprint.of(mapper, b),
                "状态/进度/时间戳变化不能算改动");
    }

    @Test
    void addingOrRemovingNodesIsAChange() {
        String one = graph("{}", node("n1", 10, 10, null));
        String two = graph("{}", node("n1", 10, 10, null), node("n2", 40, 40, null));
        assertNotEquals(SnapshotFingerprint.of(mapper, one), SnapshotFingerprint.of(mapper, two));
        assertNotEquals(SnapshotFingerprint.of(mapper, two), SnapshotFingerprint.of(mapper, graph("{}", node("n1", 10, 10, null))),
                "删掉节点必须算改动，否则删除传不到云端");
    }

    @Test
    void movingOrResizingANodeIsAChange() {
        String base = graph("{}", node("n1", 10, 10, null));
        String moved = graph("{}", node("n1", 10.0, 300, null));
        assertNotEquals(SnapshotFingerprint.of(mapper, base), SnapshotFingerprint.of(mapper, moved));
    }

    @Test
    void subPixelJitterIsNotAChange() {
        String a = graph("{}", node("n1", 10.0, 10.0, null));
        String b = graph("{}", node("n1", 10.02, 10.04, null));
        assertEquals(SnapshotFingerprint.of(mapper, a), SnapshotFingerprint.of(mapper, b),
                "拖动产生的亚像素抖动不能算改动");
    }

    @Test
    void contentFieldsAreAChange() {
        String a = graph("{}", node("n1", 10, 10, null));
        String b = graph("{}", node("n1", 10, 10, "\"url\":\"https://cdn/b.png\""));
        assertNotEquals(SnapshotFingerprint.of(mapper, a), SnapshotFingerprint.of(mapper, b));

        String promptChanged = graph("{}", node("n1", 10, 10, "\"prompt\":\"雪山\""));
        assertNotEquals(SnapshotFingerprint.of(mapper, a), SnapshotFingerprint.of(mapper, promptChanged));
    }

    @Test
    void nodeOrderDoesNotMatter() {
        String a = graph("{}", node("n1", 10, 10, null), node("n2", 20, 20, null));
        String b = graph("{}", node("n2", 20, 20, null), node("n1", 10, 10, null));
        assertEquals(SnapshotFingerprint.of(mapper, a), SnapshotFingerprint.of(mapper, b));
    }

    @Test
    void edgesArePartOfContent() {
        String a = payload("{}", "[" + node("n1", 10, 10, null) + "]",
                "[{\"key\":\"e1\",\"source\":\"n1\",\"target\":\"n2\"}]");
        String b = payload("{}", "[" + node("n1", 10, 10, null) + "]",
                "[{\"key\":\"e1\",\"source\":\"n1\",\"target\":\"n3\"}]");
        String removed = payload("{}", "[" + node("n1", 10, 10, null) + "]", "[]");
        assertNotEquals(SnapshotFingerprint.of(mapper, a), SnapshotFingerprint.of(mapper, b));
        assertNotEquals(SnapshotFingerprint.of(mapper, a), SnapshotFingerprint.of(mapper, removed));
    }

    @Test
    void tombstonesArePartOfContent() {
        String a = payload("{}", "[" + node("n1", 10, 10, null) + "]", "[]");
        String b = """
                {"nodes":[%s],"edges":[],"tombstones":{"nodes":["n9"],"edges":[]},"viewport":{}}
                """.formatted(node("n1", 10, 10, null));
        assertNotEquals(SnapshotFingerprint.of(mapper, a), SnapshotFingerprint.of(mapper, b),
                "墓碑变化要算改动，否则删除传播不出去");
    }

    @Test
    void snapshotWrapperWithTextualPayloadWorks() {
        ObjectNode snapshot = mapper.createObjectNode();
        snapshot.put("version", 42);
        snapshot.put("payload", graph("{\"zoom\":3}", node("n1", 10, 10, null)));
        String fromSnapshot = SnapshotFingerprint.ofSnapshot(mapper, snapshot);
        String direct = SnapshotFingerprint.of(mapper, graph("{\"zoom\":3}", node("n1", 10, 10, null)));
        assertEquals(direct, fromSnapshot);
    }

    // ---------- 规范化边界：同内容必须同指纹 ----------

    @Test
    void nestedKeyOrderDoesNotMatter() {
        String a = payload("{}", "[{\"key\":\"n1\",\"type\":\"IMAGE\",\"x\":1,\"y\":2,\"width\":10,\"height\":10," +
                "\"data\":{\"params\":{\"a\":1,\"b\":2},\"references\":[{\"url\":\"u1\",\"type\":\"image\"}]}}]", "[]");
        String b = payload("{}", "[{\"key\":\"n1\",\"type\":\"IMAGE\",\"x\":1,\"y\":2,\"width\":10,\"height\":10," +
                "\"data\":{\"references\":[{\"type\":\"image\",\"url\":\"u1\"}],\"params\":{\"b\":2,\"a\":1}}}]", "[]");
        assertEquals(SnapshotFingerprint.of(mapper, a), SnapshotFingerprint.of(mapper, b),
                "嵌套对象键顺序不同、内容相同，指纹必须一致");
    }

    @Test
    void integerAndDecimalAreTheSameNumber() {
        String a = payload("{}", "[{\"key\":\"n1\",\"type\":\"IMAGE\",\"x\":1,\"y\":2,\"width\":10,\"height\":10," +
                "\"data\":{\"seed\":1,\"scale\":1}}]", "[]");
        String b = payload("{}", "[{\"key\":\"n1\",\"type\":\"IMAGE\",\"x\":1,\"y\":2,\"width\":10,\"height\":10," +
                "\"data\":{\"seed\":1.0,\"scale\":1.0}}]", "[]");
        assertEquals(SnapshotFingerprint.of(mapper, a), SnapshotFingerprint.of(mapper, b),
                "1 与 1.0 是同一个数，指纹必须一致");
    }

    @Test
    void nullFieldIsTreatedAsMissing() {
        String a = payload("{}", "[{\"key\":\"n1\",\"type\":\"IMAGE\",\"x\":1,\"y\":2,\"width\":10,\"height\":10," +
                "\"data\":{\"prompt\":null}}]", "[]");
        String b = payload("{}", "[{\"key\":\"n1\",\"type\":\"IMAGE\",\"x\":1,\"y\":2,\"width\":10,\"height\":10," +
                "\"data\":{}}]", "[]");
        assertEquals(SnapshotFingerprint.of(mapper, a), SnapshotFingerprint.of(mapper, b),
                "null 字段与缺失字段都是「没有内容」，指纹必须一致");
    }

    @Test
    void arrayOrderStillMatters() {
        String a = payload("{}", "[{\"key\":\"n1\",\"type\":\"IMAGE\",\"x\":1,\"y\":2,\"width\":10,\"height\":10," +
                "\"data\":{\"references\":[{\"url\":\"u1\"},{\"url\":\"u2\"}]}}]", "[]");
        String b = payload("{}", "[{\"key\":\"n1\",\"type\":\"IMAGE\",\"x\":1,\"y\":2,\"width\":10,\"height\":10," +
                "\"data\":{\"references\":[{\"url\":\"u2\"},{\"url\":\"u1\"}]}}]", "[]");
        assertNotEquals(SnapshotFingerprint.of(mapper, a), SnapshotFingerprint.of(mapper, b),
                "数组顺序是内容语义（参考素材顺序），不能归一");
    }

    @Test
    void malformedPayloadReturnsNull() {
        assertNull(SnapshotFingerprint.of(mapper, "not-json"));
        assertNull(SnapshotFingerprint.of(mapper, ""));
        assertNull(SnapshotFingerprint.of(mapper, (String) null));
    }
}
