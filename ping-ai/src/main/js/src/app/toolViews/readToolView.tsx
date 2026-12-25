import { FileTextIcon } from "../icons";
import ShikiCode from "../code/ShikiCode";
import { languageFromPath } from "../code/language";
import { CodeBlock, ErrorBlock, PendingHint } from "./primitives";
import type { ToolView, ToolViewContext } from "./types";
import { numberArg, stringArg } from "./utils";
import { extractToolMedia } from "./mediaResult";

export function createReadToolView(context: ToolViewContext): ToolView {
    const filePath = stringArg(context.args, "path") || stringArg(context.args, "filePath") || "未指定文件";
    const offset = numberArg(context.args, "offset");
    const limit = numberArg(context.args, "limit");
    const meta: string[] = [];
    if (offset !== undefined) {
        meta.push(`offset ${offset}`);
    }
    if (limit !== undefined) {
        meta.push(`limit ${limit}`);
    }
    const icon = <FileTextIcon className="h-3.5 w-3.5 sm:h-3 sm:w-3"/>;
    const title = `读取 ${filePath}`;
    const subtitle = meta.length > 0 ? meta.join(" · ") : undefined;
    if (context.mode === "approval") {
        return {icon, title, subtitle, subtitleMono: true, body: null};
    }
    if (context.isError) {
        return {icon, title, subtitle, subtitleMono: true, body: <ErrorBlock text={context.resultText}/>};
    }
    if (!context.hasResult) {
        return {
            icon,
            title,
            subtitle,
            subtitleMono: true,
            body: <PendingHint text="正在读取文件..."/>,
        };
    }
    return {
        icon,
        title,
        subtitle,
        subtitleMono: true,
        body: <ReadResult text={extractToolMedia(context.resultText).cleanText} filePath={filePath}/>,
    };
}

function ReadResult({text, filePath}: {text: string; filePath: string}) {
    const lines = text.split("\n");
    if (lines[0]?.trim() !== "<file>") {
        return <CodeBlock>{text}</CodeBlock>;
    }
    const endIndex = lines.findIndex((line, index) =>
        index > 0 && line.trim() === "</file>");
    const content = lines.slice(1, endIndex === -1 ? lines.length : endIndex);
    const codeLines: string[] = [];
    const notes: string[] = [];
    let startLine = 1;
    for (const line of content) {
        const match = /^(\d+)\| ?(.*)$/.exec(line);
        if (match) {
            if (codeLines.length === 0) {
                startLine = Number(match[1]);
            }
            codeLines.push(match[2]);
        } else if (line.trim() !== "") {
            notes.push(line.trim());
        }
    }
    const code = codeLines.join("\n");
    return (
        <div className="space-y-1.5">
            {codeLines.length > 0 ? (
                <ShikiCode
                    code={code}
                    language={languageFromPath(filePath)}
                    startLine={startLine}
                    showLineNumbers
                    copyable
                />
            ) : (
                <CodeBlock>{text}</CodeBlock>
            )}
            {notes.map((note, index) => (
                <div key={index} className="text-[10px] leading-4 text-[var(--fg-muted)]">
                    {note}
                </div>
            ))}
        </div>
    );
}
