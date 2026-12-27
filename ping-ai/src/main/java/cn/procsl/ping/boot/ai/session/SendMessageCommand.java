package cn.procsl.ping.boot.ai.session;

import cn.procsl.ping.boot.ai.turn.ToolDecision;

import java.util.List;

public record SendMessageCommand(String text, List<String> fileIds, List<String> modelFileIds,
                                 String delivery, Boolean first, Approval approval,
                                 String clientMessageId) {

    public SendMessageCommand {
        fileIds = fileIds == null ? List.of() : List.copyOf(fileIds);
        modelFileIds = modelFileIds == null ? List.of() : List.copyOf(modelFileIds);
    }

    public record Approval(String questionId, List<ToolDecision> decisions) {
        public Approval {
            decisions = decisions == null ? null : List.copyOf(decisions);
        }
    }
}
