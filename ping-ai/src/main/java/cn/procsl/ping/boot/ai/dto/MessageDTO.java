package cn.procsl.ping.boot.ai.dto;

import lombok.AllArgsConstructor;
import lombok.Getter;

import java.time.LocalDateTime;

/**
 * 历史消息条目（status 由后端解析 content 返回，Q59 决定 4；
 * request_data 为原始请求 JSON，观测面板用，2026-11-27）
 */
@Getter
@AllArgsConstructor
public class MessageDTO {

    Long orderId;
    String messageType;
    String status;
    String content;
    LocalDateTime createDate;
    String requestData;
}
