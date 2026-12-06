package cn.procsl.ping.apt.boot;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.annotation.processing.ProcessingEnvironment;
import javax.tools.StandardLocation;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;

/**
 * 从**被编译模块**提取 Maven 项目/模块属性(无状态)。
 * <p>
 * 纯注解处理器本身看不到 Maven {@code project} 对象, 因此按以下来源合并(前者优先):
 * <ol>
 *   <li>注解处理器 {@code -Akey=value} 选项(如 {@code -Aproject.name=... -Amodule.name=...});</li>
 *   <li>当前模块 {@code pom.xml}(向上逐级查找): {@code name/artifactId/version/groupId/packaging}
 *       + {@code <properties>}; 模块根 = 含 pom.xml 的目录; target/classes 按约定推导; 父 pom 的 groupId 兜底;</li>
 *   <li>构建信息文件 {@code <build.directory>/ping/build-info.properties}
 *       ({@code build-profile-filter.groovy} 在 initialize 阶段写出, 含激活 profile、合并后的 pom properties、
 *       系统属性/环境变量; 见 {@link BuildInfoRepository});</li>
 *   <li>classpath/输出目录上的 {@code META-INF/maven/<groupId>/<artifactId>/pom.properties}
 *       (Maven 打包时写入; 从自身 classloader + CLASS_OUTPUT/SOURCE_OUTPUT/CLASS_PATH 读);</li>
 *   <li>环境变量(由 {@link MavenProjectInfo#resolve} 兜底)。</li>
 * </ol>
 */
public final class MavenProjectInfoProvider {

    /** 判定模块根的 pom 文件名。 */
    public static final String POM_XML = "pom.xml";

    /**
     * 解析当前模块信息。
     *
     * @param element 触发元素(用于 Filer 资源读取定位); 可为 {@code null}
     */
    public MavenProjectInfo resolve(ProcessingEnvironment env, javax.lang.model.element.Element element) {
        Map<String, String> options = env.getOptions() == null ? Map.of() : new HashMap<>(env.getOptions());

        Path basedir = findBasedir(env, options);
        Map<String, String> pom = readPom(basedir);
        Map<String, String> pomProperties = readPomProperties(basedir);

        String artifactId = firstNonBlank(
            options.get("module.name"), options.get("moduleName"), options.get("project.artifactId"),
            options.get("artifactId"), pom.get("artifactId"), null);
        String groupId = firstNonBlank(
            options.get("project.groupId"), options.get("groupId"), pom.get("groupId"), inheritedGroupId(basedir), null);

        // Maven 打包生成的 pom.properties 兜底(此时已知 groupId/artifactId)
        Map<String, String> mavenPkg = readMavenPomProperties(env, element, groupId, artifactId);

        String artifactIdFinal = firstNonBlank(artifactId, mavenPkg.get("artifactId"), null);
        String groupIdFinal = firstNonBlank(groupId, mavenPkg.get("groupId"), null);
        String moduleName = firstNonBlank(options.get("module.name"), options.get("moduleName"), artifactIdFinal, null);
        String projectName = firstNonBlank(
            options.get("project.name"), options.get("projectName"), pom.get("name"), mavenPkg.get("name"),
            artifactIdFinal, null);
        String version = firstNonBlank(
            options.get("project.version"), options.get("version"), pom.get("version"), mavenPkg.get("version"),
            pomProperties.get("revision"), null);
        String packaging = firstNonBlank(options.get("project.packaging"), pom.get("packaging"), "jar");

        String basedirStr = basedir == null ? null : basedir.toAbsolutePath().normalize().toString();
        String defaultBuild = basedirStr == null ? null : basedirStr + java.io.File.separator + "target";
        String buildDirectory = firstNonBlank(options.get("project.build.directory"), options.get("build.directory"),
            defaultBuild, null);
        String outputDirectory = firstNonBlank(options.get("project.build.outputDirectory"), options.get("output.directory"),
            buildDirectory == null ? null : buildDirectory + java.io.File.separator + "classes", null);
        String finalName = firstNonBlank(options.get("project.build.finalName"),
            artifactIdFinal == null ? null : artifactIdFinal + (version == null ? "" : "-" + version), null);

        // 构建信息(groovy 在 initialize 阶段写出, 按模块隔离); 供 resolve() 作为标准字段之后的兜底
        Map<String, String> buildInfo = BuildInfoRepository.load(
            buildDirectory == null ? null : Path.of(buildDirectory));

        // pom <properties>; -A 选项优先(由 resolve() 处理), 这里只放 pom
        return new MavenProjectInfo(
            projectName, moduleName, artifactIdFinal, groupIdFinal, version, basedirStr, packaging,
            buildDirectory, outputDirectory, finalName, pomProperties, options, buildInfo);
    }

