import { ToolIcon } from "../icons";
import { CodeBlock, ErrorBlock, PendingHint, SectionLabel } from "./primitives";
import JsonTree from "./JsonTree";
import type { ToolView, ToolViewContext } from "./types";
import { parseJsonValue, prettyJson } from "./utils";

export function createFallbackToolView(context: ToolViewContext): ToolView {
    const framed = context.mode !== "chat";
    const icon = <ToolIcon className="h-3.5 w-3.5 sm:h-3 sm:w-3"/>;
    const title = context.toolName || "unknown";
    const parsedArgs = parseJsonValue(context.rawArgs);
    const argsBlock = (
        <div>
            <SectionLabel>参数</SectionLabel>
            {parsedArgs !== undefined ? (
                <JsonTree value={parsedArgs} frame={framed}/>
            ) : (
                <CodeBlock frame={framed}>{prettyJson(context.rawArgs || "{}")}</CodeBlock>
            )}
        </div>
    );
    if (context.mode === "approval") {
        return {icon, title, body: argsBlock};
    }
    let result;
    if (context.isError) {
        result = <ErrorBlock frame={framed} text={context.resultText}/>;
    } else if (!context.hasResult) {
        result = <PendingHint text="等待工具返回..."/>;
    } else {
        const parsedResult = context.result !== undefined && typeof context.result === "object"
            ? context.result : parseJsonValue(context.resultText);
        result = (
            <div>
                <SectionLabel>结果</SectionLabel>
                {parsedResult !== undefined ? (
                    <JsonTree value={parsedResult} frame={framed}/>
                ) : (
                    <CodeBlock frame={framed}>{context.resultText}</CodeBlock>
                )}
            </div>
        );
    }
    return {
        icon,
        title,
        body: (
            <div className="space-y-3 sm:space-y-2.5">
                {argsBlock}
                {result}
            </div>
        ),
    };
}
