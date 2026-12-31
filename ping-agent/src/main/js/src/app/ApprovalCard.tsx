import { useState } from "react";
import type { PendingApproval, SessionManager } from "../sdk";
import {
    CheckIcon,
    CloseIcon,
    ShieldIcon,
} from "./icons";
import {parseToolArgs, resolveToolView} from "./toolViews/registry";

type Props = {
    sdk: SessionManager;
    approval: PendingApproval;
};

export default function ApprovalCard({sdk, approval}: Props) {
    const [choices, setChoices] = useState<Record<string, boolean>>(() =>
        Object.fromEntries(
            approval.toolCalls.map(call => [call.key, true]),
        ) as Record<string, boolean>);
    const [denialMessage, setDenialMessage] = useState("");

    const hasDenied = approval.toolCalls.some(
        call => call.awaitingDecision && !(choices[call.key] ?? true));
    const pendingCount = approval.toolCalls.filter(
        call => call.awaitingDecision).length;

    const setChoice = (key: string, allowed: boolean) => {
        setChoices(previous => ({...previous, [key]: allowed}));
    };

    return (
        <div className="animate-message-in my-3 overflow-hidden rounded-[10px] border border-[var(--border)] bg-[var(--bg-surface)] sm:my-4">
            <div className="flex items-start gap-2.5 border-b border-[var(--border)] bg-[var(--bg-deep)] px-3.5 py-3 sm:gap-3 sm:px-4">
                <div className="flex h-8 w-8 shrink-0 items-center justify-center rounded-[6px] border border-[var(--warning-border)] bg-[var(--warning-bg)] text-[var(--warning-fg)] sm:h-9 sm:w-9">
                    <ShieldIcon className="h-4 w-4"/>
                </div>
                <div className="min-w-0 flex-1">
                    <div className="text-[13px] font-medium leading-5 text-[var(--fg)]">
                        需要你的确认
                    </div>
                    <div className="text-[12px] leading-5 text-[var(--fg-muted)]">
                        Agent 请求执行工具，允许后才会继续完成当前回合。
                    </div>
                </div>
                <span className="shrink-0 rounded-full border border-[var(--border)] px-2 py-0.5 text-[10px] leading-4 text-[var(--fg-muted)]">
                    {pendingCount} 项待确认
                </span>
            </div>

            <div className="space-y-2 p-3.5 sm:p-4">
                {approval.toolCalls.map(call => {
                    const allowed = choices[call.key] ?? true;
                    return (
                        <ToolApprovalRow
                            key={call.key}
                            name={call.name}
                            argumentsText={call.arguments}
                            awaitingDecision={call.awaitingDecision}
                            allowed={allowed}
                            onAllow={() => setChoice(call.key, true)}
                            onDeny={() => setChoice(call.key, false)}
                        />
                    );
                })}

                {hasDenied && (
                    <textarea
                        value={denialMessage}
                        onChange={event => setDenialMessage(event.target.value)}
                        rows={2}
                        placeholder="告诉 Agent 拒绝原因（可选）"
                        className="w-full resize-none rounded-[8px] border border-[var(--danger-border)] bg-[var(--bg-deep)] px-3 py-2 text-base leading-5 text-[var(--fg)] outline-none placeholder:text-[var(--fg-faint)] focus:border-[var(--danger-border)] sm:text-[12px]"
                    />
                )}
            </div>

            <div className="flex flex-col gap-2 border-t border-[var(--border)] bg-[var(--bg-deep)] px-3.5 py-3 sm:flex-row sm:items-center sm:justify-between sm:gap-3 sm:px-4">
                <div className="text-[11px] text-[var(--fg-muted)]">
                    拒绝后会跳过对应工具并继续对话
                </div>
                <button
                    type="button"
                    onMouseDown={event => event.preventDefault()}
                    onClick={() => void sdk.decide(choices, denialMessage)}
                    className="inline-flex h-10 w-full shrink-0 items-center justify-center gap-1.5 rounded-[8px] bg-[var(--contrast-bg)] px-4 text-[12px] font-medium text-[var(--contrast-fg)] transition-opacity duration-150 hover:opacity-85 active:scale-[0.98] sm:h-8 sm:w-auto"
                >
                    <CheckIcon className="h-3.5 w-3.5"/>
                    确认并继续
                </button>
            </div>
        </div>
    );
}

function ToolApprovalRow({
    name,
    argumentsText,
    awaitingDecision,
    allowed,
    onAllow,
    onDeny,
}: {
    name: string;
    argumentsText: string;
    awaitingDecision: boolean;
    allowed: boolean;
    onAllow: () => void;
    onDeny: () => void;
}) {
    const args = parseToolArgs(argumentsText);
    const view = resolveToolView({
        toolName: name,
        args,
        rawArgs: argumentsText,
        resultText: "",
        isError: false,
        hasResult: false,
        running: false,
        mode: "approval",
    });
    return (
        <div className={`rounded-[8px] border p-3 transition-colors duration-150 ${
            !awaitingDecision || allowed
                ? "border-[var(--border)] bg-[var(--bg-deep)]"
                : "border-[var(--danger-border)] bg-[var(--danger-bg)]"
        }`}>
            <div className="flex flex-wrap items-center gap-2.5">
                <span className="flex h-7 w-7 shrink-0 items-center justify-center rounded-[6px] border border-[var(--border)] bg-[var(--bg-surface)] text-[var(--fg-muted)]">
                    {view.icon}
                </span>
                <div className="min-w-0 flex-1">
                    <div className="truncate text-[12px] font-medium text-[var(--fg)]">
                        {view.title}
                    </div>
                    {view.subtitle && (
                        <div className={`truncate text-[10px] text-[var(--fg-muted)] ${
                            view.subtitleMono ? "font-mono" : ""
                        }`}>
                            {view.subtitle}
                        </div>
                    )}
                    <div className="text-[10px] text-[var(--fg-muted)]">
                        {name} · {awaitingDecision
                            ? (allowed ? "等待你的许可" : "已拒绝执行")
                            : "自动允许"}
                    </div>
                </div>
                {awaitingDecision && (
                    <div className="ml-auto flex shrink-0 items-center gap-1 rounded-[6px] border border-[var(--border)] bg-[var(--bg-surface)] p-0.5">
                        <button
                            type="button"
                            onMouseDown={event => event.preventDefault()}
                            onClick={onAllow}
                            className={`inline-flex h-10 items-center gap-1 rounded-[5px] px-3 text-[12px] font-medium transition-colors duration-150 active:scale-95 sm:h-7 sm:px-2 sm:text-[11px] ${
                                allowed
                                    ? "bg-[var(--contrast-bg)] text-[var(--contrast-fg)]"
                                    : "text-[var(--fg-muted)] hover:bg-[var(--fill-soft)]"
                            }`}
                        >
                            <CheckIcon className="h-3 w-3"/>
                            允许
                        </button>
                        <button
                            type="button"
                            onMouseDown={event => event.preventDefault()}
                            onClick={onDeny}
                            className={`inline-flex h-10 items-center gap-1 rounded-[5px] px-3 text-[12px] font-medium transition-colors duration-150 active:scale-95 sm:h-7 sm:px-2 sm:text-[11px] ${
                                !allowed
                                    ? "bg-[var(--danger-solid)] text-white"
                                    : "text-[var(--fg-muted)] hover:bg-[var(--fill-soft)]"
                            }`}
                        >
                            <CloseIcon className="h-3 w-3"/>
                            拒绝
                        </button>
                    </div>
                )}
            </div>
            {view.body && (
                <div className="mt-2.5">
                    {view.body}
                </div>
            )}
        </div>
    );
}
