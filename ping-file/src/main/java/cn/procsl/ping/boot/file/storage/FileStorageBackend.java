package cn.procsl.ping.boot.file.storage;

import java.io.InputStream;
import java.io.OutputStream;

public interface FileStorageBackend {

    InputStream open(String key, long offset, long length);

    OutputStream create(String key, String contentType);

    void delete(String key);
}
