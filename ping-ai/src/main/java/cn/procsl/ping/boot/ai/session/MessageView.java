package cn.procsl.ping.boot.ai.session;

import java.time.Instant;
import java.util.List;

public record MessageView(String id, String type, String text, String reasoning,
                          List<ToolCallView> toolCalls, boolean interrupted,
                          List<ToolResultView> toolResults,
                          List<MessagePartView> parts, Instant createdAt,
                          UsageView usage, List<FileAttachmentView> attachments,
                          String status, String deliveryStatus) {
}
