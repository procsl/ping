package cn.procsl.ping.apt.support;

import javax.lang.model.type.*;
import java.util.function.BiFunction;

/**
 * 可组合的 {@link TypeVisitor}: 每种类型对应一个可选回调, 未设置时返回 {@code null}。
 */
public class ComposableTypeVisitor<OUT, IN> implements TypeVisitor<OUT, IN> {


    private BiFunction<TypeMirror, IN, OUT> visit;
    private BiFunction<PrimitiveType, IN, OUT> visitPrimitive;
    private BiFunction<NullType, IN, OUT> visitNull;
    private BiFunction<ArrayType, IN, OUT> visitArray;
    private BiFunction<DeclaredType, IN, OUT> visitDeclared;
    private BiFunction<ErrorType, IN, OUT> visitError;
    private BiFunction<TypeVariable, IN, OUT> visitTypeVariable;
    private BiFunction<WildcardType, IN, OUT> visitWildcard;
    private BiFunction<ExecutableType, IN, OUT> visitExecutable;
    private BiFunction<NoType, IN, OUT> visitNoType;
    private BiFunction<TypeMirror, IN, OUT> visitUnknown;
    private BiFunction<UnionType, IN, OUT> visitUnion;
    private BiFunction<IntersectionType, IN, OUT> visitIntersection;

    @Override
    public OUT visit(TypeMirror t, IN in) {
        if (visit != null) {
            return visit.apply(t, in);
        }
        return null;
    }

    @Override
    public OUT visitPrimitive(PrimitiveType t, IN in) {
        if (visitPrimitive != null) {
            return visitPrimitive.apply(t, in);
        }
        return null;
    }

    @Override
    public OUT visitNull(NullType t, IN in) {
        if (visitNull != null) {
            return visitNull.apply(t, in);
        }
        return null;
    }

    @Override
    public OUT visitArray(ArrayType t, IN in) {
        if (visitArray != null) {
            return visitArray.apply(t, in);
        }
        return null;
    }

    @Override
    public OUT visitDeclared(DeclaredType t, IN in) {
        if (visitDeclared != null) {
            return visitDeclared.apply(t, in);
        }
        return null;
    }

    @Override
    public OUT visitError(ErrorType t, IN in) {
        if (visitError != null) {
            return visitError.apply(t, in);
        }
        return null;
    }

    @Override
    public OUT visitTypeVariable(TypeVariable t, IN in) {
        if (visitTypeVariable != null) {
            return visitTypeVariable.apply(t, in);
        }
        return null;
    }

    @Override
    public OUT visitWildcard(WildcardType t, IN in) {
        if (visitWildcard != null) {
            return visitWildcard.apply(t, in);
        }
        return null;
    }

    @Override
    public OUT visitExecutable(ExecutableType t, IN in) {
        if (visitExecutable != null) {
            return visitExecutable.apply(t, in);
        }
        return null;
    }

    @Override
    public OUT visitNoType(NoType t, IN in) {
        if (visitNoType != null) {
            return visitNoType.apply(t, in);
        }
        return null;
    }

    @Override
    public OUT visitUnknown(TypeMirror t, IN in) {
        if (visitUnknown != null) {
            return visitUnknown.apply(t, in);
        }
        return null;
    }

    @Override
    public OUT visitUnion(UnionType t, IN in) {
        if (visitUnion != null) {
            return visitUnion.apply(t, in);
        }
        return null;
    }

    @Override
    public OUT visitIntersection(IntersectionType t, IN in) {
        if (visitIntersection != null) {
            return visitIntersection.apply(t, in);
        }
        return null;
    }


    public static <OUT, IN> ComposableTypeVisitor<OUT, IN> ofVisit(final BiFunction<TypeMirror, IN, OUT> visit) {
        final ComposableTypeVisitor<OUT, IN> tmp = new ComposableTypeVisitor<>();
        tmp.visit = visit;
        return tmp;
    }

