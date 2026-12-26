package cn.procsl.ping.boot.ai.core;
import cn.procsl.ping.boot.ai.media.MediaFileQueryGateway;
import cn.procsl.ping.boot.ai.media.MediaFileService;

import cn.procsl.ping.boot.ai.domain.MediaFile;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

final class TestMediaQueryGateways {

    private TestMediaQueryGateways() {
    }

    static Gateway fromRepository(JpaRepository<MediaFile, String> repo) {
        return new Gateway(repo);
    }

    static final class Gateway implements MediaFileQueryGateway {
        private final JpaRepository<MediaFile, String> repo;
        private final Set<String> referencedIds = new HashSet<>();

        private Gateway(JpaRepository<MediaFile, String> repo) {
            this.repo = repo;
        }

        void markReferenced(String fileId) {
            referencedIds.add(fileId);
        }

        @Override
        public MediaFileService.FileInfo findReusable(String digest, String contentType) {
            return repo.findAll().stream()
                .filter(f -> digest.equals(f.getSha256()) && contentType.equals(f.getContentType()))
                .sorted(Comparator.comparing(MediaFile::getCreatedAt).reversed())
                .findFirst()
                .map(TestMediaQueryGateways::toInfo)
                .orElse(null);
        }

        @Override
        public List<MediaFileService.FileInfo> describeMetadata(Collection<String> ids) {
            List<MediaFileService.FileInfo> result = new ArrayList<>();
            for (MediaFile file : repo.findAllById(ids)) {
                result.add(toInfo(file));
            }
            return result;
        }

        @Override
        public boolean isReferenced(String fileId) {
            return referencedIds.contains(fileId);
        }
    }

    private static MediaFileService.FileInfo toInfo(MediaFile file) {
        Instant created = file.getCreatedAt();
        return new MediaFileService.FileInfo(file.getId(), file.getFileName(), file.getContentType(),
            file.getSize(), file.getSha256(), created);
    }
}
