package cn.procsl.ping.boot.agent.workspace;

import cn.procsl.ping.boot.common.ErrorEntity;

/** 业务异常，携带明确的状态码与错误码。 */
public class WorkspaceException extends RuntimeException implements ErrorEntity {

    private final int statusCode;
    private final String code;

    public WorkspaceException(int statusCode, String code, String message) {
        this(statusCode, code, message, null);
    }

    public WorkspaceException(int statusCode, String code, String message, Throwable cause) {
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
}
