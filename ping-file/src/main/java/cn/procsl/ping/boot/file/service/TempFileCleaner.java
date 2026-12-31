package cn.procsl.ping.boot.file.service;

import org.springframework.scheduling.annotation.Scheduled;

public class TempFileCleaner {

    private final FileStorage fileStorage;

    public TempFileCleaner(FileStorage fileStorage) {
        this.fileStorage = fileStorage;
    }

    @Scheduled(fixedDelayString = "${ping.file.temp-clean-interval:30m}",
        initialDelayString = "${ping.file.temp-clean-interval:30m}")
    public void cleanExpired() {
        this.fileStorage.cleanExpired();
    }
}
