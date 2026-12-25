import type { ReactNode } from "react";

export type ToolArgs = Record<string, unknown>;

export type ToolViewContext = {
    toolName: string;
    args: ToolArgs;
    rawArgs: string;
    result?: unknown;
    resultText: string;
    isError: boolean;
    hasResult: boolean;
    running: boolean;
    mode: "chat" | "approval";
};

export type ToolView = {
    icon: ReactNode;
    title: string;
    subtitle?: string;
    subtitleMono?: boolean;
    body: ReactNode;
};