    /**
     * 模块根目录推导:
     * <ol>
     *   <li>{@code -A} 指定(project.basedir/basedir/maven.basedir/project.root/module.basedir);</li>
     *   <li>**Filer 输出目录反推**: CLASS_OUTPUT=`<module>/target/classes`,
     *       SOURCE_OUTPUT=`<module>/target/generated-sources/...` -> 向上找含 pom.xml 的目录(**当前模块**, 而非 reactor 根);</li>
     *   <li>{@code basedir}/{@code project.basedir} 系统属性 / {@code user.dir}(向上找 pom.xml)。</li>
     * </ol>
     */
    private Path findBasedir(ProcessingEnvironment env, Map<String, String> options) {
        // 1. -A 显式
        for (String key : new String[]{"project.basedir", "basedir", "maven.basedir", "project.root", "module.basedir"}) {
            String v = options.get(key);
            if (v != null && !v.isBlank()) {
                Path p = Path.of(v).toAbsolutePath().normalize();
                if (Files.isDirectory(p)) return p;
            }
        }

        // 2. Filer 输出目录反推当前模块
        try {
            java.util.List<Path> outputs = new java.util.ArrayList<>();
            OutputWriter.resolveLocationDir(env.getFiler(), javax.tools.StandardLocation.CLASS_OUTPUT).ifPresent(outputs::add);
            OutputWriter.resolveLocationDir(env.getFiler(), javax.tools.StandardLocation.SOURCE_OUTPUT).ifPresent(outputs::add);
            for (Path out : outputs) {
                Path moduleRoot = findPomUpward(out);
                if (moduleRoot != null) return moduleRoot;
            }
        } catch (RuntimeException ignored) {
        }

        // 3. 系统属性 / 工作目录
        String sys = firstNonBlank(System.getProperty("project.basedir"), System.getProperty("basedir"),
            System.getProperty("maven.multiModuleProjectDirectory"), System.getProperty("user.dir"), null);
        if (sys == null) return null;
        Path start = Path.of(sys).toAbsolutePath().normalize();
        Path found = findPomUpward(start);
        return found != null ? found : start;
    }

    /** 从某目录向上找第一个含 pom.xml 的目录。 */
    private Path findPomUpward(Path start) {
        Path cur = start;
        while (cur != null) {
            if (Files.isRegularFile(cur.resolve(POM_XML))) return cur;
            cur = cur.getParent();
        }
        return null;
    }

    /** 解析 pom.xml 提取标准字段。 */
    private Map<String, String> readPom(Path basedir) {
        Map<String, String> result = new HashMap<>();
        Element project = readPomDocument(basedir);
        if (project == null) return result;
        put(result, "artifactId", childText(project, "artifactId"));
        put(result, "name", childText(project, "name"));
        // version/groupId 未在当前 pom 声明时, 继承 <parent>
        Element parent = firstChildElement(project, "parent");
        String ownVersion = childText(project, "version");
        String ownGroupId = childText(project, "groupId");
        put(result, "version", ownVersion != null ? ownVersion : (parent == null ? null : childText(parent, "version")));
        put(result, "groupId", ownGroupId != null ? ownGroupId : (parent == null ? null : childText(parent, "groupId")));
        put(result, "packaging", childText(project, "packaging"));
        return result;
    }

