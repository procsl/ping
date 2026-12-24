import type {ThreadMessageLike} from "@assistant-ui/react";
import type {ChatMessage} from "./types";

export function toThreadMessage(message: ChatMessage): ThreadMessageLike {
    if (message.role === "user") {
        return {
            role: "user",
            id: message.id,
            content: [{type: "text", text: message.text}],
            createdAt: message.createdAt,
        };
    }

    const content: any[] = [];
    if (message.reasoning) {
        content.push({type: "reasoning", text: message.reasoning});
    }
    if (message.text) {
        content.push({type: "text", text: message.text});
    }
    for (const tool of message.tools) {
        content.push({
            type: "tool-call",
            toolCallId: tool.id,
            toolName: tool.name,
            args: safeArgs(tool.arguments),
            argsText: tool.arguments,
        });
    }
    if (content.length === 0) {
        content.push({type: "text", text: ""});
    }

    return {
        role: "assistant",
        id: message.id,
        content,
        status: message.status === "running"
            ? {type: "running"}
            : message.status === "incomplete"
                ? {type: "incomplete", reason: "other"}
                : {type: "complete", reason: "stop"},
        createdAt: message.createdAt,
    };
}

function safeArgs(argumentsText: string): unknown {
    try {
        return JSON.parse(argumentsText);
    } catch {
        return {};
    }
}
