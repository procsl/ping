package cn.procsl.ping.apt.repository;

import cn.procsl.ping.apt.support.AnnotationProcessingUtils;
import cn.procsl.ping.apt.support.JavaSourceWriter;
import cn.procsl.ping.apt.support.ComposableAnnotationValueVisitor;
import cn.procsl.ping.apt.support.ComposableElementVisitor;
import cn.procsl.ping.apt.support.ComposableTypeVisitor;
import com.squareup.javapoet.AnnotationSpec;
import com.squareup.javapoet.ClassName;
import com.squareup.javapoet.CodeBlock;
import com.squareup.javapoet.TypeSpec;

import javax.annotation.processing.ProcessingEnvironment;
import javax.annotation.processing.RoundEnvironment;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.AnnotationValue;
import javax.lang.model.element.Element;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.Elements;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

import static cn.procsl.ping.apt.support.ComposableAnnotationValueVisitor.ofVisitArray;
import static cn.procsl.ping.apt.support.ComposableTypeVisitor.ofVisitDeclared;
import static javax.tools.Diagnostic.Kind.ERROR;
import static javax.tools.Diagnostic.Kind.WARNING;

/**
 * 处理 {@code cn.procsl.ping.boot.jpa.support.RepositoryCreator} 注解的 {@link AnnotatedElementHandler}。
 * <p>
 * 为标注的实体生成一个 Spring Data JPA Repository 接口。
 * <p>
 * 相比原实现修复的 case:
 * <ul>
 *   <li>{@code @Indexed} 条件判断**反转**(原代码在类不存在时才添加);</li>
 *   <li>类存在性检查不再用 {@code Class.forName}(检查的是处理器 classloader),
 *       改用 {@link Elements#getTypeElement(CharSequence)}(检查被编译代码的 classpath);</li>
 *   <li>{@code repositories = {}} 显式空数组不再回落到默认值;</li>
 *   <li>嵌套实体包名解析改用 {@link Elements#getPackageOf(Element)}(原实现取 enclosing element 会 NPE);</li>
 *   <li>匿名包实体生成到 {@code repository} 包而不是非法的 {@code .repository};</li>
 *   <li>{@code @Generated} 输出**可复现**(移除时间戳);</li>
 *   <li>注解镜像为 {@code null} 时不再 NPE;</li>
 *   <li>仓库名/包名合法性校验。</li>
 * </ul>
 */
public final class RepositoryCreatorHandler implements AnnotatedElementHandler {

    /** RepositoryCreator 注解规范名 */
    static final String REPOSITORY_CREATOR_CLASS = "cn.procsl.ping.boot.jpa.support.RepositoryCreator";
    /** jakarta.persistence.Entity 注解规范名 */
    static final String JPA_ENTITY_CLASS = "jakarta.persistence.Entity";
    /** Spring @Repository 注解规范名 */
    static final String SPRING_REPOSITORY_CLASS = "org.springframework.stereotype.Repository";
    /** Spring @Indexed 注解规范名 */
    static final String SPRING_INDEXED_CLASS = "org.springframework.stereotype.Indexed";
    /** JDK @Generated 注解规范名 */
    static final String JAVAX_GENERATED_CLASS = "javax.annotation.processing.Generated";

    private static final ComposableElementVisitor<TypeElement, Object> TYPE_ELEMENT_VISITOR =
        ComposableElementVisitor.ofVisitType((e, s) -> e);
    private static final ComposableAnnotationValueVisitor<String, Object> STRING_VALUE =
        ComposableAnnotationValueVisitor.ofVisitString((s, a) -> s);
    private static final ComposableAnnotationValueVisitor<TypeMirror, Object> TYPE_VALUE =
        ComposableAnnotationValueVisitor.ofVisitType((e, o) -> e);
    private static final ComposableTypeVisitor<DeclaredType, Object> DECLARED_VALUE = ofVisitDeclared((e, o) -> e);

    /** Spring Data 仓库接口 -> 处理器 */
    private final Map<String, RepositoryInterfaceContributor> processors = new HashMap<>();

    /** JPA 主键解析器 */
    private final JpaIdResolver idResolver = new JpaIdResolver();

    /** 未知仓库接口处理器: 输出错误诊断 */
    private final RepositoryInterfaceContributor unknownRepository = (env, roundEnv, entity, mirror, builder, repositoryValue,
                                                           repositoryElement, idMirror) ->
        env.getMessager().printMessage(ERROR, "无法处理的仓库类型: " + repositoryElement.getQualifiedName()
            + "(支持: " + processors.keySet() + ")", entity);