    /** pom {@code <properties>} → key/value。 */
    private Map<String, String> readPomProperties(Path basedir) {
        Map<String, String> result = new HashMap<>();
        Element project = readPomDocument(basedir);
        if (project == null) return result;
        Element props = firstChildElement(project, "properties");
        if (props != null) {
            NodeList children = props.getChildNodes();
            for (int i = 0; i < children.getLength(); i++) {
                Node node = children.item(i);
                if (node.getNodeType() != Node.ELEMENT_NODE) continue;
                String name = node.getNodeName();
                String text = trim(node.getTextContent());
                if (name != null && !name.isBlank() && text != null) result.put(name, text);
            }
        }
        return result;
    }

    /** 父 pom 的 groupId 兜底(<parent><groupId>)。 */
    private String inheritedGroupId(Path basedir) {
        Element project = readPomDocument(basedir);
        if (project == null) return null;
        Element parent = firstChildElement(project, "parent");
        return parent == null ? null : childText(parent, "groupId");
    }

    private Element readPomDocument(Path basedir) {
        if (basedir == null) return null;
        Path pom = basedir.resolve(POM_XML);
        if (!Files.isRegularFile(pom)) return null;
        Document doc = parseXml(pom);
        return doc == null ? null : doc.getDocumentElement();
    }

    /**
     * 读 Maven 打包生成的 {@code META-INF/maven/<g>/<a>/pom.properties}。
     * 无法列目录, 用已知 groupId/artifactId 定位; 先查自身 classloader, 再查 Filer 各输出位置。
     */
    private Map<String, String> readMavenPomProperties(ProcessingEnvironment env,
                                                       javax.lang.model.element.Element element,
                                                       String groupId, String artifactId) {
        Map<String, String> result = new HashMap<>();
        if (artifactId == null) return result;
        String pkg = groupId == null ? artifactId : groupId + "/" + artifactId;
        String resource = "META-INF/maven/" + pkg + "/pom.properties";

        // 1. 自身 classloader(处理器 classpath / 已输出资源)
        readPropertiesInto(result, MavenProjectInfoProvider.class.getClassLoader().getResourceAsStream(resource));
        if (!result.isEmpty()) return result;

        // 2. Filer 位置
        StandardLocation[] locations = {StandardLocation.CLASS_OUTPUT, StandardLocation.SOURCE_OUTPUT, StandardLocation.CLASS_PATH};
        for (StandardLocation location : locations) {
            try (InputStream in = env.getFiler().getResource(location, "", resource).openInputStream()) {
                readPropertiesInto(result, in);
                if (!result.isEmpty()) return result;
            } catch (IOException | RuntimeException ignored) {
            }
        }
        return result;
    }

    private void readPropertiesInto(Map<String, String> target, InputStream in) {
        if (in == null) return;
        try (in) {
            Properties p = new Properties();
            p.load(new java.io.InputStreamReader(in, StandardCharsets.UTF_8));
            for (String name : p.stringPropertyNames()) target.putIfAbsent(name, p.getProperty(name));
        } catch (IOException ignored) {
        }
    }

    private Document parseXml(Path pom) {
        try (InputStream in = Files.newInputStream(pom)) {
            var factory = javax.xml.parsers.DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(false);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true); // 防 XXE
            factory.setExpandEntityReferences(false);
            return factory.newDocumentBuilder().parse(in);
        } catch (Exception e) {
            return null;
        }
    }

    private static Element firstChildElement(Element parent, String name) {
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node node = children.item(i);
            if (node.getNodeType() == Node.ELEMENT_NODE && name.equals(node.getNodeName())) return (Element) node;
        }
        return null;
    }

    private static String childText(Element parent, String name) {
        Element child = firstChildElement(parent, name);
        return child == null ? null : trim(child.getTextContent());
    }

    private static String trim(String t) {
        return t == null ? null : t.trim();
    }

    private static void put(Map<String, String> map, String key, String value) {
        if (value != null && !value.isBlank()) map.put(key, value);
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) return v.trim();
        }
        return null;
    }

}
