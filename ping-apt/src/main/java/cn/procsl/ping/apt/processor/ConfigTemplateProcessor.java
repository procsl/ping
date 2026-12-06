package cn.procsl.ping.apt.processor;

import cn.procsl.ping.apt.config.MavenProjectInfo;
import cn.procsl.ping.apt.config.MavenProjectInfoResolver;
import cn.procsl.ping.apt.config.OutputWriter;
import cn.procsl.ping.apt.config.PropertiesMerger;
import cn.procsl.ping.apt.config.ProjectResourceLocator;
import cn.procsl.ping.apt.config.TemplateRenderer;
import cn.procsl.ping.apt.config.TemplateSource;
import com.google.auto.service.AutoService;

import javax.annotation.processing.AbstractProcessor;
import javax.annotation.processing.ProcessingEnvironment;
import javax.annotation.processing.Processor;
import javax.annotation.processing.RoundEnvironment;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.Element;
import javax.lang.model.element.TypeElement;
import javax.tools.Diagnostic;
import javax.tools.StandardLocation;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 基于 {@code @SpringBootApplication} 的配置模板注解处理器。
 * <p>
 * 编译时在 `@SpringBootApplication` 标注的模块上触发: 从**配置模板**(`META-INF/ping/templates`,
 * ping-apt 内置 + 模块覆盖 + `-AtemplateDir`)渲染出 `application.properties`、`logback.xml` 等,
 * **插入 Maven 项目属性**(项目名称 `project.name`, 模块名称 `module.name`, artifactId,
 * version, basedir, ...), 输出到 `SOURCE_OUTPUT` 并镜像 `CLASS_OUTPUT`(**编译后进入 jar**)。
 * <p>
 * **profile 匹配**: 文件名形如 `application-<profile>.properties` 的模板, 只有当该 profile
 * 出现在构建信息(或 `-AactiveProfiles`)的激活列表里才处理, 否则跳过; 无 profile 后缀的模板无条件处理。
 * <p>
 * **合并**(仅限同一文件名):
 * <ul>
 *   <li>`*.properties`: 键级合并; 项目已有同名文件**优先**("以项目中的为准"), 原样保留 + 补充模板缺失键;</li>
 *   <li>`*.xml`(如 `logback.xml`): 项目已有同名文件则**不覆盖**(跳过生成)。</li>
 * </ul>
 * 返回 `false`, 不阻止其它处理器。
 * <p>
 * 占位符语法 `${key}` + `@key@`; 未知 key 原样保留。
 */
@AutoService(Processor.class)
public class ConfigTemplateProcessor extends AbstractProcessor {

    /** Spring Boot 启动注解规范名(ping-apt 不依赖 spring-boot, 按名匹配)。 */
    public static final String SPRING_BOOT_APPLICATION = "org.springframework.boot.autoconfigure.SpringBootApplication";

    /** 支持的 {@code -A} 选项(JDK 不支持 '*', 需具体键名)。 */
    public static final Set<String> SUPPORTED_OPTIONS = Set.of(
        "templateDir", "ping.template.dir", "ping.templates.dir",
        "outputLocation", "ping.outputLocation", "mirrorClassOutput", "ping.mirrorClassOutput",
        "merge", "ping.merge",
        "activeProfiles", "ping.active.profiles",
        "project.name", "projectName", "module.name", "moduleName",
        "project.artifactId", "artifactId", "project.groupId", "groupId",
        "project.version", "version", "project.basedir", "basedir", "maven.basedir", "project.build.directory"
    );

    private boolean generated = false;

    @Override
    public synchronized void init(ProcessingEnvironment processingEnv) {
        super.init(processingEnv);
    }

    @Override
    public Set<String> getSupportedAnnotationTypes() {
        return Set.of(SPRING_BOOT_APPLICATION);
    }

    @Override
    public Set<String> getSupportedOptions() {
        // 接受哪些 -A 选项; JDK 不支持 '*', 用具体键名。@SupportedOptions 同步声明
        return SUPPORTED_OPTIONS;
    }

    @Override
    public SourceVersion getSupportedSourceVersion() {
        return SourceVersion.latestSupported();
    }

