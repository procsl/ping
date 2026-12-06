package cn.procsl.ping.apt.repository;

import cn.procsl.ping.apt.testing.AptTestCompiler;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link RepositoryCreatorHandler} 端到端测试: 用真实 javac + 处理器编译字符串源码, 断言生成的仓库。
 */
class RepositoryCreatorHandlerTest {

    private static final String RC = "cn.procsl.ping.boot.jpa.support.RepositoryCreator";
    private static final String JPA_REPO = "org.springframework.data.jpa.repository.JpaRepository";
    private static final String JPA_SPEC = "org.springframework.data.jpa.repository.JpaSpecificationExecutor";

    @Test
    void 默认生成JpaRepository与JpaSpecificationExecutor() {
        var result = AptTestCompiler.compileWithRepositoryInterfaceContributor("com.example.User", """
            package com.example;
            import jakarta.persistence.Entity;
            import jakarta.persistence.Id;
            import %s;
            @Entity
            @RepositoryCreator
            public class User {
                @Id private Long id;
                private String name;
                public Long getId() { return id; }
                public void setId(Long id) { this.id = id; }
                public String getName() { return name; }
                public void setName(String name) { this.name = name; }
            }
            """.formatted(RC));

        assertTrue(result.success(), () -> "应编译成功, 但有错误: " + result.errors());
        assertTrue(result.errors().isEmpty(), () -> "不应有错误: " + result.errors());

        var generated = result.generatedSource("com.example.repository.UserRepository");
        assertTrue(generated.isPresent(), () -> "应生成 UserRepository, 实际生成: " + result.generatedSources().keySet());
        String src = generated.get();

        assertTrue(src.contains("public interface UserRepository"), src);
        assertTrue(src.contains("JpaRepository<User, Long>"), "应继承 JpaRepository<User, Long>: " + src);
        assertTrue(src.contains("JpaSpecificationExecutor<User>"), "默认应继承 JpaSpecificationExecutor: " + src);
        assertTrue(src.contains("@Repository"), src);
        assertTrue(src.contains("@Generated"), src);
        assertTrue(src.contains("package com.example.repository"), src);
        // @Indexed 存在于 classpath 时应添加
        assertTrue(src.contains("@Indexed"), src);
        // 可复现构建: 不再写时间戳
        assertFalse(src.contains("date ="), "不应生成 date 时间戳: " + src);

        assertTrue(result.generatedSourcesCompile(), "生成的源码应能自身编译");
    }

    @Test
    void Id标在getter上时主键取返回类型而非方法类型() {
        var result = compileEntity("""
            @Entity
            @RepositoryCreator
            public class Account {
                private Long id;
                @Id
                public Long getId() { return id; }
                public void setId(Long id) { this.id = id; }
            }
            """);
        assertTrue(result.success(), () -> "错误: " + result.errors());
        String src = result.generatedSource("com.example.repository.AccountRepository").orElseThrow();
        assertTrue(src.contains("JpaRepository<Account, Long>"), "主键应为返回类型 Long, 而非 ExecutableType: " + src);
        assertFalse(src.contains("()Long"), src);
    }

    @Test
    void Id继承自父类() {
        var result = compileWithExtra("com.example.Base", """
            package com.example;
            import jakarta.persistence.MappedSuperclass;
            import jakarta.persistence.Id;
            @MappedSuperclass
            public class Base {
                @Id protected Long id;
            }
            """, "com.example.Widget", """
            package com.example;
            import jakarta.persistence.Entity;
            import %s;
            @Entity
            @RepositoryCreator
            public class Widget extends Base {}
            """.formatted(RC));
        assertTrue(result.success(), () -> "错误: " + result.errors());
        String src = result.generatedSource("com.example.repository.WidgetRepository").orElseThrow();
        assertTrue(src.contains("JpaRepository<Widget, Long>"), src);
    }

    @Test
    void Id继承自泛型父类时按子类实参解析() {
        var result = compileWithExtra("com.example.Base", """
            package com.example;
            import jakarta.persistence.MappedSuperclass;
            import jakarta.persistence.Id;
            @MappedSuperclass
            public class Base<T> {
                @Id protected T id;
            }
            """, "com.example.Widget", """
            package com.example;
            import jakarta.persistence.Entity;
            import %s;
            @Entity
            @RepositoryCreator
            public class Widget extends Base<Long> {}
            """.formatted(RC));
        assertTrue(result.success(), () -> "错误: " + result.errors());
        String src = result.generatedSource("com.example.repository.WidgetRepository").orElseThrow();
        assertTrue(src.contains("JpaRepository<Widget, Long>"),
            "泛型父类 @Id T 应按子类实参解析为 Long, 而非 T: " + src);
        assertFalse(src.contains("JpaRepository<Widget, T>"), src);
    }

