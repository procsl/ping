package cn.procsl.ping.apt.testing;

import cn.procsl.ping.apt.processor.RepositoryCreatorProcessor;

import javax.annotation.processing.Processor;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * 轻量注解处理测试工具(无额外依赖, 基于 {@link javax.tools.JavaCompiler})。
 * <p>
 * 把字符串源码编译一遍(可指定处理器), 收集诊断 + 生成的源码; 可选再把生成的源码编译一遍验证可编译。
 */
public final class AptTestCompiler {

    private AptTestCompiler() {
    }

    /** 单个源文件。 */
    public record SourceFile(String className, String code) {
        public static SourceFile of(String className, String code) {
            return new SourceFile(className, code);
        }
    }

    /** 编译结果。 */
    public record CompilationResult(
        boolean success,
        List<Diagnostic<? extends JavaFileObject>> diagnostics,
        Map<String, String> generatedSources,
        Path sourceOutputDir,
        Path classOutputDir
    ) {
        public List<Diagnostic<? extends JavaFileObject>> errors() {
            return diagnostics.stream().filter(d -> d.getKind() == Diagnostic.Kind.ERROR).toList();
        }

        public List<Diagnostic<? extends JavaFileObject>> warnings() {
            return diagnostics.stream().filter(d -> d.getKind() == Diagnostic.Kind.WARNING).toList();
        }

        public boolean hasErrorContaining(String fragment) {
            return errors().stream().anyMatch(d -> String.valueOf(d.getMessage(null)).contains(fragment));
        }

        public boolean hasWarningContaining(String fragment) {
            return warnings().stream().anyMatch(d -> String.valueOf(d.getMessage(null)).contains(fragment));
        }

        /** 按生成文件的规范类名(如 {@code a.b.FooRepository})、简单名或相对路径取回生成的源码。 */
        public Optional<String> generatedSource(String qualifiedNameOrPath) {
            String key = qualifiedNameOrPath.replace('.', '/') + ".java";
            if (generatedSources.containsKey(key)) {
                return Optional.of(generatedSources.get(key));
            }
            return generatedSources.entrySet().stream()
                .filter(e -> e.getKey().endsWith(qualifiedNameOrPath))
                .map(Map.Entry::getValue)
                .findFirst();
        }

        /** 把生成的源码再编译一遍(禁用注解处理), 验证生成代码自身可编译。 */
        public boolean generatedSourcesCompile() {
            if (generatedSources.isEmpty()) {
                return true;
            }
            try {
                Path out = Files.createTempDirectory("apt-generated-recompile").resolve("classes");
                List<JavaFileObject> units = new ArrayList<>();
                for (Map.Entry<String, String> e : generatedSources.entrySet()) {
                    units.add(new StringSource(e.getKey(), e.getValue()));
                }
                // 原始类已编译到 classOutputDir, 放上 classpath 供生成代码引用
                String classpath = systemClasspath() + java.io.File.pathSeparator + classOutputDir;
                return runCompiler(units, classpath, out, List.of("-proc:none"));
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    /** 用 {@link RepositoryCreatorProcessor} 编译单个源文件。 */
    public static CompilationResult compileWithRepositoryInterfaceContributor(String className, String source) {
        return compileWithRepositoryInterfaceContributor(Map.of(className, source));
    }

    /** 用 {@link RepositoryCreatorProcessor} 编译多个源文件。 */
    public static CompilationResult compileWithRepositoryInterfaceContributor(Map<String, String> sources) {
        return compile(sources, new RepositoryCreatorProcessor());
    }

    /** 用指定处理器编译多个源文件。 */
    public static CompilationResult compile(Map<String, String> sources, Processor... processors) {
        List<JavaFileObject> units = new ArrayList<>();
        sources.forEach((name, code) -> units.add(new StringSource(name, code)));
        return compile(units, processors);
    }

    private static CompilationResult compile(List<JavaFileObject> units, Processor... processors) {
        try {
            JavaCompiler compiler = requireCompiler();
            Path work = Files.createTempDirectory("apt-test-compile");
            Path classes = work.resolve("classes");
            Path generated = work.resolve("generated");
            Files.createDirectories(classes);
            Files.createDirectories(generated);

            DiagnosticCollector<JavaFileObject> collector = new DiagnosticCollector<>();
            boolean success;
            try (StandardJavaFileManager fileManager =
                     compiler.getStandardFileManager(collector, null, StandardCharsets.UTF_8)) {
                List<String> options = new ArrayList<>(List.of(
                    "-classpath", systemClasspath(),
                    "-d", classes.toString(),
                    "-s", generated.toString(),
                    "-proc:full",
                    "-encoding", "UTF-8"
                ));
                JavaCompiler.CompilationTask task =
                    compiler.getTask(null, fileManager, collector, options, null, units);
                if (processors.length > 0) {
                    task.setProcessors(List.of(processors));
                }
                success = Boolean.TRUE.equals(task.call());
            }

            return new CompilationResult(
                success,
                collector.getDiagnostics(),
                readGeneratedSources(generated),
                generated,
                classes
            );
        } catch (IOException e) {
            throw new IllegalStateException("编译失败", e);
        }
    }

    private static boolean runCompiler(List<JavaFileObject> units, String classpath, Path classes, List<String> extraOptions) {
        try {
            JavaCompiler compiler = requireCompiler();
            Files.createDirectories(classes);
            DiagnosticCollector<JavaFileObject> collector = new DiagnosticCollector<>();
            try (StandardJavaFileManager fileManager =
                     compiler.getStandardFileManager(collector, null, StandardCharsets.UTF_8)) {
                List<String> options = new ArrayList<>(List.of(
                    "-classpath", classpath,
                    "-d", classes.toString(),
                    "-encoding", "UTF-8"
                ));
                options.addAll(extraOptions);
                JavaCompiler.CompilationTask task =
                    compiler.getTask(null, fileManager, collector, options, null, units);
                return Boolean.TRUE.equals(task.call());
            }
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static JavaCompiler requireCompiler() {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new IllegalStateException("需要 JDK(含 javax.tools.JavaCompiler), 当前运行时无法获取");
        }
        return compiler;
    }

    private static String systemClasspath() {
        String cp = System.getProperty("java.class.path");
        return cp == null ? "" : cp;
    }

    private static Map<String, String> readGeneratedSources(Path root) throws IOException {
        Map<String, String> result = new LinkedHashMap<>();
        if (!Files.isDirectory(root)) {
            return result;
        }
        try (Stream<Path> stream = Files.walk(root)) {
            for (Path path : (Iterable<Path>) stream::iterator) {
                if (Files.isRegularFile(path) && isGenerated(path)) {
                    String relative = root.relativize(path).toString().replace('\\', '/');
                    result.put(relative, Files.readString(path, StandardCharsets.UTF_8));
                }
            }
        }
        return result;
    }

    private static boolean isGenerated(Path path) {
        String name = path.getFileName().toString();
        return name.endsWith(".java") || name.endsWith(".properties") || name.endsWith(".xml");
    }

    /** 基于字符串的源文件。 */
    public static final class StringSource extends SimpleJavaFileObject {
        private final String code;

        public StringSource(String classNameOrPath, String code) {
            super(URI.create("string:///" + toPath(classNameOrPath)), Kind.SOURCE);
            this.code = code;
        }

        private static String toPath(String classNameOrPath) {
            if (classNameOrPath.endsWith(".java")) {
                // 已是相对路径(如 com/example/Foo.java)
                return classNameOrPath.replace('\\', '/');
            }
            // 规范名 com.example.Foo -> com/example/Foo.java
            return classNameOrPath.replace('.', '/') + ".java";
        }

        @Override
        public CharSequence getCharContent(boolean ignoreEncodingErrors) {
            return code;
        }
    }

}
