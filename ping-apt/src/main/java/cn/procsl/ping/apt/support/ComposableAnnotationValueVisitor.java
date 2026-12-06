package cn.procsl.ping.apt.support;

import lombok.NoArgsConstructor;

import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.AnnotationValue;
import javax.lang.model.element.AnnotationValueVisitor;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.TypeMirror;
import java.util.List;
import java.util.function.BiFunction;

/**
 * 可组合的 {@link AnnotationValueVisitor}: 每种注解值类型对应一个可选回调, 未设置时返回 {@code null}。
 */
@NoArgsConstructor
public class ComposableAnnotationValueVisitor<OUT, IN> implements AnnotationValueVisitor<OUT, IN> {

    private BiFunction<AnnotationValue, IN, OUT> visit;
    private BiFunction<Boolean, IN, OUT> visitBoolean;
    private BiFunction<Byte, IN, OUT> visitByte;
    private BiFunction<Character, IN, OUT> visitChar;
    private BiFunction<Double, IN, OUT> visitDouble;
    private BiFunction<Float, IN, OUT> visitFloat;
    private BiFunction<Integer, IN, OUT> visitInt;
    private BiFunction<Long, IN, OUT> visitLong;
    private BiFunction<Short, IN, OUT> visitShort;
    private BiFunction<String, IN, OUT> visitString;
    private BiFunction<TypeMirror, IN, OUT> visitType;
    private BiFunction<VariableElement, IN, OUT> visitEnumConstant;
    private BiFunction<AnnotationMirror, IN, OUT> visitAnnotation;
    private BiFunction<List<? extends AnnotationValue>, IN, OUT> visitArray;
    private BiFunction<AnnotationValue, IN, OUT> visitUnknown;

    @Override
    public OUT visit(AnnotationValue av, IN in) {
        if (visit != null) {
            return visit.apply(av, in);
        }
        return null;
    }

    @Override
    public OUT visitBoolean(boolean b, IN in) {
        if (visitBoolean != null) {
            return visitBoolean.apply(b, in);
        }
        return null;
    }

    @Override
    public OUT visitByte(byte b, IN in) {
        if (visitByte != null) {
            return visitByte.apply(b, in);
        }
        return null;
    }

    @Override
    public OUT visitChar(char c, IN in) {
        if (visitChar != null) {
            return visitChar.apply(c, in);
        }
        return null;
    }

    @Override
    public OUT visitDouble(double d, IN in) {
        if (visitDouble != null) {
            return visitDouble.apply(d, in);
        }
        return null;
    }

    @Override
    public OUT visitFloat(float f, IN in) {
        if (visitFloat != null) {
            return visitFloat.apply(f, in);
        }
        return null;
    }

    @Override
    public OUT visitInt(int i, IN in) {
        if (visitInt != null) {
            return visitInt.apply(i, in);
        }
        return null;
    }

    @Override
    public OUT visitLong(long i, IN in) {
        if (visitLong != null) {
            return visitLong.apply(i, in);
        }
        return null;
    }

    @Override
    public OUT visitShort(short s, IN in) {
        if (visitShort != null) {
            return visitShort.apply(s, in);
        }
        return null;
    }

    @Override
    public OUT visitString(String s, IN in) {
        if (visitString != null) {
            return visitString.apply(s, in);
        }
        return null;
    }

    @Override
    public OUT visitType(TypeMirror t, IN in) {
        if (visitType != null) {
            return visitType.apply(t, in);
        }
        return null;
    }

    @Override
    public OUT visitEnumConstant(VariableElement c, IN in) {
        if (visitEnumConstant != null) {
            return visitEnumConstant.apply(c, in);
        }
        return null;
    }

    @Override
    public OUT visitAnnotation(AnnotationMirror a, IN in) {
        if (visitAnnotation != null) {
            return visitAnnotation.apply(a, in);
        }
        return null;
    }

    @Override
    public OUT visitArray(List<? extends AnnotationValue> vals, IN in) {
        if (visitArray != null) {
            return visitArray.apply(vals, in);
        }
        return null;
    }

    @Override
    public OUT visitUnknown(AnnotationValue av, IN in) {
        if (visitUnknown != null) {
            return visitUnknown.apply(av, in);
        }
        return null;
    }


    public static <OUT, IN> ComposableAnnotationValueVisitor<OUT, IN> ofVisit(final BiFunction<AnnotationValue, IN, OUT> visit) {
        ComposableAnnotationValueVisitor<OUT, IN> tmp = new ComposableAnnotationValueVisitor<>();
        tmp.visit = visit;
        return tmp;
    }

    public static <OUT, IN> ComposableAnnotationValueVisitor<OUT, IN> ofVisitBoolean(final BiFunction<Boolean, IN, OUT> visitBoolean) {
        ComposableAnnotationValueVisitor<OUT, IN> tmp = new ComposableAnnotationValueVisitor<>();
        tmp.visitBoolean = visitBoolean;
        return tmp;
    }

