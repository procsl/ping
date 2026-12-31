package cn.procsl.ping.boot.setting.domain;

import cn.procsl.ping.boot.common.ErrorEntity;
import lombok.Getter;

@Getter
public class SettingException extends RuntimeException implements ErrorEntity {

    private final String code;
    private final int statusCode;

    public SettingException(String code, String message) {
        this(code, message, 400);
    }

    public SettingException(String code, String message, int statusCode) {
        super(message);
        this.code = code;
        this.statusCode = statusCode;
    }
}
