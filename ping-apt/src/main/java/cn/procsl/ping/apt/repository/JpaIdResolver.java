package cn.procsl.ping.apt.repository;

import cn.procsl.ping.apt.support.AnnotationProcessingUtils;
import cn.procsl.ping.apt.support.ComposableAnnotationValueVisitor;

import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.AnnotationValue;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.ExecutableType;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.type.TypeVariable;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;

/**
 * JPA 主键类型解析器(无状态, 可直接 {@code new} 创建)。
 * <p>
 * 依次考虑:
 * <ul>
 *   <li>{@code jakarta.persistence.IdClass} —— 复合主键类, 取 {@code value} 指定的类型;</li>
 *   <li>{@code jakarta.persistence.EmbeddedId} —— 嵌入式复合主键, 取字段/getter 类型;</li>
 *   <li>{@code jakarta.persistence.Id} —— 简单主键, 取字段类型或 getter 返回类型(**不是**方法类型);</li>
 * </ul>
 * 注解可标在字段或 getter 上, 可继承自父类/父接口(@MappedSuperclass、Persistable 等);
 * 泛型变量通过 {@link Types#asMemberOf(DeclaredType, Element)} 按子类实际类型参数解析。
 * <p>
 * 若以上均无, 兜底从 Spring Data 的 {@code Persistable<T>}/{@code AbstractPersistable<T>}
 * 的 {@code getId()} 返回类型推断主键类型。
 */
public final class JpaIdResolver {

    /** jakarta.persistence.Id 注解规范名 */
    public static final String JAKARTA_ID = "jakarta.persistence.Id";
    /** jakarta.persistence.EmbeddedId 注解规范名 */
    public static final String JAKARTA_EMBEDDED_ID = "jakarta.persistence.EmbeddedId";
    /** jakarta.persistence.IdClass 注解规范名 */
    public static final String JAKARTA_ID_CLASS = "jakarta.persistence.IdClass";
    /** Spring Data Persistable 接口规范名 */
    public static final String SPRING_PERSISTABLE = "org.springframework.data.domain.Persistable";
    /** Spring Data JPA AbstractPersistable 基类规范名 */
    public static final String SPRING_ABSTRACT_PERSISTABLE = "org.springframework.data.jpa.domain.AbstractPersistable";

    private static final ComposableAnnotationValueVisitor<TypeMirror, Object> TYPE_MIRROR =
        ComposableAnnotationValueVisitor.ofVisitType((e, s) -> e);

    /**
     * 解析实体的主键类型。
     *
     * @return 主键 {@link TypeMirror}; 无法确定时返回 {@link Optional#empty()}
     */
    public Optional<TypeMirror> findIdType(Elements elements, Types types, TypeElement entity) {
        if (elements == null || types == null || entity == null) {
            return Optional.empty();
        }

        List<TypeElement> hierarchy = collectHierarchy(elements, entity);
        DeclaredType leaf = asDeclared(entity.asType());

        // 1. @IdClass 复合主键
        for (TypeElement type : hierarchy) {
            AnnotationMirror idClass = AnnotationProcessingUtils.findAnnotation(elements, type.getAnnotationMirrors(), JAKARTA_ID_CLASS);
            if (idClass == null) {
                continue;
            }
            AnnotationValue value = AnnotationProcessingUtils.findAnnotationValueOrDefaultValue(elements, idClass, "value");
            TypeMirror keyType = value == null ? null : value.accept(TYPE_MIRROR, null);
            if (keyType != null) {
                return Optional.of(resolveTypeVariables(keyType));
            }
        }

        // 2. @EmbeddedId 嵌入式复合主键
        Optional<TypeMirror> embedded = scanMembers(types, leaf, hierarchy, JAKARTA_EMBEDDED_ID);
        if (embedded.isPresent()) {
            return embedded;
        }

        // 3. @Id 简单主键(字段或 getter)
        Optional<TypeMirror> id = scanMembers(types, leaf, hierarchy, JAKARTA_ID);
        if (id.isPresent()) {
            return id;
        }

        // 4. 兜底: Spring Data Persistable<T>/AbstractPersistable<T>, 用 getId() 返回类型解析 T
        Optional<TypeMirror> persistable = persistableIdType(types, hierarchy, leaf);
        if (persistable.isPresent()) {
            return persistable;
        }

        return Optional.empty();
    }

