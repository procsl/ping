package cn.procsl.ping.boot.ai.media;

import java.util.Collection;
import java.util.List;

/** 文件元数据投影与引用查询端口，避免读取二进制 LOB。 */
public interface MediaFileQueryGateway {

    MediaFileService.FileInfo findReusable(String digest, String contentType);

    List<MediaFileService.FileInfo> describeMetadata(Collection<String> ids);

    boolean isReferenced(String fileId);
}
