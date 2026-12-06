package cn.procsl.ping.apt.repository;

import cn.procsl.ping.apt.support.AnnotationProcessingUtils;
import cn.procsl.ping.apt.support.ComposableAnnotationValueVisitor;
import cn.procsl.ping.apt.support.ComposableElementVisitor;

import javax.annotation.processing.ProcessingEnvironment;
import javax.annotation.processing.RoundEnvironment;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.AnnotationValue;
import javax.lang.model.element.Element;
import javax.lang.model.element.TypeElement;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/**
 * 处理 {@code @RepositoryCreator} 的**重复注解容器** {@code @RepositoryCreator.RepositoryCreators}。
 * <p>
 * 容器注解类型名用规范名(嵌套类型用 {@code .} 分隔, 不是 {@code $});
 * 容器内每个 {@code @RepositoryCreator} 各生成一个仓库。
 */
public final class RepeatableRepositoryCreatorHandler implements AnnotatedElementHandler {

    /** 重复注解容器 @RepositoryCreator.RepositoryCreators 的**规范名**(嵌套类型用 . 分隔, 不是 $) */
    final String repository_creators_class = "cn.procsl.ping.boot.jpa.support.RepositoryCreator.RepositoryCreators";
    final RepositoryCreatorHandler repositoryCreatorsBuilder = new RepositoryCreatorHandler();
    final ComposableElementVisitor<TypeElement, Object> visitor = ComposableElementVisitor.ofVisitType((e, s) -> e);
    final ComposableAnnotationValueVisitor<List<? extends AnnotationValue>, Object> av = ComposableAnnotationValueVisitor.ofVisitArray((e, s) -> e);
    final ComposableAnnotationValueVisitor<AnnotationMirror, Object> am = ComposableAnnotationValueVisitor.ofVisitAnnotation((e, s) -> e);

    @Override
    public void handle(ProcessingEnvironment env, RoundEnvironment roundEnv,
                      TypeElement annotation, Element target) {
        TypeElement entity = target.accept(visitor, null);
        if (entity == null) {
            return;
        }

        var mirrors = entity.getAnnotationMirrors();
        var mirror = AnnotationProcessingUtils.findAnnotation(env.getElementUtils(), mirrors,
            this.repository_creators_class);
        if (mirror == null) {
            return;
        }

        var values = AnnotationProcessingUtils.findAnnotationValueOrDefaultValue(env.getElementUtils(), mirror, "value");
        if (values == null) {
            return;
        }

        var arrays = values.accept(av, null);
        if (arrays == null || arrays.isEmpty()) {
            return;
        }

        for (AnnotationValue array : arrays) {
            AnnotationMirror value = array.accept(am, null);
            if (value == null) {
                continue;
            }
            this.repositoryCreatorsBuilder.generate(env, roundEnv, entity, value);
        }

    }

    @Override
    public Set<String> getSupportedAnnotationTypes() {
        return Collections.singleton(repository_creators_class);
    }


}
