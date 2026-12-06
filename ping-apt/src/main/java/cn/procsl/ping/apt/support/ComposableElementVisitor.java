package cn.procsl.ping.apt.support;

import lombok.NoArgsConstructor;

import javax.lang.model.element.Element;
import javax.lang.model.element.ElementVisitor;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.ModuleElement;
import javax.lang.model.element.PackageElement;
import javax.lang.model.element.RecordComponentElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.TypeParameterElement;
import javax.lang.model.element.VariableElement;
import java.util.function.BiFunction;

/**
 * 可组合的 {@link ElementVisitor}: 每种元素类型对应一个可选回调, 未设置时返回 {@code null}。
 * <p>
 * 未命中任何具体回调时, 默认返回 {@code null}; {@link #visitUnknown} 回调单独处理未知元素。
 */
@NoArgsConstructor
public class ComposableElementVisitor<OUT, IN> implements ElementVisitor<OUT, IN> {

    private BiFunction<Element, IN, OUT> visit;
    private BiFunction<PackageElement, IN, OUT> visitPackage;
    private BiFunction<TypeElement, IN, OUT> visitType;
    private BiFunction<VariableElement, IN, OUT> visitVariable;
    private BiFunction<ExecutableElement, IN, OUT> visitExecutable;
    private BiFunction<TypeParameterElement, IN, OUT> visitTypeParameter;
    private BiFunction<ModuleElement, IN, OUT> visitModule;
    private BiFunction<RecordComponentElement, IN, OUT> visitRecordComponent;
    private BiFunction<Element, IN, OUT> visitUnknown;

    @Override
    public OUT visit(Element e, IN in) {
        if (visit != null) {
            return visit.apply(e, in);
        }
        return null;
    }

    @Override
    public OUT visitPackage(PackageElement e, IN in) {
        if (visitPackage != null) {
            return visitPackage.apply(e, in);
        }
        return null;
    }

    @Override
    public OUT visitType(TypeElement e, IN in) {
        if (visitType != null) {
            return visitType.apply(e, in);
        }
        return null;
    }

    @Override
    public OUT visitVariable(VariableElement e, IN in) {
        if (visitVariable != null) {
            return visitVariable.apply(e, in);
        }
        return null;
    }

    @Override
    public OUT visitExecutable(ExecutableElement e, IN in) {
        if (visitExecutable != null) {
            return visitExecutable.apply(e, in);
        }
        return null;
    }

    @Override
    public OUT visitTypeParameter(TypeParameterElement e, IN in) {
        if (visitTypeParameter != null) {
            return visitTypeParameter.apply(e, in);
        }
        return null;
    }

    @Override
    public OUT visitModule(ModuleElement e, IN in) {
        if (visitModule != null) {
            return visitModule.apply(e, in);
        }
        return null;
    }

    @Override
    public OUT visitRecordComponent(RecordComponentElement e, IN in) {
        if (visitRecordComponent != null) {
            return visitRecordComponent.apply(e, in);
        }
        return null;
    }

    @Override
    public OUT visitUnknown(Element e, IN in) {
        if (visitUnknown != null) {
            return visitUnknown.apply(e, in);
        }
        return null;
    }

    public static <OUT, IN> ComposableElementVisitor<OUT, IN> ofVisit(final BiFunction<Element, IN, OUT> visit) {
        ComposableElementVisitor<OUT, IN> tmp = new ComposableElementVisitor<>();
        tmp.visit = visit;
        return tmp;
    }

    public static <OUT, IN> ComposableElementVisitor<OUT, IN> ofVisitPackage(final BiFunction<PackageElement, IN, OUT> visitPackage) {
        ComposableElementVisitor<OUT, IN> tmp = new ComposableElementVisitor<>();
        tmp.visitPackage = visitPackage;
        return tmp;
    }

    public static <OUT, IN> ComposableElementVisitor<OUT, IN> ofVisitType(final BiFunction<TypeElement, IN, OUT> visitType) {
        ComposableElementVisitor<OUT, IN> tmp = new ComposableElementVisitor<>();
        tmp.visitType = visitType;
        return tmp;
    }

    public static <OUT, IN> ComposableElementVisitor<OUT, IN> ofVisitVariable(final BiFunction<VariableElement, IN, OUT> visitVariable) {
        ComposableElementVisitor<OUT, IN> tmp = new ComposableElementVisitor<>();
        tmp.visitVariable = visitVariable;
        return tmp;
    }

    public static <OUT, IN> ComposableElementVisitor<OUT, IN> ofVisitExecutable(final BiFunction<ExecutableElement, IN, OUT> visitExecutable) {
        ComposableElementVisitor<OUT, IN> tmp = new ComposableElementVisitor<>();
        tmp.visitExecutable = visitExecutable;
        return tmp;
    }

    public static <OUT, IN> ComposableElementVisitor<OUT, IN> ofVisitTypeParameter(final BiFunction<TypeParameterElement, IN, OUT> visitTypeParameter) {
        ComposableElementVisitor<OUT, IN> tmp = new ComposableElementVisitor<>();
        tmp.visitTypeParameter = visitTypeParameter;
        return tmp;
    }

    public static <OUT, IN> ComposableElementVisitor<OUT, IN> ofVisitModule(final BiFunction<ModuleElement, IN, OUT> visitModule) {
        ComposableElementVisitor<OUT, IN> tmp = new ComposableElementVisitor<>();
        tmp.visitModule = visitModule;
        return tmp;
    }

    public static <OUT, IN> ComposableElementVisitor<OUT, IN> ofVisitRecordComponent(final BiFunction<RecordComponentElement, IN, OUT> visitRecordComponent) {
        ComposableElementVisitor<OUT, IN> tmp = new ComposableElementVisitor<>();
        tmp.visitRecordComponent = visitRecordComponent;
        return tmp;
    }

    public static <OUT, IN> ComposableElementVisitor<OUT, IN> ofVisitUnknown(final BiFunction<Element, IN, OUT> visitUnknown) {
        ComposableElementVisitor<OUT, IN> tmp = new ComposableElementVisitor<>();
        tmp.visitUnknown = visitUnknown;
        return tmp;
    }

}