    @Test
    void EmbeddedId复合主键() {
        var result = compileWithExtra("com.example.WidgetId", """
            package com.example;
            import jakarta.persistence.Embeddable;
            @Embeddable
            public class WidgetId {
                private Long a;
                private Long b;
            }
            """, "com.example.Widget", """
            package com.example;
            import jakarta.persistence.Entity;
            import jakarta.persistence.EmbeddedId;
            import %s;
            @Entity
            @RepositoryCreator
            public class Widget {
                @EmbeddedId private WidgetId id;
            }
            """.formatted(RC));
        assertTrue(result.success(), () -> "错误: " + result.errors());
        String src = result.generatedSource("com.example.repository.WidgetRepository").orElseThrow();
        assertTrue(src.contains("JpaRepository<Widget, WidgetId>"), src);
    }

    @Test
    void IdClass复合主键() {
        var result = compileWithExtra("com.example.WidgetId", """
            package com.example;
            public class WidgetId {
                private Long a;
                private Long b;
            }
            """, "com.example.Widget", """
            package com.example;
            import jakarta.persistence.Entity;
            import jakarta.persistence.Id;
            import jakarta.persistence.IdClass;
            import %s;
            @Entity
            @IdClass(WidgetId.class)
            @RepositoryCreator
            public class Widget {
                @Id private Long a;
                @Id private Long b;
            }
            """.formatted(RC));
        assertTrue(result.success(), () -> "错误: " + result.errors());
        String src = result.generatedSource("com.example.repository.WidgetRepository").orElseThrow();
        assertTrue(src.contains("JpaRepository<Widget, WidgetId>"), src);
    }

    @Test
    void 无法确定主键时报错() {
        var result = compileEntity("""
            @Entity
            @RepositoryCreator
            public class NoId {
                private Long id;
            }
            """);
        assertTrue(result.hasErrorContaining("无法确定主键"), () -> "应报错, 实际: " + result.diagnostics());
        assertFalse(result.success(), "无法确定主键应导致编译失败");
    }

    @Test
    void repositories显式空数组不生成任何父接口() {
        var result = compileEntity("""
            @Entity
            @RepositoryCreator(repositories = {})
            public class Plain {
                @jakarta.persistence.Id private Long id;
            }
            """);
        assertTrue(result.success(), () -> "错误: " + result.errors());
        String src = result.generatedSource("com.example.repository.PlainRepository").orElseThrow();
        assertFalse(src.contains("JpaRepository"), "显式空 repositories 不应套用默认值: " + src);
        assertFalse(src.contains("JpaSpecificationExecutor"), src);
        assertTrue(src.contains("public interface PlainRepository"), src);
        assertTrue(src.contains("@Repository"), src);
        assertTrue(result.generatedSourcesCompile(), "空接口也应可编译");
    }

    @Test
    void 仅生成JpaSpecificationExecutor时不要求主键() {
        var result = compileEntity("""
            @Entity
            @RepositoryCreator(repositories = %s.class)
            public class NoId {
                private Long id;
            }
            """.formatted(JPA_SPEC));
        assertTrue(result.success(), () -> "不需要主键的仓库不应因无 @Id 报错: " + result.errors());
        String src = result.generatedSource("com.example.repository.NoIdRepository").orElseThrow();
        assertTrue(src.contains("JpaSpecificationExecutor<NoId>"), src);
        assertFalse(src.contains("JpaRepository<"), src);
    }

    @Test
    void 各种SpringData仓库类型映射() {
        String[] repos = {
            "org.springframework.data.jpa.repository.JpaRepository",
            "org.springframework.data.repository.ListCrudRepository",
            "org.springframework.data.repository.ListPagingAndSortingRepository",
            "org.springframework.data.repository.CrudRepository",
            "org.springframework.data.repository.Repository"
        };
        for (String repo : repos) {
            var result = compileEntity("""
                @Entity
                @RepositoryCreator(repositories = %s.class)
                public class Thing {
                    @jakarta.persistence.Id private Long id;
                }
                """.formatted(repo));
            assertTrue(result.success(), () -> repo + " 应可生成: " + result.errors());
            String src = result.generatedSource("com.example.repository.ThingRepository").orElseThrow();
            String simple = repo.substring(repo.lastIndexOf('.') + 1);
            assertTrue(src.contains(simple + "<Thing, Long>"), () -> repo + " 应映射为 <Thing, Long>: " + src);
        }
    }

    @Test
    void QueryByExampleExecutor仅需要实体类型() {
        var result = compileEntity("""
            @Entity
            @RepositoryCreator(repositories = org.springframework.data.repository.query.QueryByExampleExecutor.class)
            public class Thing {
                @jakarta.persistence.Id private Long id;
            }
            """);
        assertTrue(result.success(), () -> "错误: " + result.errors());
        String src = result.generatedSource("com.example.repository.ThingRepository").orElseThrow();
        assertTrue(src.contains("QueryByExampleExecutor<Thing>"), src);
    }

