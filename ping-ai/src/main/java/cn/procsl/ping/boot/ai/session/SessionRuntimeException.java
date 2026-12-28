package cn.procsl.ping.boot.ai.session;

public class SessionRuntimeException extends RuntimeException {

    private final String code;

    public SessionRuntimeException(String code, String message) {
        super(message);
        this.code = code;
    }

    public SessionRuntimeException(String code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public String code() {
        return code;
    }
}
