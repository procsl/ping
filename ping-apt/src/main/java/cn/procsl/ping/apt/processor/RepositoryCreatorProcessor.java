package cn.procsl.ping.apt.processor;

import cn.procsl.ping.apt.repository.AnnotationHandlerDispatcher;
import cn.procsl.ping.apt.repository.RepositoryCreatorHandler;
import cn.procsl.ping.apt.repository.RepeatableRepositoryCreatorHandler;
import com.google.auto.service.AutoService;

import javax.annotation.processing.AbstractProcessor;
import javax.annotation.processing.ProcessingEnvironment;
import javax.annotation.processing.Processor;
import javax.annotation.processing.RoundEnvironment;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.Element;
import javax.lang.model.element.TypeElement;
import java.util.Set;
import java.util.function.Consumer;

@AutoService(Processor.class)
/**
 * ping-apt 的核心注解处理器。
 * <p>
 * 处理 {@code @RepositoryCreator} 及其重复注解容器 {@code @RepositoryCreator.RepositoryCreators},
 * 为 JPA 实体生成 Spring Data JPA Repository 接口。
 * <p>
 * 说明: 支持的注解类型使用 javax.lang.model 的**规范名**(嵌套类型用 {@code .} 分隔, 不是 {@code $})。
 */
public class RepositoryCreatorProcessor extends AbstractProcessor {

    private final AnnotationHandlerDispatcher dispatcher = new AnnotationHandlerDispatcher();

    @Override
    public synchronized void init(ProcessingEnvironment processingEnv) {
        super.init(processingEnv);
        dispatcher.register(new RepositoryCreatorHandler());
        dispatcher.register(new RepeatableRepositoryCreatorHandler());
    }

    @Override
    public Set<String> getSupportedAnnotationTypes() {
        return dispatcher.getSupportedAnnotationTypes();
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

        for (TypeElement target : annotations) {
            Consumer<Element> item = (e) -> this.dispatcher.handle(this.processingEnv, roundEnv, target, e);
            roundEnv.getElementsAnnotatedWith(target).forEach(item);
        }

        return true;
    }

}