    /**
     * 在层次结构中查找带有指定注解的字段/getter, 返回其(已按子类类型参数解析的)成员类型。
     */
    private Optional<TypeMirror> scanMembers(Types types, DeclaredType leaf, List<TypeElement> hierarchy, String annotationName) {
        for (TypeElement type : hierarchy) {
            for (Element enclosed : type.getEnclosedElements()) {
                ElementKind kind = enclosed.getKind();
                if (kind != ElementKind.FIELD && kind != ElementKind.METHOD) {
                    continue;
                }
                if (!hasAnnotation(enclosed, annotationName)) {
                    continue;
                }
                TypeMirror memberType = memberType(types, leaf, enclosed);
                if (memberType != null) {
                    return Optional.of(resolveTypeVariables(memberType));
                }
            }
        }
        return Optional.empty();
    }

    private boolean hasAnnotation(Element element, String annotationName) {
        String canonical = AnnotationProcessingUtils.canonicalName(annotationName);
        for (AnnotationMirror mirror : element.getAnnotationMirrors()) {
            if (AnnotationProcessingUtils.annotationTypeName(mirror).equals(canonical)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 计算成员类型: 字段取字段类型, 方法取返回类型; 优先用 {@link Types#asMemberOf} 按子类类型参数解析。
     */
    private TypeMirror memberType(Types types, DeclaredType containing, Element member) {
        TypeMirror raw = rawType(member);
        TypeMirror resolved = raw;
        try {
            TypeMirror asMember = types.asMemberOf(containing, member);
            if (asMember != null) {
                resolved = asMember;
            }
        } catch (RuntimeException ignored) {
            // asMemberOf 对部分合成/无法解析的元素抛异常, 退化为原始类型
        }
        if (member.getKind() == ElementKind.METHOD && resolved instanceof ExecutableType executable) {
            return executable.getReturnType();
        }
        return resolved;
    }

    private TypeMirror rawType(Element member) {
        if (member instanceof VariableElement variable) {
            return variable.asType();
        }
        if (member instanceof ExecutableElement executable) {
            return executable.getReturnType();
        }
        return member.asType();
    }

    /**
     * 兜底从 {@code Persistable<T>} 的 {@code getId()} 返回类型解析主键类型。
     */
    private Optional<TypeMirror> persistableIdType(Types types, List<TypeElement> hierarchy, DeclaredType leaf) {
        for (TypeElement type : hierarchy) {
            String name = type.getQualifiedName().toString();
            if (!SPRING_PERSISTABLE.equals(name) && !SPRING_ABSTRACT_PERSISTABLE.equals(name)) {
                continue;
            }
            for (Element enclosed : type.getEnclosedElements()) {
                if (enclosed instanceof ExecutableElement method
                    && method.getSimpleName().contentEquals("getId")) {
                    TypeMirror returnType = memberType(types, leaf, method);
                    if (returnType != null) {
                        return Optional.of(resolveTypeVariables(returnType));
                    }
                }
            }
        }
        return Optional.empty();
    }

    /**
     * 解析残留的类型变量(取其上界; 无上界保留原样)。
     */
    private TypeMirror resolveTypeVariables(TypeMirror type) {
        if (type instanceof TypeVariable variable) {
            TypeMirror bound = variable.getUpperBound();
            if (bound != null) {
                return bound;
            }
        }
        return type;
    }

    /**
     * 收集类型层次结构(自身 + 父类 + 父接口, 广度优先, 去重, 排除 java.lang.Object)。
     */
    private List<TypeElement> collectHierarchy(Elements elements, TypeElement root) {
        LinkedHashMap<String, TypeElement> seen = new LinkedHashMap<>();
        ArrayDeque<TypeElement> queue = new ArrayDeque<>();
        queue.add(root);
        while (!queue.isEmpty()) {
            TypeElement current = queue.poll();
            if (current == null) {
                continue;
            }
            String key = current.getQualifiedName().toString();
            if (seen.containsKey(key)) {
                continue;
            }
            seen.put(key, current);

            addDeclared(queue, current.getSuperclass());
            for (TypeMirror iface : current.getInterfaces()) {
                addDeclared(queue, iface);
            }
        }
        seen.remove("java.lang.Object");
        return new ArrayList<>(seen.values());
    }

    private void addDeclared(ArrayDeque<TypeElement> queue, TypeMirror mirror) {
        if (mirror instanceof DeclaredType declared && declared.asElement() instanceof TypeElement typeElement) {
            queue.add(typeElement);
        }
    }

    private DeclaredType asDeclared(TypeMirror mirror) {
        return mirror instanceof DeclaredType declared ? declared : null;
    }

}
