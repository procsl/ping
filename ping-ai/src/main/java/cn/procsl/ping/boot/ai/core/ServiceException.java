package cn.procsl.ping.boot.ai.core;

/** 业务异常，携带明确的状态码与错误码。 */
public class ServiceException extends RuntimeException {

    private final int statusCode;
    private final String code;

    public ServiceException(int statusCode, String code, String message) {
        super(message);
        this.statusCode = statusCode;
        this.code = code;
    }

    public int getStatusCode() {
        return statusCode;
    }

    public String getCode() {
        return code;
    }
}
