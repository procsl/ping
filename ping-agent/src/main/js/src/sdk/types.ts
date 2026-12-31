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

export type ChatMessagePart =
    | { type: "text"; text: string }
    | { type: "reasoning"; text: string }
    | { type: "tool"; toolId: string };

export type FileAttachment = {
    id: string;
    name: string;
    contentType: string;
    size: number;
};

export type InboxItem = {
    id: string;
    text: string;
    delivery: "queue" | "steer";
    status?: string;
    attachments?: FileAttachment[];
    fileIds?: string[];
    modelFileIds?: string[];
    createdAt?: string;
};

export type PermissionRuleInput = {
    tool: string;
    resource: string;
    effect: string;
};

export type ChatMessage = {
    id: string;
    role: "user" | "assistant" | "error";
    text: string;
    reasoning: string;
    tools: ToolCall[];
    parts: ChatMessagePart[];
    attachments?: FileAttachment[];
    usage?: Usage;
    status: "running" | "complete" | "incomplete";
    createdAt: Date;
    durationMs?: number;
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
    inbox: InboxItem[];
    messages: ChatMessage[];
    loading: boolean;
    running: boolean;
    reconnecting: boolean;
    canResume: boolean;
    activeRunId: string | null;
    channelState:
        "connecting" | "connected" | "reconnecting" | "offline" | "closed";
    reconnectAttempt: number;
    error: string | null;
    pendingApproval: PendingApproval | null;
};

export type SessionView = {
    id: string;
    title: string;
    agentId: number | null;
    modelId?: number | null;
    modelName?: string | null;
    reasoningEffort?: string | null;
    toolConfirmations?: Record<string, boolean>;
    archived?: boolean;
    createdAt: string;
    expiresAt: string | null;
    status?: string;
    stopReason?: string | null;
    pendingApproval?: PendingApproval | null;
    workspaceId?: string | null;
    workspaceName?: string | null;
};

export type SessionUpdateInput = {
    title?: string;
    agentId?: number | null;
    modelId?: number | null;
    modelName?: string | null;
    reasoningEffort?: string | null;
    toolConfirmations?: Record<string, boolean> | null;
    archived?: boolean;
};

export type ModelConfigView = {
    id: number;
    name: string;
    baseUrl: string;
    model: string;
    temperature: number | null;
    apiKeyMasked: string;
    hasApiKey: boolean;
    createdAt: string;
    updatedAt: string;
};

export type ModelConfigInput = {
    name: string;
    baseUrl: string;
    apiKey?: string;
    model: string;
    temperature?: number | null;
};

export type ProviderModelView = {
    id: string;
    name: string;
    ownedBy?: string | null;
    contextWindow?: number | null;
    inputModalities?: string[] | null;
    reasoning?: boolean | null;
    reasoningEfforts?: string[] | null;
    toolCall?: boolean | null;
    free?: boolean | null;
    hasCapabilityMetadata?: boolean;
};

export type ProviderCatalogGroup = {
    configId: number;
    providerName: string;
    baseUrl: string;
    defaultModel: string;
    error: string | null;
    models: ProviderModelView[];
};

export type ProviderModelsInput = {
    baseUrl: string;
    apiKey?: string;
    configId?: number | null;
};

export type AgentConfigView = {
    id: number;
    name: string;
    avatar: string;
    systemPrompt: string;
    modelId: number | null;
    createdAt: string;
    updatedAt: string;
};

export type AgentConfigInput = {
    name: string;
    avatar: string;
    systemPrompt: string;
    modelId?: number | null;
};

export type ToolConfigView = {
    name: string;
    description: string;
    defaultRequiresConfirmation: boolean;
    requiresConfirmation: boolean;
};

export type SessionConfigView = {
    agentId: number | null;
    modelId?: number | null;
    modelName?: string | null;
    reasoningEffort?: string;
    toolConfirmations: Record<string, boolean>;
};

export type SessionConfigInput = {
    agentId: number | null;
    modelId: number | null;
    modelName?: string | null;
    reasoningEffort: string;
    toolConfirmations?: Record<string, boolean> | null;
};

export type SessionPage = {
    total: number;
    items: SessionView[];
};

export type SessionState = {
    status: string;
    stopReason?: string | null;
    pendingApproval?: PendingApproval | null;
    title?: string | null;
};

export type WireTimelineEvent = {
    type: string;
    id?: string | null;
    cursor?: string | null;
    timestamp?: string | null;
    body?: Record<string, unknown>;
};

export type RuntimeSessionSnapshot = {
    session_id: string;
    metadata: {
        title: string;
        archived: boolean;
        created_at: string;
        expires_at: string | null;
    };
    config: {
        agent_id: number | null;
        model_id?: number | null;
        model_name?: string | null;
        reasoning_effort?: string | null;
        workspace_id?: string | null;
        tool_confirmations?: Record<string, boolean>;
    };
    state: {
        type?: string;
        stop_reason?: string | null;
        run_id?: string | null;
        queue_paused?: boolean;
        queue?: {items?: Array<Record<string, unknown>>} | null;
        pending_approval?: unknown;
        last_error?: unknown;
        [key: string]: unknown;
    };
};

export type HistoryPageWire = {
    items: WireTimelineEvent[];
    first_cursor: string | null;
    last_cursor: string | null;
    has_more: boolean;
};

export type SubmissionAckWire = {
    type: string;
    command_id?: string | null;
    turn_id?: string | null;
    queue_item_id?: string | null;
};

export type CommandBody = {
    type: "message" | "approval" | "cancel" | "configure";
    [key: string]: unknown;
};
