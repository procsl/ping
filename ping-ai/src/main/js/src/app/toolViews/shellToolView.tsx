import { TerminalIcon } from "../icons";
import ShikiCode from "../code/ShikiCode";
import AnsiOutput from "./AnsiOutput";
import { ErrorBlock, MetaChip, PendingHint, SectionLabel } from "./primitives";
import type { ToolView, ToolViewContext } from "./types";
import { formatDuration, numberArg, stringArg } from "./utils";

const TIMEOUT_MARKER = "(Command timed out after";
const TRUNCATED_MARKER = "(Output was truncated due to length limit)";

export function createShellToolView(context: ToolViewContext): ToolView {
    const command = stringArg(context.args, "command");
    const description = stringArg(context.args, "description");
    const timeout = numberArg(context.args, "timeout");
    const icon = <TerminalIcon className="h-3.5 w-3.5 sm:h-3 sm:w-3"/>;
    const title = description || "执行命令";
    const subtitle = command || undefined;
    const commandBlock = (
        <div>
            <SectionLabel>命令</SectionLabel>
            <div className="overflow-hidden rounded-[8px] border border-[var(--border)] bg-[var(--bg-deep)]">
                <ShikiCode
                    code={command || ""}
                    language="bash"
                    showLineNumbers={false}
                    copyable
                    frame={false}
                />
                {timeout !== undefined && (
                    <div className="border-t border-[var(--border)] px-3 py-1.5 text-[10px] leading-4 text-[var(--fg-muted)] sm:px-2.5">
                        超时限制：{formatDuration(timeout)}
                    </div>
                )}
            </div>
        </div>
    );
    if (context.mode === "approval") {
        return {icon, title, subtitle, subtitleMono: true, body: commandBlock};
    }
    if (context.isError) {
        return {
            icon,
            title,
            subtitle,
            subtitleMono: true,
            body: (
                <div className="space-y-2.5">
                    {commandBlock}
                    <ErrorBlock text={context.resultText}/>
                </div>
            ),
        };
    }
    if (!context.hasResult) {
        return {
            icon,
            title,
            subtitle,
            subtitleMono: true,
            body: (
                <div className="space-y-2.5">
                    {commandBlock}
                    <PendingHint text="正在执行命令..."/>
                </div>
            ),
        };
    }
    const parsed = parseShellResult(context.resultText);
    const timedOut = parsed.output.includes(TIMEOUT_MARKER);
    const truncated = parsed.output.includes(TRUNCATED_MARKER);
    const failed = parsed.exitCode !== "" && parsed.exitCode !== "0" && !timedOut;
    const badgeClass = timedOut
        ? "border-[var(--warning-border)] bg-[var(--warning-bg)] text-[var(--warning-fg)]"
        : failed
            ? "border-[var(--danger-border)] bg-[var(--danger-bg)] text-[var(--danger-fg)]"
            : "border-[var(--border)] bg-[var(--bg-deep)] text-[var(--fg-muted)]";
    return {
        icon,
        title,
        subtitle,
        subtitleMono: true,
        body: (
            <div className="space-y-2.5">
                {commandBlock}
                <div>
                    <div className="mb-1.5 flex flex-wrap items-center gap-1.5">
                        {parsed.exitCode !== "" && (
                            <span className={`inline-flex items-center rounded-[4px] border px-1.5 py-0.5 text-[10px] font-medium leading-4 ${badgeClass}`}>
                                退出码 {parsed.exitCode}
                            </span>
                        )}
                        {timedOut && <MetaChip>执行超时</MetaChip>}
                        {truncated && <MetaChip>输出已截断</MetaChip>}
                    </div>
                    <AnsiOutput
                        text={parsed.output || "(无输出)"}
                        error={failed && !timedOut}
                    />
                </div>
            </div>
        ),
    };
}

function parseShellResult(text: string): {exitCode: string; output: string} {
    const match = /^退出码:\s*([^\n]*)\n?/.exec(text);
    if (!match) {
        return {exitCode: "", output: text};
    }
    return {
        exitCode: match[1].trim(),
        output: text.slice(match[0].length),
    };
}
