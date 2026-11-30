package cn.procsl.ping.boot.jpa.support;

import java.lang.annotation.Documented;
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 测试用 stub: 复制自 ping-jpa 的 {@code cn.procsl.ping.boot.jpa.support.RepositoryCreator}。
 * <p>
 * ping-apt 是独立工程, 构建时无法依赖 ping-jpa; 但处理器只按**名字**匹配该注解,
 * 因此在测试源里提供同包同名 stub 即可端到端验证。
 */
@Documented
@Target(java.lang.annotation.ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Repeatable(RepositoryCreator.RepositoryCreators.class)
public @interface RepositoryCreator {

    /** 待生成的仓库接口; 默认 JpaRepository + JpaSpecificationExecutor(与 ping-jpa 一致) */
    Class<?>[] repositories() default {org.springframework.data.jpa.repository.JpaRepository.class,
        org.springframework.data.jpa.repository.JpaSpecificationExecutor.class};

    String repositoryName() default "";

    String packageName() default "";

    @Documented
    @Target(java.lang.annotation.ElementType.TYPE)
    @Retention(RetentionPolicy.RUNTIME)
    @interface RepositoryCreators {

        RepositoryCreator[] value();

    }
}
