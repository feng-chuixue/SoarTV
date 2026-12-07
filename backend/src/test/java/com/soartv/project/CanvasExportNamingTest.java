package com.soartv.project;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 导出包内的素材文件名：用节点名而不是 URL 里的哈希。
 *
 * <p>用户解压后看到的是 {@code 001-a5464...b.mp4}，按名字根本找不到对应镜头；
 * 改成节点名后是 {@code 办公室吵架.mp4}。
 *
 * <p>AssetRef 是私有内部类，这里用反射只测「节点名清洗」这一段纯逻辑。
 */
class CanvasExportNamingTest {

    private static String sanitize(String name) throws Exception {
        Class<?> cls = Class.forName("com.soartv.project.CanvasExportService$AssetRef");
        Method method = cls.getDeclaredMethod("sanitizeName", String.class);
        method.setAccessible(true);
        return (String) method.invoke(null, name);
    }

    @Test
    void keepsChineseNodeName() throws Exception {
        assertEquals("办公室吵架", sanitize("办公室吵架"));
        assertEquals("角色B 特写", sanitize("  角色B 特写  "));
    }

    @Test
    void stripsPathAndIllegalChars() throws Exception {
        // 路径分隔符和 Windows 非法字符一律替换，避免解压时被当成目录或写入失败
        assertEquals("a_b_c", sanitize("a/b:c"));
        assertEquals("_危险_", sanitize("<危险>"));
        assertFalse(sanitize("x/y").contains("/"));
    }

    @Test
    void emptyOrNullFallsBackToEmpty() throws Exception {
        assertEquals("", sanitize(null));
        assertEquals("", sanitize("   "));
        // 前导点会被去掉：".hidden" 这种在 macOS/Linux 上是隐藏文件
        assertTrue(sanitize("...a").startsWith("a"));
    }
}
