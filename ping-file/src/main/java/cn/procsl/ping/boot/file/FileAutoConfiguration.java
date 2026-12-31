package cn.procsl.ping.boot.file;

import cn.procsl.ping.boot.file.config.FileProperties;
import cn.procsl.ping.boot.file.domain.FilePathCodec;
import cn.procsl.ping.boot.file.repository.FileMetadataRepository;
import cn.procsl.ping.boot.file.service.FileStorage;
import cn.procsl.ping.boot.file.service.TempFileCleaner;
import cn.procsl.ping.boot.file.storage.FileStorageBackend;
import cn.procsl.ping.boot.file.storage.LocalFileStorageBackend;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.data.repository.config.BootstrapMode;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

@AutoConfiguration(after = WebMvcAutoConfiguration.class)
@EnableTransactionManagement
@EnableScheduling
@EnableConfigurationProperties(FileProperties.class)
@EntityScan(basePackages = "cn.procsl.ping.boot.file.domain")
@EnableJpaRepositories(basePackages = "cn.procsl.ping.boot.file.repository", bootstrapMode = BootstrapMode.LAZY)
@ComponentScan(basePackages = "cn.procsl.ping.boot.file.api")
public class FileAutoConfiguration {

    @Bean
    public Map<String, FileStorageBackend> fileStorageBackends(FileProperties properties) {
        Map<String, FileProperties.Storage> definitions = new LinkedHashMap<>(properties.getStorages());
        ensureDefinition(definitions, properties.getTempStorage(), "local-temp",
            Path.of("./data/file-temp"));
        ensureDefinition(definitions, properties.getDefaultStorage(), "local-default",
            Path.of("./data/files"));

        Map<String, FileStorageBackend> backends = new LinkedHashMap<>();
        for (Map.Entry<String, FileProperties.Storage> entry : definitions.entrySet()) {
            FileProperties.Storage definition = entry.getValue();
            String type = definition.getType() == null ? "local" : definition.getType().toLowerCase(Locale.ROOT);
            if (!"local".equals(type)) {
                throw new IllegalStateException("不支持的文件存储类型: " + definition.getType()
                    + "（存储实例: " + entry.getKey() + "）");
            }
            Path rootDir = definition.getRootDir() != null ? definition.getRootDir() : defaultRootDir(entry.getKey());
            if (rootDir == null) {
                throw new IllegalStateException("本地存储缺少 root-dir 配置: " + entry.getKey());
            }
            definition.setRootDir(rootDir);
            backends.put(entry.getKey(), new LocalFileStorageBackend(rootDir));
        }
        return Map.copyOf(backends);
    }

    @Bean
    public FileStorage fileStorage(FileProperties properties,
                                   @Qualifier("fileStorageBackends") Map<String, FileStorageBackend> backends,
                                   FileMetadataRepository repository,
                                   PlatformTransactionManager transactionManager) {
        Map<String, FileStorageBackend> mounts = new LinkedHashMap<>();
        mounts.put("/", backends.get(properties.getDefaultStorage()));
        mounts.put(properties.getTempDir(), backends.get(properties.getTempStorage()));
        return new FileStorage(mounts, repository, transactionManager, properties);
    }

    @Bean
    @ConditionalOnProperty(name = "ping.file.temp-clean-enabled", havingValue = "true", matchIfMissing = true)
    public TempFileCleaner tempFileCleaner(FileStorage fileStorage) {
        return new TempFileCleaner(fileStorage);
    }

    @Bean
    public FilePathCodec filePathCodec() {
        return new FilePathCodec();
    }

    private static void ensureDefinition(Map<String, FileProperties.Storage> definitions,
                                         String storageId, String defaultId, Path defaultRoot) {
        if (storageId == null || storageId.isBlank()) {
            throw new IllegalStateException("存储实例标识不能为空");
        }
        if (definitions.containsKey(storageId)) {
            FileProperties.Storage existing = definitions.get(storageId);
            if (existing.getRootDir() == null && storageId.equals(defaultId)) {
                existing.setRootDir(defaultRoot);
            }
            return;
        }
        if (storageId.equals(defaultId)) {
            FileProperties.Storage fallback = new FileProperties.Storage();
            fallback.setType("local");
            fallback.setRootDir(defaultRoot);
            definitions.put(storageId, fallback);
            return;
        }
        throw new IllegalStateException("未配置的文件存储实例: " + storageId);
    }

    private static Path defaultRootDir(String storageId) {
        if ("local-temp".equals(storageId)) {
            return Path.of("./data/file-temp");
        }
        if ("local-default".equals(storageId)) {
            return Path.of("./data/files");
        }
        return null;
    }
}
