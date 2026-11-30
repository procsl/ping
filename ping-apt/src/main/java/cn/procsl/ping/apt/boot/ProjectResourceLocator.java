package cn.procsl.ping.apt.boot;

import javax.annotation.processing.Filer;
import javax.tools.StandardLocation;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/**
 * 定位项目里**已存在的同名文件**(用于合并 / 不覆盖判断)。
 * <p>
 * 查找顺序(项目来源优先):
 * <ol>
 *   <li>模块 `src/main/resources/<name>`(项目自己的资源);</li>
 *   <li>`CLASS_OUTPUT/<name>`(已拷贝到 target/classes);</li>
 *   <li>`SOURCE_OUTPUT/<name>`(已生成);</li>
 *   <li>classpath `/<name>`。</li>
 * </ol>
 */
public final class ProjectResourceLocator {

    private ProjectResourceLocator() {
    }

    /** 找已存在文件内容; 不存在返回 {@link Optional#empty()}。 */
    public static Optional<String> findExisting(Filer filer, MavenProjectInfo info, String name) {
        // 1. 模块 src/main/resources
        if (info != null && info.basedir() != null) {
            Path base = Path.of(info.basedir());
            for (Path candidate : List.of(
                base.resolve("src/main/resources").resolve(name),
                base.resolve(name))) {
                if (Files.isRegularFile(candidate)) {
                    return readFile(candidate);
                }
            }
        }

        // 2/3. Filer 输出位置
        StandardLocation[] locations = {StandardLocation.CLASS_OUTPUT, StandardLocation.SOURCE_OUTPUT};
        for (StandardLocation location : locations) {
            try (InputStream in = filer.getResource(location, "", name).openInputStream()) {
                return Optional.of(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            } catch (IOException | RuntimeException ignored) {
            }
        }

        // 4. classpath
        try (InputStream in = ProjectResourceLocator.class.getClassLoader().getResourceAsStream(name)) {
            if (in != null) {
                return Optional.of(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
        } catch (IOException ignored) {
        }
        return Optional.empty();
    }

    private static Optional<String> readFile(Path path) {
        try {
            return Optional.of(Files.readString(path, StandardCharsets.UTF_8));
        } catch (IOException e) {
            return Optional.empty();
        }
    }

}
