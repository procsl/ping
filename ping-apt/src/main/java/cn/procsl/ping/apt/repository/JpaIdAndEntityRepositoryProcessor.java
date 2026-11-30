package cn.procsl.ping.apt.repository;

import com.squareup.javapoet.ClassName;
import com.squareup.javapoet.ParameterizedTypeName;
import com.squareup.javapoet.TypeName;
import com.squareup.javapoet.TypeSpec;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

import javax.annotation.processing.ProcessingEnvironment;
import javax.annotation.processing.RoundEnvironment;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeMirror;
import javax.tools.Diagnostic;

/**
 * 为需要 {@code <ENTITY, ID>} 两个类型参数的 Spring Data 仓库
 * (JpaRepository / CrudRepository / ListCrudRepository / ListPagingAndSortingRepository / Repository ...)
 * 添加父接口。
 * <p>
 * 主键类型无法确定时输出 ERROR 并跳过(不再 NPE)。
 */
@Getter
@RequiredArgsConstructor
final class JpaIdAndEntityRepositoryProcessor implements RepositoryProcessor {

    final private String name;

    @Override
    public void processor(ProcessingEnvironment env, RoundEnvironment roundEnv, TypeElement entity,
                          AnnotationMirror createRepositoryMirror, TypeSpec.Builder builder,
                          DeclaredType repositoryValue, TypeElement repositoryElement, TypeMirror idMirror) {
        if (idMirror == null) {
            // 调用方已输出 ERROR; 这里兜底不 NPE
            env.getMessager().printMessage(Diagnostic.Kind.ERROR,
                "无法生成 " + name + "<" + entity.getQualifiedName() + ", ID>: 无法确定主键类型 ID", entity);
            return;
        }
        TypeName params = ParameterizedTypeName.get(ClassName.get(repositoryElement), TypeName.get(entity.asType()), TypeName.get(idMirror));
        builder.addSuperinterface(params);
    }

}