    public static <OUT, IN> ComposableAnnotationValueVisitor<OUT, IN> ofVisitByte(final BiFunction<Byte, IN, OUT> visitByte) {
        ComposableAnnotationValueVisitor<OUT, IN> tmp = new ComposableAnnotationValueVisitor<>();
        tmp.visitByte = visitByte;
        return tmp;
    }

    public static <OUT, IN> ComposableAnnotationValueVisitor<OUT, IN> ofVisitChar(final BiFunction<Character, IN, OUT> visitChar) {
        ComposableAnnotationValueVisitor<OUT, IN> tmp = new ComposableAnnotationValueVisitor<>();
        tmp.visitChar = visitChar;
        return tmp;
    }

    public static <OUT, IN> ComposableAnnotationValueVisitor<OUT, IN> ofVisitDouble(final BiFunction<Double, IN, OUT> visitDouble) {
        ComposableAnnotationValueVisitor<OUT, IN> tmp = new ComposableAnnotationValueVisitor<>();
        tmp.visitDouble = visitDouble;
        return tmp;
    }

    public static <OUT, IN> ComposableAnnotationValueVisitor<OUT, IN> ofVisitFloat(final BiFunction<Float, IN, OUT> visitFloat) {
        ComposableAnnotationValueVisitor<OUT, IN> tmp = new ComposableAnnotationValueVisitor<>();
        tmp.visitFloat = visitFloat;
        return tmp;
    }

    public static <OUT, IN> ComposableAnnotationValueVisitor<OUT, IN> ofVisitInt(final BiFunction<Integer, IN, OUT> visitInt) {
        ComposableAnnotationValueVisitor<OUT, IN> tmp = new ComposableAnnotationValueVisitor<>();
        tmp.visitInt = visitInt;
        return tmp;
    }

    public static <OUT, IN> ComposableAnnotationValueVisitor<OUT, IN> ofVisitLong(final BiFunction<Long, IN, OUT> visitLong) {
        ComposableAnnotationValueVisitor<OUT, IN> tmp = new ComposableAnnotationValueVisitor<>();
        tmp.visitLong = visitLong;
        return tmp;
    }

    public static <OUT, IN> ComposableAnnotationValueVisitor<OUT, IN> ofVisitShort(final BiFunction<Short, IN, OUT> visitShort) {
        ComposableAnnotationValueVisitor<OUT, IN> tmp = new ComposableAnnotationValueVisitor<>();
        tmp.visitShort = visitShort;
        return tmp;
    }

    public static <OUT, IN> ComposableAnnotationValueVisitor<OUT, IN> ofVisitString(final BiFunction<String, IN, OUT> visitString) {
        ComposableAnnotationValueVisitor<OUT, IN> tmp = new ComposableAnnotationValueVisitor<>();
        tmp.visitString = visitString;
        return tmp;
    }

    public static <OUT, IN> ComposableAnnotationValueVisitor<OUT, IN> ofVisitType(final BiFunction<TypeMirror, IN, OUT> visitType) {
        ComposableAnnotationValueVisitor<OUT, IN> tmp = new ComposableAnnotationValueVisitor<>();
        tmp.visitType = visitType;
        return tmp;
    }

    public static <OUT, IN> ComposableAnnotationValueVisitor<OUT, IN> ofVisitEnumConstant(final BiFunction<VariableElement, IN, OUT> visitEnumConstant) {
        ComposableAnnotationValueVisitor<OUT, IN> tmp = new ComposableAnnotationValueVisitor<>();
        tmp.visitEnumConstant = visitEnumConstant;
        return tmp;
    }

    public static <OUT, IN> ComposableAnnotationValueVisitor<OUT, IN> ofVisitAnnotation(final BiFunction<AnnotationMirror, IN, OUT> visitAnnotation) {
        ComposableAnnotationValueVisitor<OUT, IN> tmp = new ComposableAnnotationValueVisitor<>();
        tmp.visitAnnotation = visitAnnotation;
        return tmp;
    }

    public static <OUT, IN> ComposableAnnotationValueVisitor<OUT, IN> ofVisitArray(final BiFunction<List<? extends AnnotationValue>, IN, OUT> visitArray) {
        ComposableAnnotationValueVisitor<OUT, IN> tmp = new ComposableAnnotationValueVisitor<>();
        tmp.visitArray = visitArray;
        return tmp;
    }

    public static <OUT, IN> ComposableAnnotationValueVisitor<OUT, IN> ofVisitUnknown(final BiFunction<AnnotationValue, IN, OUT> visitUnknown) {
        ComposableAnnotationValueVisitor<OUT, IN> tmp = new ComposableAnnotationValueVisitor<>();
        tmp.visitUnknown = visitUnknown;
        return tmp;
    }


}
