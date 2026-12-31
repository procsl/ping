package cn.procsl.ping.boot.file.domain;

import cn.procsl.ping.boot.common.utils.Base62;

import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

public class FilePathCodec {

    private static final Pattern BASE62_PATTERN = Pattern.compile("^[0-9A-Za-z]{1,1024}$");
    private static final int MAX_ENCODED_LENGTH = 1024;

    private final Base62 base62 = Base62.createInstance();

    public String encode(String path) {
        String normalized = FilePaths.normalize(path);
        return new String(base62.encode(normalized.getBytes(StandardCharsets.UTF_8)),
            StandardCharsets.US_ASCII);
    }

    public String decode(String encoded) {
        if (encoded == null || encoded.length() > MAX_ENCODED_LENGTH
            || !BASE62_PATTERN.matcher(encoded).matches()) {
            throw invalid();
        }
        final byte[] bytes;
        try {
            bytes = base62.decode(encoded.getBytes(StandardCharsets.US_ASCII));
        } catch (RuntimeException error) {
            throw new FileException(400, "INVALID_PATH", "非法的文件路径编码", error);
        }
        final String decoded;
        try {
            decoded = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException error) {
            throw new FileException(400, "INVALID_PATH", "非法的文件路径编码", error);
        }
        String path = FilePaths.normalize(decoded);
        if (!encode(path).equals(encoded)) {
            throw invalid();
        }
        return path;
    }

    private static FileException invalid() {
        return new FileException(400, "INVALID_PATH", "非法的文件路径参数");
    }
}
