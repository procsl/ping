import { useState } from "react";
import type { PendingApproval, SessionManager } from "../sdk";
import {
    CheckIcon,
    CloseIcon,
    ShieldIcon,
    ToolIcon,
} from "./icons";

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
        <div className="animate-message-in my-4 overflow-hidden rounded-2xl border border-amber-200/90 bg-gradient-to-br from-amber-50/95 via-orange-50/80 to-white shadow-[0_8px_30px_rgba(180,83,9,0.08)]">
            <div className="flex items-start gap-3 border-b border-amber-200/70 px-4 py-3.5">
                <div className="flex h-10 w-10 shrink-0 items-center justify-center rounded-xl bg-amber-100 text-amber-700 ring-1 ring-amber-200/80">
                    <ShieldIcon className="h-5 w-5"/>
                </div>
                <div className="min-w-0 flex-1">
                    <div className="text-sm font-semibold tracking-tight text-amber-950">
                        需要你的确认
                    </div>
                    <div className="mt-0.5 text-xs leading-5 text-amber-800/75">
                        Agent 请求执行工具，允许后才会继续完成当前回合。
                    </div>
                </div>
                <span className="shrink-0 rounded-full bg-amber-100/90 px-2 py-0.5 text-[10px] font-medium text-amber-700 ring-1 ring-amber-200/70">
                    {pendingCount} 项待确认
                </span>
            </div>

            <div className="space-y-2.5 p-4">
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
                        className="w-full resize-none rounded-xl border border-red-200/80 bg-white/90 px-3 py-2 text-xs leading-5 text-stone-700 outline-none placeholder:text-stone-400 focus:border-red-300"
                    />
                )}
            </div>

            <div className="flex items-center justify-between gap-3 border-t border-amber-200/70 bg-white/55 px-4 py-3">
                <div className="text-[11px] text-amber-800/65">
                    拒绝后会跳过对应工具并继续对话
                </div>
                <button
                    type="button"
                    onClick={() => void sdk.decide(choices, denialMessage)}
                    className="inline-flex h-9 shrink-0 items-center gap-1.5 rounded-xl bg-zinc-900 px-4 text-xs font-medium text-white shadow-sm transition hover:bg-zinc-800 active:scale-[0.98]"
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
    return (
        <div className={`rounded-xl border bg-white/90 p-3 transition ${
            !awaitingDecision || allowed
                ? "border-stone-200/90"
                : "border-red-200/80"
        }`}>
            <div className="flex items-center gap-2.5">
                <span className="flex h-8 w-8 shrink-0 items-center justify-center rounded-lg bg-stone-100 text-stone-600">
                    <ToolIcon className="h-4 w-4"/>
                </span>
                <div className="min-w-0 flex-1">
                    <div className="truncate font-mono text-xs font-semibold text-stone-800">
                        {name}
                    </div>
                    <div className="mt-0.5 text-[10px] text-stone-400">
                        {awaitingDecision
                            ? (allowed ? "等待你的许可" : "已拒绝执行")
                            : "自动允许"}
                    </div>
                </div>
                {awaitingDecision && (
                    <div className="flex shrink-0 items-center gap-1 rounded-lg bg-stone-100 p-1">
                        <button
                            type="button"
                            onClick={onAllow}
                            className={`inline-flex h-7 items-center gap-1 rounded-md px-2 text-[11px] font-medium transition ${
                                allowed
                                    ? "bg-zinc-900 text-white shadow-sm"
                                    : "text-stone-500 hover:bg-white"
                            }`}
                        >
                            <CheckIcon className="h-3 w-3"/>
                            允许
                        </button>
                        <button
                            type="button"
                            onClick={onDeny}
                            className={`inline-flex h-7 items-center gap-1 rounded-md px-2 text-[11px] font-medium transition ${
                                !allowed
                                    ? "bg-red-600 text-white shadow-sm"
                                    : "text-stone-500 hover:bg-white"
                            }`}
                        >
                            <CloseIcon className="h-3 w-3"/>
                            拒绝
                        </button>
                    </div>
                )}
            </div>
            {argumentsText && argumentsText !== "{}" && (
                <pre className="mt-2.5 max-h-40 overflow-auto rounded-lg bg-stone-50 px-3 py-2 font-mono text-[11px] leading-5 text-stone-500 ring-1 ring-stone-200/70">
                    {formatArguments(argumentsText)}
                </pre>
            )}
        </div>
    );
}

function formatArguments(text: string): string {
    try {
        return JSON.stringify(JSON.parse(text), null, 2);
    } catch {
        return text;
    }
}
