import { createFallbackToolView } from "./fallbackToolView";
import { createGlobToolView } from "./globToolView";
import { createGrepToolView } from "./grepToolView";
import { createReadToolView } from "./readToolView";
import { createShellToolView } from "./shellToolView";
import type { ToolView, ToolViewContext } from "./types";
import { createWriteToolView } from "./writeToolView";

type ToolViewFactory = (context: ToolViewContext) => ToolView;

const REGISTRY: Record<string, ToolViewFactory> = {
    read: createReadToolView,
    write: createWriteToolView,
    shell: createShellToolView,
    glob: createGlobToolView,
    grep: createGrepToolView,
};

export function resolveToolView(context: ToolViewContext): ToolView {
    const factory = REGISTRY[context.toolName] ?? createFallbackToolView;
    return factory(context);
}

export type { ToolArgs, ToolView, ToolViewContext } from "./types";
export { parseToolArgs, resultTextOf } from "./utils";
