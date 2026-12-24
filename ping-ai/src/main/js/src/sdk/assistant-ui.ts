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
    if (message.role === "error") {
        return {
            role: "assistant",
            id: message.id,
            content: [{type: "text", text: message.text}],
            status: {type: "complete", reason: "stop"},
            createdAt: message.createdAt,
        };
    }

    const content: any[] = [];
    if (message.reasoning) {
        content.push({type: "reasoning", text: message.reasoning});
    }
    for (const tool of message.tools) {
        const part: Record<string, unknown> = {
            type: "tool-call",
            toolCallId: tool.id,
            toolName: tool.name,
            args: safeArgs(tool.arguments),
            argsText: tool.arguments,
        };
        if (tool.result !== undefined) {
            part.result = tool.result;
        }
        if (tool.isError) {
            part.isError = true;
        }
        content.push(part);
    }
    if (message.text) {
        content.push({type: "text", text: message.text});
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
