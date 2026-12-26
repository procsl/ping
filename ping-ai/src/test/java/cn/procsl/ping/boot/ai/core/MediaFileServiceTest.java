package cn.procsl.ping.boot.ai.core;
import cn.procsl.ping.boot.ai.media.MediaFileService;
import cn.procsl.ping.boot.ai.common.ServiceException;

import cn.procsl.ping.boot.ai.domain.MediaFile;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("文件存储引用保护与去重端口")
class MediaFileServiceTest {

    @Test
    @DisplayName("查询端口报告被引用时禁止删除文件，且测试路径不再跳过引用保护")
    @SuppressWarnings("unchecked")
    void enforcesReferenceProtectionThroughGateway() {
        JpaRepository<MediaFile, String> repo = mock(JpaRepository.class);
        Map<String, MediaFile> store = new HashMap<>();
        when(repo.save(any(MediaFile.class))).thenAnswer(inv -> {
            MediaFile file = inv.getArgument(0);
            store.put(file.getId(), file);
            return file;
        });
        when(repo.findById(anyString())).thenAnswer(inv ->
            Optional.ofNullable(store.get(inv.getArgument(0, String.class))));
        when(repo.findAllById(any())).thenAnswer(inv -> {
            List<MediaFile> list = new ArrayList<>();
            for (String id : (Iterable<String>) inv.getArgument(0)) {
                if (store.containsKey(id)) {
                    list.add(store.get(id));
                }
            }
            return list;
        });
        TestMediaQueryGateways.Gateway gateway = TestMediaQueryGateways.fromRepository(repo);
        MediaFileService files = new MediaFileService(repo, 10_000L, gateway);
        MediaFileService.FileInfo stored = files.store("note.txt", "text/plain", "hello".getBytes());
        gateway.markReferenced(stored.id());

        ServiceException error = assertThrows(ServiceException.class,
            () -> files.delete(stored.id()));
        assertEquals(409, error.getStatusCode());
        assertEquals("FILE_IN_USE", error.getCode());
    }

    @Test
    @DisplayName("内容哈希与类型相同时复用已有元数据且不新增文件")
    @SuppressWarnings("unchecked")
    void reusesExistingFileMetadata() {
        JpaRepository<MediaFile, String> repo = mock(JpaRepository.class);
        Map<String, MediaFile> store = new HashMap<>();
        when(repo.save(any(MediaFile.class))).thenAnswer(inv -> {
            MediaFile file = inv.getArgument(0);
            store.put(file.getId(), file);
            return file;
        });
        when(repo.findAll()).thenAnswer(inv -> new ArrayList<>(store.values()));
        TestMediaQueryGateways.Gateway gateway = TestMediaQueryGateways.fromRepository(repo);
        MediaFileService files = new MediaFileService(repo, 10_000L, gateway);
        byte[] data = "same-content".getBytes();
        MediaFileService.FileInfo first = files.store("a.txt", "text/plain", data);
        MediaFileService.FileInfo second = files.store("b.txt", "text/plain", data);

        assertEquals(first.id(), second.id());
        assertEquals(1, store.size());
    }
}
