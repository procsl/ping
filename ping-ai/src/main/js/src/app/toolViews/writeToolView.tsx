import { CheckIcon, WriteFileIcon } from "../icons";
import ShikiCode from "../code/ShikiCode";
import { languageFromPath } from "../code/language";
import { ErrorBlock, PendingHint, SectionLabel } from "./primitives";
import type { ToolView, ToolViewContext } from "./types";
import { stringArg } from "./utils";

export function createWriteToolView(context: ToolViewContext): ToolView {
    const framed = context.mode !== "chat";
    const filePath = stringArg(context.args, "filePath") || stringArg(context.args, "path") || "未指定文件";
    const content = stringArg(context.args, "content");
    const lineCount = content === "" ? 0 : content.split("\n").length;
    const icon = <WriteFileIcon className="h-3.5 w-3.5 sm:h-3 sm:w-3"/>;
    const title = `写入 ${filePath}`;
    const subtitle = `${lineCount} 行 · ${content.length} 字符`;
    const contentBlock = content === "" ? null : (
        <div>
            <SectionLabel>写入内容</SectionLabel>
            <ShikiCode
                code={content}
                language={languageFromPath(filePath)}
                showLineNumbers
                copyable
                frame={framed}
            />
        </div>
    );
    if (context.mode === "approval") {
        return {icon, title, subtitle, body: contentBlock};
    }
    let result;
    if (context.isError) {
        result = <ErrorBlock frame={framed} text={context.resultText}/>;
    } else if (!context.hasResult) {
        result = <PendingHint text="正在写入文件..."/>;
    } else if (framed) {
        result = (
            <div className="flex items-center gap-2 rounded-[8px] border border-[var(--border)] bg-[var(--bg-deep)] px-3 py-2 text-[11px] leading-4 text-[var(--fg-muted)]">
                <CheckIcon className="h-3.5 w-3.5 shrink-0 text-[var(--fg)]"/>
                <span className="min-w-0 break-words">{context.resultText}</span>
            </div>
        );
    } else {
        result = (
            <div className="flex items-center gap-1.5 px-0 text-[11px] leading-4 text-[var(--fg-muted)]">
                <CheckIcon className="h-3 w-3 shrink-0"/>
                <span className="min-w-0 break-words">{context.resultText}</span>
            </div>
        );
    }
    return {
        icon,
        title,
        subtitle,
        body: (
            <div className="space-y-2.5">
                {contentBlock}
                {result}
            </div>
        ),
    };
}
