package org.springframework.boot.autoconfigure;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 测试用 stub: Spring Boot 的 {@code @SpringBootApplication}。
 * <p>
 * ping-apt 独立构建、不依赖 spring-boot; 处理器按**规范名**
 * {@code org.springframework.boot.autoconfigure.SpringBootApplication} 匹配, 测试提供同包同名 stub。
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface SpringBootApplication {
    String value() default "";
}
