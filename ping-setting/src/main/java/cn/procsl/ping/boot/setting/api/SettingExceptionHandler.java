package cn.procsl.ping.boot.setting.api;

import cn.procsl.ping.boot.common.ErrorVO;
import cn.procsl.ping.boot.common.ParameterErrorVO;
import cn.procsl.ping.boot.setting.domain.SettingException;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.method.ParameterValidationResult;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;

@RestControllerAdvice(basePackages = "cn.procsl.ping.boot.setting.api")
@Order(Ordered.HIGHEST_PRECEDENCE)
public class SettingExceptionHandler {

    @ExceptionHandler(SettingException.class)
    public ResponseEntity<ErrorVO> handleSettingException(SettingException error) {
        return ResponseEntity.status(error.getStatusCode())
            .body(ErrorVO.builder(error.getCode(), error.getMessage()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ParameterErrorVO> handleBodyValidation(MethodArgumentNotValidException error) {
        ParameterErrorVO body = new ParameterErrorVO("ParameterValidationException", "请求体参数校验失败");
        error.getBindingResult().getFieldErrors().forEach(field ->
            body.putErrorTips(field.getField(), String.valueOf(field.getDefaultMessage())));
        return ResponseEntity.badRequest().body(body);
    }

    @ExceptionHandler(HandlerMethodValidationException.class)
    public ResponseEntity<ParameterErrorVO> handleMethodValidation(HandlerMethodValidationException error) {
        ParameterErrorVO body = new ParameterErrorVO("ParameterValidationException", "方法参数校验失败");
        for (ParameterValidationResult result : error.getParameterValidationResults()) {
            String name = result.getMethodParameter().getParameterName();
            result.getResolvableErrors().forEach(resolvable ->
                body.putErrorTips(name, String.valueOf(resolvable.getDefaultMessage())));
        }
        return ResponseEntity.badRequest().body(body);
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ParameterErrorVO> handleConstraintViolation(ConstraintViolationException error) {
        ParameterErrorVO body = new ParameterErrorVO("ParameterValidationException", "参数约束校验失败");
        for (ConstraintViolation<?> violation : error.getConstraintViolations()) {
            body.putErrorTips(String.valueOf(violation.getPropertyPath()), violation.getMessage());
        }
        return ResponseEntity.badRequest().body(body);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ErrorVO> handleIllegalArgument(IllegalArgumentException error) {
        return ResponseEntity.badRequest()
            .body(ErrorVO.builder("INVALID_ARGUMENT", error.getMessage()));
    }
}