    @Test
    void 未知仓库类型报错() {
        var result = compileWithExtra("com.example.CustomRepo", """
            package com.example;
            public interface CustomRepo {}
            """, "com.example.Thing", """
            package com.example;
            import jakarta.persistence.Entity;
            import %s;
            @Entity
            @RepositoryCreator(repositories = CustomRepo.class)
            public class Thing {
                @jakarta.persistence.Id private Long id;
            }
            """.formatted(RC));
        assertTrue(result.hasErrorContaining("无法处理的仓库类型"), () -> "实际: " + result.diagnostics());
    }

    @Test
    void 自定义仓库名与包名() {
        var result = compileEntity("""
            @Entity
            @RepositoryCreator(repositoryName = "UserDao", packageName = "com.example.dao")
            public class User {
                @jakarta.persistence.Id private Long id;
            }
            """);
        assertTrue(result.success(), () -> "错误: " + result.errors());
        assertTrue(result.generatedSource("com.example.dao.UserDao").isPresent(),
            () -> "实际生成: " + result.generatedSources().keySet());
    }

    @Test
    void 非法仓库名报错() {
        var result = compileEntity("""
            @Entity
            @RepositoryCreator(repositoryName = "not a name!")
            public class User {
                @jakarta.persistence.Id private Long id;
            }
            """);
        assertTrue(result.hasErrorContaining("非法的 repositoryName"), () -> "实际: " + result.diagnostics());
    }

    @Test
    void 重复注解生成多个仓库_容器规范名() {
        var result = compileEntity("""
            @Entity
            @RepositoryCreator(repositoryName = "UserReadRepository", repositories = %s.class)
            @RepositoryCreator(repositoryName = "UserWriteRepository", repositories = %s.class)
            public class User {
                @jakarta.persistence.Id private Long id;
            }
            """.formatted(JPA_SPEC, JPA_REPO));
        assertTrue(result.success(), () -> "重复 @RepositoryCreator 应生成多个仓库: " + result.errors());
        assertTrue(result.errors().isEmpty(), () -> result.errors().toString());
        assertTrue(result.generatedSource("com.example.repository.UserReadRepository").isPresent(),
            () -> "实际生成: " + result.generatedSources().keySet());
        assertTrue(result.generatedSource("com.example.repository.UserWriteRepository").isPresent(),
            () -> "实际生成: " + result.generatedSources().keySet());
        // 只生成各自指定的父接口
        String read = result.generatedSource("com.example.repository.UserReadRepository").orElseThrow();
        assertTrue(read.contains("JpaSpecificationExecutor<User>"), read);
        assertFalse(read.contains("JpaRepository<"), read);
    }

    @Test
    void 显式RepositoryCreators容器() {
        var result = compileEntity("""
            @Entity
            @%s.RepositoryCreators({
                @RepositoryCreator(repositoryName = "ARepository", repositories = %s.class),
                @RepositoryCreator(repositoryName = "BRepository", repositories = %s.class)
            })
            public class User {
                @jakarta.persistence.Id private Long id;
            }
            """.formatted(RC, JPA_SPEC, JPA_REPO));
        assertTrue(result.success(), () -> "错误: " + result.errors());
        assertTrue(result.generatedSource("com.example.repository.ARepository").isPresent(),
            () -> "实际生成: " + result.generatedSources().keySet());
        assertTrue(result.generatedSource("com.example.repository.BRepository").isPresent(),
            () -> "实际生成: " + result.generatedSources().keySet());
    }

    @Test
    void 重复注解默认名冲突报错() {
        var result = compileEntity("""
            @Entity
            @RepositoryCreator(repositories = %s.class)
            @RepositoryCreator(repositories = %s.class)
            public class User {
                @jakarta.persistence.Id private Long id;
            }
            """.formatted(JPA_SPEC, JPA_REPO));
        // 两个都用默认名 UserRepository -> 第二个写入失败 -> ERROR
        assertTrue(result.hasErrorContaining("Write java file error"), () -> "实际: " + result.diagnostics());
        assertFalse(result.success());
    }

    @Test
    void 嵌套实体_包名解析不NPE() {
        var result = AptTestCompiler.compileWithRepositoryInterfaceContributor("com.example.Outer", """
            package com.example;
            import jakarta.persistence.Entity;
            import %s;
            public class Outer {
                @Entity
                @RepositoryCreator
                public static class Inner {
                    @jakarta.persistence.Id private Long id;
                }
            }
            """.formatted(RC));
        assertTrue(result.success(), () -> "嵌套实体不应 NPE: " + result.errors());
        assertTrue(result.generatedSource("com.example.repository.InnerRepository").isPresent(),
            () -> "应生成 InnerRepository, 实际: " + result.generatedSources().keySet());
        assertTrue(result.generatedSourcesCompile(), "嵌套实体生成代码应可编译");
    }

