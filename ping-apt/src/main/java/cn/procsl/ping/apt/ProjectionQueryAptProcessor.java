package cn.procsl.ping.apt;

import com.google.auto.service.AutoService;

import javax.annotation.processing.AbstractProcessor;
import javax.annotation.processing.Processor;
import javax.annotation.processing.RoundEnvironment;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.TypeElement;
import java.util.Set;

/**
 * 投影查询处理器(预留, 当前为 no-op)。
 * <p>
 * 修复: 原实现 {@code process} 返回 {@code true} 即**宣称已处理** {@code java.lang.Override},
 * 会阻止其它注解处理器看到该注解; no-op 应返回 {@code false}。
 */
@AutoService(Processor.class)
public class ProjectionQueryAptProcessor extends AbstractProcessor {

    @Override
    public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment roundEnv) {
        return false;
    }

    @Override
    public Set<String> getSupportedAnnotationTypes() {
        return Set.of(Override.class.getCanonicalName());
    }

    @Override
    public SourceVersion getSupportedSourceVersion() {
        return SourceVersion.latestSupported();
    }

}
