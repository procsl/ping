package cn.procsl.ping.app;

import cn.procsl.ping.boot.file.api.FileController;
import cn.procsl.ping.boot.file.repository.FileMetadataRepository;
import cn.procsl.ping.boot.file.service.FileStorage;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@SpringBootTest(
    classes = TestDistributeApplication.class,
    webEnvironment = SpringBootTest.WebEnvironment.MOCK,
    properties = {
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.profiles.active=h2,openapi",
        "springdoc.api-docs.enabled=true",
        "spring.autoconfigure.exclude=cn.procsl.ping.boot.ui.UIAutoConfiguration",
        "spring.main.banner-mode=off"
    }
)
class FileModuleAssemblyTest {

    @Autowired
    private FileStorage fileStorage;

    @Autowired
    private FileController controller;

    @Autowired
    private FileMetadataRepository repository;

    @Test
    void fileModuleLoadsWithAggregateApplication() {
        assertNotNull(this.fileStorage);
        assertNotNull(this.controller);
        assertEquals(0, this.repository.count());
    }
}
