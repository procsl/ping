package cn.procsl.ping.boot.ai.media;
import cn.procsl.ping.boot.ai.domain.MediaFile;

import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;

/** 基于 JPA 的文件元数据与引用查询实现。 */
@Component
public class JpaMediaFileQueryGateway implements MediaFileQueryGateway {

    private final EntityManager entityManager;

    public JpaMediaFileQueryGateway(EntityManager entityManager) {
        this.entityManager = Objects.requireNonNull(entityManager, "entityManager 不能为空");
    }

    @Override
    public MediaFileService.FileInfo findReusable(String digest, String contentType) {
        List<Object[]> rows = entityManager.createQuery(
                "select f.id, f.fileName, f.contentType, f.size, f.sha256, f.createdAt "
                    + "from MediaFile f where f.sha256 = :sha and f.contentType = :type order by f.createdAt desc",
                Object[].class)
            .setParameter("sha", digest)
            .setParameter("type", contentType)
            .setMaxResults(1)
            .getResultList();
        return rows.isEmpty() ? null : toInfo(rows.get(0));
    }

    @Override
    public List<MediaFileService.FileInfo> describeMetadata(Collection<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        List<Object[]> rows = entityManager.createQuery(
                "select f.id, f.fileName, f.contentType, f.size, f.sha256, f.createdAt "
                    + "from MediaFile f where f.id in :ids", Object[].class)
            .setParameter("ids", ids)
            .getResultList();
        List<MediaFileService.FileInfo> result = new ArrayList<>(rows.size());
        for (Object[] row : rows) {
            result.add(toInfo(row));
        }
        return result;
    }

    @Override
    public boolean isReferenced(String fileId) {
        Long count = entityManager.createQuery(
                "select count(e) from SessionEvent e where e.eventJson like :pattern escape '\\'",
                Long.class)
            .setParameter("pattern", "%" + escapeLike(fileId) + "%")
            .getSingleResult();
        return count != null && count > 0;
    }

    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private static MediaFileService.FileInfo toInfo(Object[] row) {
        return new MediaFileService.FileInfo((String) row[0], (String) row[1], (String) row[2],
            ((Number) row[3]).longValue(), (String) row[4], (Instant) row[5]);
    }
}
