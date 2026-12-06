package cn.procsl.ping.apt.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** {@link BuildInfoLoader} 单元测试。 */
class BuildInfoLoaderTest {

    @Test
    void 读取构建信息文件(@TempDir Path tmp) throws IOException {
        Path buildDir = tmp.resolve("target");
        Path file = buildDir.resolve(BuildInfoLoader.RELATIVE_PATH);
        Files.createDirectories(file.getParent());
        Files.writeString(file, "active.profiles=h2,openapi\ndatabase.type=h2\nsys.java.version=25\n");

        var info = BuildInfoLoader.load(buildDir);
        assertEquals("h2,openapi", info.get("active.profiles"));
        assertEquals("h2", info.get("database.type"));
        assertEquals("25", info.get("sys.java.version"));
    }

    @Test
    void 文件不存在返回空Map(@TempDir Path tmp) {
        assertTrue(BuildInfoLoader.load(tmp.resolve("target")).isEmpty());
        assertTrue(BuildInfoLoader.load(null).isEmpty());
    }

    @Test
    void 路径固定(@TempDir Path tmp) {
        assertEquals(tmp.resolve("target").resolve("ping/build-info.properties"),
            BuildInfoLoader.resolvePath(tmp.resolve("target")));
    }

}
