import type {ThreadMessageLike} from "@assistant-ui/react";
import type {ChatMessage, ChatMessagePart, ToolCall} from "../sdk/types";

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
            status: {type: "incomplete", reason: "error"},
            createdAt: message.createdAt,
        };
    }

    const content: any[] = [];
    const parts = message.parts ?? [];
    if (parts.length > 0) {
        for (const part of parts) {
            appendPart(content, part, message);
        }
    } else {
        appendLegacyParts(content, message);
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

function appendPart(content: any[], part: ChatMessagePart, message: ChatMessage) {
    if (part.type === "text") {
        if (part.text) {
            content.push({type: "text", text: part.text});
        }
        return;
    }
    if (part.type === "reasoning") {
        if (part.text) {
            content.push({type: "reasoning", text: part.text});
        }
        return;
    }
    const tool = message.tools.find(item => item.id === part.toolId);
    if (tool) {
        content.push(toolContentPart(tool));
    }
}

function appendLegacyParts(content: any[], message: ChatMessage) {
    if (message.reasoning) {
        content.push({type: "reasoning", text: message.reasoning});
    }
    for (const tool of message.tools) {
        content.push(toolContentPart(tool));
    }
    if (message.text) {
        content.push({type: "text", text: message.text});
    }
}

function toolContentPart(tool: ToolCall) {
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
    return part;
}

function safeArgs(argumentsText: string): unknown {
    try {
        return JSON.parse(argumentsText);
    } catch {
        return {};
    }
}
