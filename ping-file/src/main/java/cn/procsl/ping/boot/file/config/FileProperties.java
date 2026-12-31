package cn.procsl.ping.boot.file.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;

import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

@Getter
@Setter
@ConfigurationProperties(prefix = "ping.file")
public class FileProperties {

    private DataSize maxSize = DataSize.ofMegabytes(20);

    private String tempDir = "/temp";

    private Duration tempTtl = Duration.ofHours(24);

    private Duration tempCleanInterval = Duration.ofMinutes(30);

    private boolean tempCleanEnabled = true;

    private int tempCleanBatchSize = 500;

    private String tempStorage = "local-temp";

    private String defaultStorage = "local-default";

    private Map<String, Storage> storages = new LinkedHashMap<>();

    @Getter
    @Setter
    public static class Storage {

        private String type = "local";

        private Path rootDir;
    }
}