    @Override
    public synchronized boolean process(Set<? extends TypeElement> annotations, RoundEnvironment roundEnv) {
        if (roundEnv.processingOver()) {
            return false;
        }
        if (generated) {
            return false; // 每个模块只生成一次
        }

        TypeElement springBootApplication = processingEnv.getElementUtils().getTypeElement(SPRING_BOOT_APPLICATION);
        Set<? extends Element> apps = springBootApplication == null
            ? Set.of()
            : roundEnv.getElementsAnnotatedWith(springBootApplication);
        if (apps.isEmpty()) {
            return false;
        }

        generated = true;
        Element trigger = apps.iterator().next();

        try {
            generate(processingEnv, trigger);
        } catch (RuntimeException e) {
            processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR,
                "ping-apt 生成配置失败: " + e.getClass().getSimpleName() + ": " + e.getMessage(), trigger);
        }
        return false; // 不宣称已处理, 不阻止其它处理器
    }

    private void generate(ProcessingEnvironment env, Element trigger) {
        MavenProjectInfoResolver provider = new MavenProjectInfoResolver();
        MavenProjectInfo info = provider.resolve(env, trigger);

        boolean mirrorClassOutput = !"false".equalsIgnoreCase(
            env.getOptions().getOrDefault("mirrorClassOutput",
                env.getOptions().getOrDefault("ping.mirrorClassOutput", "true")));
        boolean merge = !"false".equalsIgnoreCase(
            env.getOptions().getOrDefault("merge", env.getOptions().getOrDefault("ping.merge", "true")));

        String templateDirOption = firstNonNull(
            env.getOptions().get("templateDir"),
            env.getOptions().get("ping.template.dir"),
            env.getOptions().get("ping.templates.dir"));

        // profile 匹配: -A 选项优先, 否则读构建信息文件里的 active.profiles
        String activeProfilesOption = firstNonNull(
            env.getOptions().get("activeProfiles"),
            env.getOptions().get("ping.active.profiles"));
        Set<String> activeProfiles = resolveActiveProfiles(info, activeProfilesOption);

        Path moduleBasedir = info.basedir() == null ? null : Path.of(info.basedir());
        List<Path> classOutputDirs = new ArrayList<>();
        OutputWriter.resolveLocationDir(env.getFiler(), StandardLocation.CLASS_OUTPUT).ifPresent(classOutputDirs::add);
        OutputWriter.resolveLocationDir(env.getFiler(), StandardLocation.SOURCE_OUTPUT).ifPresent(classOutputDirs::add);

        TemplateSource repo = new TemplateSource();
        List<TemplateSource.Template> templates = repo.discover(templateDirOption, moduleBasedir, classOutputDirs);

        if (templates.isEmpty()) {
            env.getMessager().printMessage(Diagnostic.Kind.NOTE, "ping-apt 未发现任何配置模板");
            return;
        }

        java.util.function.Function<String, String> resolver = key -> {
            String v = info.resolve(key);
            return v; // null -> 原样保留
        };

        for (TemplateSource.Template template : templates) {
            Optional<String> profile = profileOf(template.name());
            if (profile.isPresent() && !activeProfiles.contains(profile.get())) {
                env.getMessager().printMessage(Diagnostic.Kind.NOTE,
                    "ping-apt 跳过模板 " + template.name() + "(profile 未激活: " + profile.get() + ")", trigger);
                continue;
            }

            String outputName = TemplateRenderer.render(template.name(), resolver);
            String rendered = TemplateRenderer.render(template.content(), resolver);

            Optional<String> existing = ProjectResourceLocator.findExisting(env.getFiler(), info, outputName);

            String content;
            if (template.kind() == TemplateSource.Template.Kind.PROPERTIES) {
                // *.properties: 键级合并; 项目已有同名文件优先
                content = merge ? PropertiesMerger.merge(existing.orElse(null), rendered) : rendered;
            } else {
                // *.xml (如 logback.xml): 项目已有同名文件则不覆盖
                if (existing.isPresent()) {
                    env.getMessager().printMessage(Diagnostic.Kind.NOTE,
                        "ping-apt 跳过生成 " + outputName + "(项目已有同名文件, 不覆盖)", trigger);
                    continue;
                }
                content = rendered;
            }

            OutputWriter.write(env, outputName, content, mirrorClassOutput);
            env.getMessager().printMessage(Diagnostic.Kind.NOTE, "ping-apt 生成配置: " + outputName, trigger);
        }
    }

    /** 激活 profile 集合: -A 选项 > 构建信息(active.profiles) > 空。 */
    private static Set<String> resolveActiveProfiles(MavenProjectInfo info, String option) {
        String raw = option != null ? option : info.resolve("active.profiles");
        if (raw == null || raw.isBlank()) {
            return Set.of();
        }
        Set<String> result = new LinkedHashSet<>();
        for (String part : raw.split(",")) {
            String profile = part.strip();
            if (!profile.isEmpty()) {
                result.add(profile);
            }
        }
        return result;
    }

    /**
     * 从模板文件名提取 profile: {@code application-<profile>.properties} -> {@code <profile>};
     * 其它文件名(如 {@code application.properties}、{@code logback.xml})返回 {@code empty} 表示无条件处理。
     */
    private static Optional<String> profileOf(String templateName) {
        String prefix = "application-";
        String suffix = ".properties";
        if (!templateName.startsWith(prefix) || !templateName.endsWith(suffix)) {
            return Optional.empty();
        }
        String middle = templateName.substring(prefix.length(), templateName.length() - suffix.length());
        if (middle.isBlank() || middle.contains("/") || middle.contains("\\")) {
            return Optional.empty();
        }
        return Optional.of(middle);
    }

    private static String firstNonNull(String... values) {
        for (String v : values) {
            if (v != null) return v;
        }
        return null;
    }

}