    {
        // JPA 专属仓库
        register("org.springframework.data.jpa.repository.JpaRepository",
            new EntityIdContributor("org.springframework.data.jpa.repository.JpaRepository"));
        register("org.springframework.data.jpa.repository.JpaSpecificationExecutor",
            new EntityOnlyContributor("org.springframework.data.jpa.repository.JpaSpecificationExecutor"));
        // Spring Data Commons 通用仓库(注意包名是 org.springframework.data.repository.*, 不是 ...jpa.repository.*)
        register("org.springframework.data.repository.ListCrudRepository",
            new EntityIdContributor("org.springframework.data.repository.ListCrudRepository"));
        register("org.springframework.data.repository.ListPagingAndSortingRepository",
            new EntityIdContributor("org.springframework.data.repository.ListPagingAndSortingRepository"));
        register("org.springframework.data.repository.CrudRepository",
            new EntityIdContributor("org.springframework.data.repository.CrudRepository"));
        register("org.springframework.data.repository.Repository",
            new EntityIdContributor("org.springframework.data.repository.Repository"));
        register("org.springframework.data.repository.PagingAndSortingRepository",
            new EntityIdContributor("org.springframework.data.repository.PagingAndSortingRepository"));
        register("org.springframework.data.repository.query.QueryByExampleExecutor",
            new EntityOnlyContributor("org.springframework.data.repository.query.QueryByExampleExecutor"));
    }

    private void register(String name, RepositoryInterfaceContributor processor) {
        processors.put(name, processor);
    }

    @Override
    public void handle(ProcessingEnvironment env, RoundEnvironment roundEnv, TypeElement anno, Element target) {
        TypeElement entity = target == null ? null : target.accept(TYPE_ELEMENT_VISITOR, null);
        if (entity == null) {
            return;
        }

        // 从实体上重新定位 @RepositoryCreator 镜像(单注解形式; 重复注解形式由 RepeatableRepositoryCreatorHandler 处理)
        AnnotationMirror annotationMirror = AnnotationProcessingUtils.findAnnotation(
            env.getElementUtils(), entity.getAnnotationMirrors(), REPOSITORY_CREATOR_CLASS);
        this.generate(env, roundEnv, entity, annotationMirror);
    }

    /**
     * @param annotationMirror {@code @RepositoryCreator} 镜像; 为 {@code null} 时安全跳过
     */
    public void generate(ProcessingEnvironment env, RoundEnvironment roundEnv, TypeElement entity, AnnotationMirror annotationMirror) {
        if (annotationMirror == null) {
            // 找不到 @RepositoryCreator 镜像(例如通过重复注解容器触发), 交由 RepeatableRepositoryCreatorHandler 处理
            return;
        }
        if (!check(env, entity)) {
            return;
        }

        Elements elements = env.getElementUtils();

        // 警告: @RepositoryCreator 应标在 JPA 实体上
        if (AnnotationProcessingUtils.findAnnotation(elements, entity.getAnnotationMirrors(), JPA_ENTITY_CLASS) == null) {
            env.getMessager().printMessage(WARNING,
                "@RepositoryCreator 标注的类未标注 @jakarta.persistence.Entity, 生成的仓库可能无法被 Spring Data 使用: "
                    + entity.getQualifiedName(), entity);
        }

        // JPA 实体不应是泛型类
        if (!entity.getTypeParameters().isEmpty()) {
            env.getMessager().printMessage(ERROR,
                "@RepositoryCreator 不支持泛型实体(JPA 实体不可含类型参数): " + entity.getQualifiedName(), entity);
        }

        String className = createRepositoryClassName(env, elements, entity, annotationMirror);
        if (className == null) {
            return;
        }

        TypeSpec.Builder builder = TypeSpec.interfaceBuilder(className).addModifiers(Modifier.PUBLIC);

        Supplier<Map<String, CodeBlock>> generatedArgs = () ->
            Map.of("value", CodeBlock.of("$S", RepositoryCreatorHandler.class.getName()));

        addRequiredAnnotation(builder, JAVAX_GENERATED_CLASS, generatedArgs);
        addRequiredAnnotation(builder, SPRING_REPOSITORY_CLASS, null);
        // @Indexed 仅在**确实存在**于 classpath 时添加(修复原反转判断)
        addAnnotationIfExistsOnClassPath(elements, builder, SPRING_INDEXED_CLASS, null);

        // 主键类型(懒计算: 只有需要 ID 的仓库才要求能解析出主键)
        TypeMirror idMirror = null;
        boolean idResolved = false;

        AnnotationValue value = AnnotationProcessingUtils.findAnnotationValueOrDefaultValue(elements, annotationMirror, "repositories");
        if (value != null) {
            List<? extends AnnotationValue> arrays = value.accept(ofVisitArray((e, o) -> e), null);
            if (arrays != null && !arrays.isEmpty()) {
                for (AnnotationValue item : arrays) {
                    TypeMirror inf = item.accept(TYPE_VALUE, null);
                    if (inf == null) {
                        continue;
                    }
                    DeclaredType repo = inf.accept(DECLARED_VALUE, null);
                    if (repo == null) {
                        continue;
                    }
                    if (!(repo.asElement() instanceof TypeElement repositoryType)) {
                        continue;
                    }

                    String key = repositoryType.getQualifiedName().toString();
                    RepositoryInterfaceContributor contributor = processors.getOrDefault(key, unknownRepository);
                    boolean needsId = contributor instanceof EntityIdContributor;

                    TypeMirror id = null;
                    if (needsId) {
                        if (!idResolved) {
                            idMirror = findIdType(env, entity);
                            idResolved = true;
                        }
                        id = idMirror;
                    }

                    try {
                        contributor.contribute(env, roundEnv, entity, annotationMirror, builder, repo, repositoryType, id);
                    } catch (RuntimeException ex) {
                        env.getMessager().printMessage(ERROR,
                            "处理仓库 " + key + " 失败: " + ex.getClass().getSimpleName() + ": " + ex.getMessage(), entity);
                    }
                }
            }
        }

        String packageName = createRepositoryPackageName(elements, entity, annotationMirror);
        if (packageName == null) {
            return;
        }
        JavaSourceWriter.write(env.getMessager(), env.getFiler(), packageName, builder.build());
    }