    public static <OUT, IN> ComposableTypeVisitor<OUT, IN> ofVisitPrimitive(final BiFunction<PrimitiveType, IN, OUT> visitPrimitive) {
        final ComposableTypeVisitor<OUT, IN> tmp = new ComposableTypeVisitor<>();
        tmp.visitPrimitive = visitPrimitive;
        return tmp;
    }

    public static <OUT, IN> ComposableTypeVisitor<OUT, IN> ofVisitNull(final BiFunction<NullType, IN, OUT> visitNull) {
        final ComposableTypeVisitor<OUT, IN> tmp = new ComposableTypeVisitor<>();
        tmp.visitNull = visitNull;
        return tmp;
    }

    public static <OUT, IN> ComposableTypeVisitor<OUT, IN> ofVisitArray(final BiFunction<ArrayType, IN, OUT> visitArray) {
        final ComposableTypeVisitor<OUT, IN> tmp = new ComposableTypeVisitor<>();
        tmp.visitArray = visitArray;
        return tmp;
    }

    public static <OUT, IN> ComposableTypeVisitor<OUT, IN> ofVisitDeclared(final BiFunction<DeclaredType, IN, OUT> visitDeclared) {
        final ComposableTypeVisitor<OUT, IN> tmp = new ComposableTypeVisitor<>();
        tmp.visitDeclared = visitDeclared;
        return tmp;
    }

    public static <OUT, IN> ComposableTypeVisitor<OUT, IN> ofVisitError(final BiFunction<ErrorType, IN, OUT> visitError) {
        final ComposableTypeVisitor<OUT, IN> tmp = new ComposableTypeVisitor<>();
        tmp.visitError = visitError;
        return tmp;
    }

    public static <OUT, IN> ComposableTypeVisitor<OUT, IN> ofVisitTypeVariable(final BiFunction<TypeVariable, IN, OUT> visitTypeVariable) {
        final ComposableTypeVisitor<OUT, IN> tmp = new ComposableTypeVisitor<>();
        tmp.visitTypeVariable = visitTypeVariable;
        return tmp;
    }

    public static <OUT, IN> ComposableTypeVisitor<OUT, IN> ofVisitWildcard(final BiFunction<WildcardType, IN, OUT> visitWildcard) {
        final ComposableTypeVisitor<OUT, IN> tmp = new ComposableTypeVisitor<>();
        tmp.visitWildcard = visitWildcard;
        return tmp;
    }

    public static <OUT, IN> ComposableTypeVisitor<OUT, IN> ofVisitExecutable(final BiFunction<ExecutableType, IN, OUT> visitExecutable) {
        final ComposableTypeVisitor<OUT, IN> tmp = new ComposableTypeVisitor<>();
        tmp.visitExecutable = visitExecutable;
        return tmp;
    }

    public static <OUT, IN> ComposableTypeVisitor<OUT, IN> ofVisitNoType(final BiFunction<NoType, IN, OUT> visitNoType) {
        final ComposableTypeVisitor<OUT, IN> tmp = new ComposableTypeVisitor<>();
        tmp.visitNoType = visitNoType;
        return tmp;
    }

    public static <OUT, IN> ComposableTypeVisitor<OUT, IN> ofVisitUnknown(final BiFunction<TypeMirror, IN, OUT> visitUnknown) {
        final ComposableTypeVisitor<OUT, IN> tmp = new ComposableTypeVisitor<>();
        tmp.visitUnknown = visitUnknown;
        return tmp;
    }

    public static <OUT, IN> ComposableTypeVisitor<OUT, IN> ofVisitUnion(final BiFunction<UnionType, IN, OUT> visitUnion) {
        final ComposableTypeVisitor<OUT, IN> tmp = new ComposableTypeVisitor<>();
        tmp.visitUnion = visitUnion;
        return tmp;
    }

    public static <OUT, IN> ComposableTypeVisitor<OUT, IN> ofVisitIntersection(final BiFunction<IntersectionType, IN, OUT> visitIntersection) {
        final ComposableTypeVisitor<OUT, IN> tmp = new ComposableTypeVisitor<>();
        tmp.visitIntersection = visitIntersection;
        return tmp;
    }


}