    @Test
    void 非实体类标注发出警告但仍生成() {
        var result = compileEntity("""
            @RepositoryCreator
            public class NotAnEntity {
                @jakarta.persistence.Id private Long id;
            }
            """);
        assertTrue(result.hasWarningContaining("@jakarta.persistence.Entity"), () -> "应警告非实体: " + result.diagnostics());
        assertTrue(result.generatedSource("com.example.repository.NotAnEntityRepository").isPresent());
    }

    @Test
    void 生成结果可复现_无时间戳() {
        String source = """
            package com.example;
            import jakarta.persistence.Entity;
            import %s;
            @Entity
            @RepositoryCreator
            public class User {
                @jakarta.persistence.Id private Long id;
            }
            """.formatted(RC);
        var r1 = AptTestCompiler.compileWithRepositoryInterfaceContributor("com.example.User", source);
        var r2 = AptTestCompiler.compileWithRepositoryInterfaceContributor("com.example.User", source);
        assertTrue(r1.success() && r2.success());
        assertEquals(r1.generatedSource("com.example.repository.UserRepository").orElseThrow(),
            r2.generatedSource("com.example.repository.UserRepository").orElseThrow(),
            "相同输入应产生完全相同的输出(可复现构建)");
    }


    @Test
    void Id继承自父类getter() {
        var result = compileWithExtra("com.example.Base", """
            package com.example;
            import jakarta.persistence.MappedSuperclass;
            import jakarta.persistence.Id;
            @MappedSuperclass
            public class Base {
                private Long id;
                @Id public Long getId() { return id; }
                public void setId(Long id) { this.id = id; }
            }
            """, "com.example.Widget", """
            package com.example;
            import jakarta.persistence.Entity;
            import %s;
            @Entity
            @RepositoryCreator
            public class Widget extends Base {}
            """.formatted(RC));
        assertTrue(result.success(), () -> "错误: " + result.errors());
        String src = result.generatedSource("com.example.repository.WidgetRepository").orElseThrow();
        assertTrue(src.contains("JpaRepository<Widget, Long>"), src);
    }

    @Test
    void String主键() {
        var result = compileEntity("""
            @Entity
            @RepositoryCreator
            public class Token {
                @jakarta.persistence.Id private String id;
            }
            """);
        assertTrue(result.success(), () -> "错误: " + result.errors());
        String src = result.generatedSource("com.example.repository.TokenRepository").orElseThrow();
        assertTrue(src.contains("JpaRepository<Token, String>"), src);
    }

    @Test
    void EmbeddedId标在getter上() {
        var result = compileWithExtra("com.example.WidgetId", """
            package com.example;
            import jakarta.persistence.Embeddable;
            @Embeddable
            public class WidgetId { private Long a; private Long b; }
            """, "com.example.Widget", """
            package com.example;
            import jakarta.persistence.Entity;
            import jakarta.persistence.EmbeddedId;
            import %s;
            @Entity
            @RepositoryCreator
            public class Widget {
                private WidgetId id;
                @EmbeddedId public WidgetId getId() { return id; }
                public void setId(WidgetId id) { this.id = id; }
            }
            """.formatted(RC));
        assertTrue(result.success(), () -> "错误: " + result.errors());
        String src = result.generatedSource("com.example.repository.WidgetRepository").orElseThrow();
        assertTrue(src.contains("JpaRepository<Widget, WidgetId>"), src);
    }

    // ---- helpers ----

    private static AptTestCompiler.CompilationResult compileEntity(String body) {
        String src = """
            package com.example;
            import jakarta.persistence.Entity;
            import jakarta.persistence.Id;
            import jakarta.persistence.EmbeddedId;
            import jakarta.persistence.IdClass;
            import %s;
            %s
            """.formatted(RC, body);
        // 需要从 body 推断类名: 取 "public class Xxx" 后那个词
        String className = extractClassName(body);
        return AptTestCompiler.compileWithRepositoryInterfaceContributor("com.example." + className, src);
    }

    private static AptTestCompiler.CompilationResult compileWithExtra(String extraName, String extraSrc,
                                                                     String mainName, String mainSrc) {
        return AptTestCompiler.compileWithRepositoryInterfaceContributor(Map.of(extraName, extraSrc, mainName, mainSrc));
    }

    private static String extractClassName(String body) {
        int idx = body.indexOf("class ");
        String rest = body.substring(idx + "class ".length()).stripLeading();
        int end = 0;
        while (end < rest.length() && (Character.isJavaIdentifierPart(rest.charAt(end)))) {
            end++;
        }
        return rest.substring(0, end);
    }

}