    /**
     * 环境检查; 返回 {@code false} 表示跳过生成。
     */
    private boolean check(ProcessingEnvironment env, TypeElement entity) {
        // @RepositoryCreator 本身就要求 classpath 上有 JPA + 本注解, 这里只校验 JPA 是否可见
        if (!AnnotationProcessingUtils.isAvailable(env.getElementUtils(), JPA_ENTITY_CLASS)) {
            env.getMessager().printMessage(ERROR, "class_path 环境找不到注解: " + JPA_ENTITY_CLASS, entity);
            return false;
        }
        return true;
    }

    private TypeMirror findIdType(ProcessingEnvironment env, TypeElement entity) {
        Optional<TypeMirror> id = idResolver.findIdType(env.getElementUtils(), env.getTypeUtils(), entity);
        if (id.isEmpty()) {
            env.getMessager().printMessage(ERROR,
                "无法确定主键类型: 实体 " + entity.getQualifiedName()
                    + " 缺少 @jakarta.persistence.Id / @EmbeddedId / @IdClass, 无法生成带 ID 的仓库", entity);
            return null;
        }
        return id.get();
    }

    /**
     * 添加注解(必须存在, JavaPoet 仅引用其名字)。
     */
    public void addRequiredAnnotation(TypeSpec.Builder builder, String clazz, Supplier<Map<String, CodeBlock>> getter) {
        AnnotationSpec.Builder annotation = AnnotationSpec.builder(ClassName.bestGuess(clazz));
        Map<String, CodeBlock> arguments = (getter != null) ? getter.get() : Collections.emptyMap();
        if (arguments != null) {
            arguments.forEach(annotation::addMember);
        }
        builder.addAnnotation(annotation.build());
    }

    /**
     * 仅当注解类在**被编译代码**的 classpath 上时才添加。
     */
    public void addAnnotationIfExistsOnClassPath(Elements elements, TypeSpec.Builder builder, String clazz,
                                                 Supplier<Map<String, CodeBlock>> arguments) {
        if (AnnotationProcessingUtils.isAvailable(elements, clazz)) {
            addRequiredAnnotation(builder, clazz, arguments);
        }
    }

    @Override
    public Set<String> getSupportedAnnotationTypes() {
        return Collections.singleton(REPOSITORY_CREATOR_CLASS);
    }

    /**
     * 计算生成的仓库接口名; 非法返回 {@code null}。
     */
    private String createRepositoryClassName(ProcessingEnvironment env, Elements elements, TypeElement entity, AnnotationMirror repo) {
        String name = null;
        AnnotationValue annotation = AnnotationProcessingUtils.findAnnotationValueOrDefaultValue(elements, repo, "repositoryName");
        if (annotation != null) {
            name = annotation.accept(STRING_VALUE, null);
        }
        if (name == null || name.isEmpty()) {
            return entity.getSimpleName().toString() + "Repository";
        }
        if (!isSimpleName(name)) {
            env.getMessager().printMessage(ERROR,
                "非法的 repositoryName: [" + name + "], 必须是合法的 Java 简单类名", entity);
            return null;
        }
        return name;
    }

    private boolean isSimpleName(String name) {
        return !name.contains(".") && SourceVersion.isName(name);
    }

    /**
     * 计算生成的仓库接口包名; 非法返回 {@code null}。
     */
    private String createRepositoryPackageName(Elements elements, TypeElement entity, AnnotationMirror repo) {
        String name = null;
        AnnotationValue annotation = AnnotationProcessingUtils.findAnnotationValueOrDefaultValue(elements, repo, "packageName");
        if (annotation != null) {
            name = annotation.accept(STRING_VALUE, null);
        }
        if (name != null && !name.isEmpty()) {
            return name; // 显式指定; 不做过度校验(交由 javac 校验包名合法性)
        }
        // 用 getPackageOf 而不是 getEnclosingElement: 嵌套实体的 enclosing 是外层类, 不是 package
        String packageName = elements.getPackageOf(entity).getQualifiedName().toString();
        if (packageName.isEmpty()) {
            // 匿名包: 不能生成 `.repository`, 退化为顶层 `repository` 包
            return "repository";
        }
        return packageName + ".repository";
    }

}
