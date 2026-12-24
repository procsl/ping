export type ToolCall = {
    id: string;
    name: string;
    arguments: string;
    result?: string;
    isError?: boolean;
};

export type ToolResult = {
    id: string;
    name: string;
    result: string;
    isError: boolean;
};

export type Usage = {
    promptTokens?: number;
    completionTokens?: number;
    totalTokens?: number;
};

export type ChatMessage = {
    id: string;
    role: "user" | "assistant" | "error";
    text: string;
    reasoning: string;
    tools: ToolCall[];
    usage?: Usage;
    status: "running" | "complete" | "incomplete";
    createdAt: Date;
};

export type ApprovalToolCall = {
    key: string;
    name: string;
    arguments: string;
    awaitingDecision: boolean;
};

export type PendingApproval = {
    questionId: string;
    toolCalls: ApprovalToolCall[];
};

export type SessionSnapshot = {
    sessionId: string | null;
    messages: ChatMessage[];
    running: boolean;
    error: string | null;
    pendingApproval: PendingApproval | null;
};

export type SessionView = {
    id: string;
    title: string;
    createdAt: string;
    expiresAt: string | null;
};

export type SessionPage = {
    total: number;
    items: SessionView[];
};

export type SessionState = {
    status: string;
    stopReason?: string | null;
    pendingApproval?: PendingApproval | null;
};

export type ToolCallView = {
    id?: string;
    name?: string;
    arguments?: string;
};

export type ToolResultView = {
    id?: string;
    name?: string;
    result?: string;
    isError?: boolean;
};

export type MessageView = {
    id?: string;
    type: string;
    text: string;
    reasoning?: string;
    interrupted?: boolean;
    toolCalls?: ToolCallView[];
    toolResults?: ToolResultView[];
    createdAt?: string;
    usage?: Usage;
};

export type StreamEvent =
    | { type: "llm.text.delta"; text: string }
    | { type: "llm.reasoning.delta"; text: string }
    | { type: "llm.tool_call"; toolCall: ToolCall }
    | { type: "llm.tool_result"; toolResult: ToolResult }
    | { type: "llm.approval_required"; approval: PendingApproval }
    | { type: "llm.usage"; usage: Usage }
    | { type: "llm.done"; reason: string; usage?: Usage }
    | { type: "llm.error"; code?: string; message: string };
