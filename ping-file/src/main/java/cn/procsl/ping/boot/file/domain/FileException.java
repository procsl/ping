package cn.procsl.ping.boot.file.domain;

public class FileException extends RuntimeException {

    private final int statusCode;
    private final String code;

    public FileException(int statusCode, String code, String message) {
        this(statusCode, code, message, null);
    }

    public FileException(int statusCode, String code, String message, Throwable cause) {
        super(message, cause);
        this.statusCode = statusCode;
        this.code = code;
    }

    public int getStatusCode() {
        return statusCode;
    }

    public String getCode() {
        return code;
    }

    public static FileException notFound() {
        return new FileException(404, "FILE_NOT_FOUND", "文件不存在");
    }

    public static FileException tooLarge(long maxSizeBytes) {
        return new FileException(413, "FILE_TOO_LARGE", "文件超过大小限制: " + (maxSizeBytes / 1024) + " KB");
    }
}
