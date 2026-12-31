package cn.procsl.ping.boot.common;

public interface ErrorEntity {

    String getCode();

    String getMessage();

    default int getStatusCode() {
        return 400;
    }
}
