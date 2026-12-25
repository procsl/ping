import {
    useCallback,
    useEffect,
    useLayoutEffect,
    useMemo,
    useRef,
    useState,
} from "react";
import type { ReactNode } from "react";
import { createPortal } from "react-dom";
import type {
    ModelConfigView,
    ProviderCatalogGroup,
    ProviderModelView,
} from "../sdk";
import {
    AudioIcon,
    BrainIcon,
    CheckIcon,
    ChevronDownIcon,
    FileTextIcon,
    ImageIcon,
    SparkIcon,
    ToolIcon,
    VideoIcon,
} from "./icons";
import {
    EFFORT_BUTTON_LABELS,
    EFFORT_FULL_LABELS,
    effortShortCn,
    formatContextWindow,
    modelCapabilityFlags,
    modelEffortLevels,
    shortModelLabel,
    splitModelLabel,
} from "./modelPickerUtils";
import { EmptyHint, IconButton, Popover, SearchInput } from "./ui";

type Props = {
    fetchCatalog: (refresh?: boolean) => Promise<ProviderCatalogGroup[]>;
    models: ModelConfigView[];
    defaultModelId: number | null;
    modelId: number | null;
    modelName: string | null;
    onModelChange: (modelId: number | null, modelName: string | null) => void;
    reasoningEffort: string;
    onReasoningChange: (effort: string) => void;
};

type ModelItem = {
    type: "model";
    key: string;
    group: ProviderCatalogGroup;
    model: ProviderModelView;
};

type FlatEntry = { type: "default"; key: string } | ModelItem;

const DEFAULT_KEY = "__default__";
const FLYOUT_WIDTH = 236;

function modelKey(
    group: ProviderCatalogGroup,
    model: ProviderModelView,
): string {
    return `model:${group.configId}:${model.id}`;
}

export default function ModelPicker({
    fetchCatalog,
    models,
    defaultModelId,
    modelId,
    modelName,
    onModelChange,
    reasoningEffort,
    onReasoningChange,
}: Props) {
    const [open, setOpen] = useState(false);
    const [query, setQuery] = useState("");
    const [catalog, setCatalog] = useState<ProviderCatalogGroup[] | null>(null);
    const [loading, setLoading] = useState(false);
    const [catalogError, setCatalogError] = useState("");
    const [activeKey, setActiveKey] = useState<string>(DEFAULT_KEY);
    const [narrow, setNarrow] = useState(
        () => typeof window !== "undefined" && window.innerWidth < 768,
    );
    const [flyoutPos, setFlyoutPos] = useState<{
        top: number;
        left: number;
    } | null>(null);

    const rootRef = useRef<HTMLDivElement>(null);
    const popoverRef = useRef<HTMLDivElement>(null);
    const listRef = useRef<HTMLDivElement>(null);
    const flyoutRef = useRef<HTMLDivElement>(null);

    const loadCatalog = useCallback(
        async (refresh: boolean) => {
            setLoading(true);
            setCatalogError("");
            try {
                const result = await fetchCatalog(refresh);
                setCatalog(result);
            } catch (cause) {
                setCatalogError(
                    cause instanceof Error ? cause.message : String(cause),
                );
            } finally {
                setLoading(false);
            }
        },
        [fetchCatalog],
    );

    useEffect(() => {
        if (open && catalog === null && !loading) {
            void loadCatalog(false);
        }
    }, [catalog, loadCatalog, loading, open]);

    useEffect(() => {
        const onResize = () => setNarrow(window.innerWidth < 768);
        window.addEventListener("resize", onResize);
        return () => window.removeEventListener("resize", onResize);
    }, []);

    const groups: ProviderCatalogGroup[] = useMemo(() => {
        if (catalog !== null) {
            return catalog;
        }
        return models.map((config) => ({
            configId: config.id,
            providerName: config.name,
            baseUrl: config.baseUrl,
            defaultModel: config.model,
            error: null,
            models: [
                {
                    id: config.model,
                    name: config.model,
                    hasCapabilityMetadata: false,
                },
            ],
        }));
    }, [catalog, models]);

    const flat = useMemo(() => {
        const keyword = query.trim().toLowerCase();
        const entries: FlatEntry[] = [];
        if (!keyword || "跟随 agent 默认".includes(keyword)) {
            entries.push({ type: "default", key: DEFAULT_KEY });
        }
        const modelItems: ModelItem[] = [];
        for (const group of groups) {
            for (const model of group.models) {
                const haystack =
                    `${model.name} ${model.id} ${group.providerName} ${model.ownedBy ?? ""}`.toLowerCase();
                if (!keyword || haystack.includes(keyword)) {
                    modelItems.push({
                        type: "model",
                        key: modelKey(group, model),
                        group,
                        model,
                    });
                }
            }
        }
        entries.push(...modelItems);
        return entries;
    }, [groups, query]);

    const groupedRows = useMemo(() => {
        const rows: Array<
            | { type: "group"; group: ProviderCatalogGroup }
            | { type: "entry"; entry: FlatEntry; index: number }
        > = [];
        if (flat.some((item) => item.key === DEFAULT_KEY)) {
            rows.push({
                type: "entry",
                entry: { type: "default", key: DEFAULT_KEY },
                index: 0,
            });
        }
        for (const group of groups) {
            const indices: Array<{ item: ModelItem; index: number }> = [];
            flat.forEach((item, index) => {
                if (
                    item.type === "model" &&
                    item.group.configId === group.configId
                ) {
                    indices.push({ item, index });
                }
            });
            if (indices.length === 0) {
                continue;
            }
            rows.push({ type: "group", group });
            for (const item of indices) {
                rows.push({
                    type: "entry",
                    entry: item.item,
                    index: item.index,
                });
            }
        }
        return rows;
    }, [flat, groups]);

    const selectedModelItem: ModelItem | null = useMemo(() => {
        if (modelId === null) {
            return null;
        }
        for (const group of groups) {
            if (group.configId !== modelId) {
                continue;
            }
            const target = modelName ?? group.defaultModel;
            const found = group.models.find((item) => item.id === target);
            return {
                type: "model",
                key: modelKey(group, found ?? { id: target, name: target }),
                group,
                model: found ?? { id: target, name: target },
            };
        }
        return null;
    }, [groups, modelId, modelName]);

    const activeItem: ModelItem | null = useMemo(() => {
        const found = flat.find((item) => item.key === activeKey);
        if (found && found.type === "model") {
            return found;
        }
        if (selectedModelItem) {
            return selectedModelItem;
        }
        const firstModel = flat.find((item) => item.type === "model");
        return firstModel && firstModel.type === "model" ? firstModel : null;
    }, [activeKey, flat, selectedModelItem]);

    useEffect(() => {
        if (!open) {
            return;
        }
        if (selectedModelItem) {
            setActiveKey(selectedModelItem.key);
            return;
        }
        const config =
            modelId === null && defaultModelId !== null
                ? groups.find((item) => item.configId === defaultModelId)
                : undefined;
        if (config) {
            setActiveKey(
                modelKey(config, {
                    id: config.defaultModel,
                    name: config.defaultModel,
                }),
            );
        } else {
            setActiveKey(DEFAULT_KEY);
        }
    }, [defaultModelId, groups, modelId, open, selectedModelItem]);

    useEffect(() => {
        if (!open) {
            return;
        }
        const index = flat.findIndex((item) => item.key === activeKey);
        const node = listRef.current?.querySelector<HTMLElement>(
            `[data-flat-index="${index}"]`,
        );
        node?.scrollIntoView({ block: "nearest" });
    }, [activeKey, flat, open]);

    const capabilityItem =
        activeItem && activeItem.model.hasCapabilityMetadata
            ? activeItem
            : null;
    const useFloatingFlyout = !narrow && capabilityItem !== null;

    const updateFlyout = useCallback(() => {
        if (!useFloatingFlyout) {
            setFlyoutPos(null);
            return;
        }
        const popoverEl = popoverRef.current;
        if (!popoverEl) {
            return;
        }
        const rect = popoverEl.getBoundingClientRect();
        const flyoutHeight = flyoutRef.current?.offsetHeight ?? 250;
        let left: number | null = null;
        if (window.innerWidth - rect.right >= FLYOUT_WIDTH + 16) {
            left = rect.right + 8;
        } else if (rect.left >= FLYOUT_WIDTH + 16) {
            left = rect.left - FLYOUT_WIDTH - 8;
        }
        if (left === null) {
            setFlyoutPos(null);
            return;
        }
        const row = listRef.current?.querySelector<HTMLElement>(
            '[data-active-row="true"]',
        );
        const baseTop = row
            ? row.getBoundingClientRect().top - 6
            : rect.top + 40;
        const top = Math.max(
            8,
            Math.min(baseTop, window.innerHeight - flyoutHeight - 8),
        );
        setFlyoutPos((previous) =>
            previous &&
            Math.abs(previous.left - left) < 1 &&
            Math.abs(previous.top - top) < 1
                ? previous
                : { top, left },
        );
    }, [useFloatingFlyout]);

    useLayoutEffect(() => {
        if (!open) {
            setFlyoutPos(null);
            return;
        }
        updateFlyout();
        const onScrollOrResize = (event: Event) => {
            if (
                event.type === "scroll" &&
                flyoutRef.current?.contains(event.target as Node)
            ) {
                return;
            }
            updateFlyout();
        };
        window.addEventListener("scroll", onScrollOrResize, true);
        window.addEventListener("resize", onScrollOrResize);
        return () => {
            window.removeEventListener("scroll", onScrollOrResize, true);
            window.removeEventListener("resize", onScrollOrResize);
        };
    }, [activeKey, catalog, narrow, open, query, updateFlyout]);

    const close = () => {
        setOpen(false);
        setQuery("");
    };

    const openPopover = () => {
        setOpen(true);
        setQuery("");
    };

    const chooseModel = (
        group: ProviderCatalogGroup,
        model: ProviderModelView | null,
    ) => {
        if (model === null) {
            onModelChange(null, null);
        } else {
            onModelChange(group.configId, model.id);
            if (
                reasoningEffort !== "default" &&
                model.reasoningEfforts &&
                model.reasoningEfforts.length > 0 &&
                !model.reasoningEfforts.includes(reasoningEffort)
            ) {
                onReasoningChange("default");
            }
        }
        close();
    };

    const onSearchKeyDown = (event: React.KeyboardEvent<HTMLInputElement>) => {
        if (event.key === "ArrowDown") {
            event.preventDefault();
            if (flat.length === 0) {
                return;
            }
            const current = flat.findIndex((item) => item.key === activeKey);
            const next = current < 0 ? 0 : (current + 1) % flat.length;
            setActiveKey(flat[next].key);
            return;
        }
        if (event.key === "ArrowUp") {
            event.preventDefault();
            if (flat.length === 0) {
                return;
            }
            const current = flat.findIndex((item) => item.key === activeKey);
            const next = current <= 0 ? flat.length - 1 : current - 1;
            setActiveKey(flat[next].key);
            return;
        }
        if (event.key === "Enter") {
            event.preventDefault();
            const target =
                flat.find((item) => item.key === activeKey) ?? flat[0];
            if (!target) {
                return;
            }
            if (target.type === "default") {
                chooseModel({ configId: 0 } as ProviderCatalogGroup, null);
            } else {
                chooseModel(target.group, target.model);
            }
        }
    };

    const triggerLabel = useMemo(() => {
        if (modelId === null) {
            const cfg = models.find((item) => item.id === defaultModelId);
            if (!cfg) {
                return "默认模型";
            }
            const group = groups.find((item) => item.configId === cfg.id);
            const found = group?.models.find((item) => item.id === cfg.model);
            return found?.name || cfg.model || cfg.name;
        }
        const group = groups.find((item) => item.configId === modelId);
        const target = modelName ?? group?.defaultModel ?? "";
        const found = group?.models.find((item) => item.id === target);
        return found?.name || shortModelLabel(target);
    }, [defaultModelId, groups, modelId, modelName, models]);

    const effortTargetModel =
        selectedModelItem?.model ??
        (() => {
            if (defaultModelId === null) {
                return null;
            }
            const cfg = models.find((item) => item.id === defaultModelId);
            const group = cfg
                ? groups.find((item) => item.configId === cfg.id)
                : undefined;
            return group?.models.find((item) => item.id === cfg?.model) ?? null;
        })();
    const effortLevels = ["default", ...modelEffortLevels(effortTargetModel)];

    return (
        <div ref={rootRef} className="flex min-w-0 items-center gap-1">
            <button
                type="button"
                aria-label="选择供应商和模型"
                aria-haspopup="listbox"
                aria-expanded={open}
                title={
                    modelId === null
                        ? "跟随 Agent 默认模型，点击选择供应商与模型"
                        : "切换会话模型"
                }
                onClick={() => (open ? close() : openPopover())}
                className={`inline-flex h-8 max-w-[210px] items-center gap-1 rounded-[6px] px-2 text-[12px] transition-colors sm:max-w-[260px] ${
                    open
                        ? "bg-[var(--fill-soft)] text-[var(--fg)]"
                        : "text-[var(--fg)] hover:bg-[var(--fill-soft)]"
                }`}
            >
                <span className="truncate">
                    {splitModelLabel(triggerLabel).main}
                    {splitModelLabel(triggerLabel).suffix && (
                        <span className="text-[var(--fg-muted)]"> · {splitModelLabel(triggerLabel).suffix}</span>
                    )}
                </span>
                <ChevronDownIcon
                    className={`h-3 w-3 shrink-0 text-[var(--fg-faint)] transition-transform ${open ? "rotate-180" : ""}`}
                />
            </button>
            <button
                type="button"
                aria-label="选择思考等级"
                aria-expanded={open}
                title="思考等级（在模型弹层底部调整）"
                onClick={() => (open ? close() : openPopover())}
                className={`inline-flex h-8 shrink-0 items-center gap-1 rounded-[6px] px-2 text-[12px] transition-colors ${
                    open
                        ? "bg-[var(--fill-soft)] text-[var(--fg)]"
                        : "text-[var(--fg-muted)] hover:bg-[var(--fill-soft)] hover:text-[var(--fg)]"
                }`}
            >
                <SparkIcon className="h-3 w-3 shrink-0 text-[var(--fg-faint)]" />
                <span>思考 {effortShortCn(reasoningEffort)}</span>
            </button>

            <Popover
                open={open}
                onClose={close}
                anchorRef={rootRef}
                popoverRef={popoverRef}
                placement="top-start"
                minWidth={320}
                maxHeight={480}
                role="dialog"
                ariaLabel="模型选择"
                className="flex w-[min(400px,calc(100vw-16px))] flex-col overflow-hidden"
            >
                <div className="flex shrink-0 items-center gap-1.5 border-b border-[var(--border)] px-2.5 py-2">
                    <div className="min-w-0 flex-1">
                        <SearchInput
                            autoFocus
                            bordered={false}
                            value={query}
                            onChange={(event) => setQuery(event.target.value)}
                            onClear={() => setQuery("")}
                            onKeyDown={onSearchKeyDown}
                            placeholder="搜索供应商或模型"
                            className="h-7 px-1 sm:h-7"
                        />
                    </div>
                    <IconButton
                        size="sm"
                        title="刷新供应商模型目录"
                        aria-label="刷新模型列表"
                        disabled={loading}
                        onClick={() => void loadCatalog(true)}
                    >
                        <RefreshIcon
                            className={`h-3.5 w-3.5 ${loading ? "animate-spin" : ""}`}
                        />
                    </IconButton>
                </div>

                {loading && catalog === null && (
                    <div className="shrink-0 border-b border-[var(--border)] px-3 py-1.5 text-[11px] text-[var(--fg-muted)]">
                        正在拉取各供应商模型…
                    </div>
                )}
                {catalogError && (
                    <div className="shrink-0 border-b border-[var(--danger-border)] bg-[var(--danger-bg)] px-3 py-1.5 text-[11px] text-[var(--danger-fg)]">
                        模型目录拉取失败：{catalogError}（已显示默认模型）
                    </div>
                )}

                <div
                    ref={listRef}
                    className="min-h-0 flex-1 overflow-y-auto p-1.5"
                    role="listbox"
                    aria-label="供应商模型列表"
                >
                    {groupedRows.map((row) => {
                        if (row.type === "group") {
                            return (
                                <div
                                    key={`group-${row.group.configId}`}
                                    className="ui-menu-group flex items-center justify-between gap-2"
                                >
                                    <span className="truncate">
                                        {row.group.providerName}
                                    </span>
                                    {row.group.error && (
                                        <span
                                            title={row.group.error}
                                            className="cursor-help text-[var(--warning-fg)]"
                                        >
                                            拉取失败
                                        </span>
                                    )}
                                </div>
                            );
                        }
                        const { entry, index } = row;
                        if (entry.type === "default") {
                            const active = modelId === null;
                            return (
                                <button
                                    key={DEFAULT_KEY}
                                    type="button"
                                    role="option"
                                    aria-selected={active}
                                    data-flat-index={0}
                                    data-active-row={
                                        activeKey === DEFAULT_KEY
                                            ? "true"
                                            : "false"
                                    }
                                    data-highlighted={
                                        activeKey === DEFAULT_KEY
                                            ? "true"
                                            : "false"
                                    }
                                    onMouseDown={(event) =>
                                        event.preventDefault()
                                    }
                                    onMouseEnter={() =>
                                        setActiveKey(DEFAULT_KEY)
                                    }
                                    onClick={() =>
                                        chooseModel(
                                            {
                                                configId: 0,
                                            } as ProviderCatalogGroup,
                                            null,
                                        )
                                    }
                                    className="ui-menu-item"
                                >
                                    <span className="flex h-5 w-5 shrink-0 items-center justify-center rounded-[4px] bg-[var(--fill-soft)] text-[10px] font-medium text-[var(--fg-muted)]">
                                        A
                                    </span>
                                    <span className="min-w-0 flex-1">
                                        <span
                                            className={`block truncate text-[12px] leading-4 ${active ? "font-medium" : ""}`}
                                        >
                                            跟随 Agent 默认
                                        </span>
                                    </span>
                                    {active && (
                                        <CheckIcon className="h-3.5 w-3.5 shrink-0 text-[var(--fg)]" />
                                    )}
                                </button>
                            );
                        }
                        const isSelected =
                            modelId === entry.group.configId &&
                            (modelName ?? entry.group.defaultModel) ===
                                entry.model.id;
                        const isActive = activeKey === entry.key;
                        const isDefault =
                            entry.group.defaultModel === entry.model.id;
                        return (
                            <button
                                key={entry.key}
                                type="button"
                                role="option"
                                aria-selected={isSelected}
                                data-flat-index={index}
                                data-active-row={isActive ? "true" : "false"}
                                data-highlighted={isActive ? "true" : "false"}
                                onMouseDown={(event) => event.preventDefault()}
                                onMouseEnter={() => setActiveKey(entry.key)}
                                onFocus={() => setActiveKey(entry.key)}
                                onClick={() =>
                                    chooseModel(entry.group, entry.model)
                                }
                                className="ui-menu-item"
                            >
                                <ModelGlyph
                                    name={entry.model.name}
                                    id={entry.model.id}
                                />
                                <span className="min-w-0 flex-1">
                                    <span
                                        className={`block truncate text-[12px] leading-4 ${isSelected ? "font-medium" : ""}`}
                                    >
                                        {splitModelLabel(entry.model.name).main}
                                        {splitModelLabel(entry.model.name).suffix && (
                                            <span className="font-normal text-[var(--fg-muted)]">
                                                {" · "}{splitModelLabel(entry.model.name).suffix}
                                            </span>
                                        )}
                                    </span>
                                    {entry.model.name !== entry.model.id && (
                                        <span className="block truncate text-[10px] leading-3.5 text-[var(--fg-faint)]">
                                            {entry.model.ownedBy &&
                                            entry.model.ownedBy !==
                                                entry.group.providerName
                                                ? `${entry.model.ownedBy} · `
                                                : ""}
                                            {entry.model.id}
                                        </span>
                                    )}
                                </span>
                                {isDefault && (
                                    <span
                                        className="shrink-0 text-[10px] text-[var(--fg-faint)]"
                                        title="该供应商的默认模型"
                                    >
                                        默认
                                    </span>
                                )}
                                {isSelected && (
                                    <CheckIcon className="h-3.5 w-3.5 shrink-0 text-[var(--fg)]" />
                                )}
                            </button>
                        );
                    })}
                    {flat.length === 0 && <EmptyHint text="没有匹配的模型" />}
                </div>

                {capabilityItem && (narrow || flyoutPos === null) && (
                    <div className="shrink-0 border-t border-[var(--border)] bg-[var(--bg-deep)] px-3 py-2.5">
                        <CapabilityContent item={capabilityItem} />
                    </div>
                )}

                <div className="shrink-0 border-t border-[var(--border)] bg-[var(--bg-deep)] px-2.5 py-2">
                    <div className="mb-1.5 flex items-center justify-between px-0.5 text-[10px] leading-3 text-[var(--fg-muted)]">
                        <span>思考等级</span>
                        <span className="max-w-[200px] truncate text-[var(--fg-faint)]">
                            {effortTargetModel
                                ? `应用于 ${effortTargetModel.name}`
                                : "会话思考设置"}
                        </span>
                    </div>
                    <div className="flex items-center gap-1 rounded-[8px] bg-[var(--fill-soft)] p-1">
                        {effortLevels.map((level) => {
                            const selected = reasoningEffort === level;
                            return (
                                <button
                                    key={level}
                                    type="button"
                                    aria-pressed={selected}
                                    title={EFFORT_FULL_LABELS[level] ?? level}
                                    onClick={() => onReasoningChange(level)}
                                    className={`min-w-0 flex-1 truncate rounded-[6px] py-1 text-[10px] transition-colors sm:text-[11px] ${
                                        selected
                                            ? "bg-[var(--bg-surface)] font-medium text-[var(--fg)] shadow-sm"
                                            : "text-[var(--fg-muted)] hover:text-[var(--fg)]"
                                    }`}
                                >
                                    {EFFORT_BUTTON_LABELS[level] ?? level}
                                </button>
                            );
                        })}
                    </div>
                </div>
            </Popover>

            {open &&
                useFloatingFlyout &&
                flyoutPos &&
                capabilityItem &&
                createPortal(
                    <div
                        ref={flyoutRef}
                        className="ui-popover animate-message-in pointer-events-none p-3"
                        style={{
                            position: "fixed",
                            top: flyoutPos.top,
                            left: flyoutPos.left,
                            width: FLYOUT_WIDTH,
                            zIndex: 90,
                        }}
                    >
                        <CapabilityContent item={capabilityItem} />
                    </div>,
                    document.body,
                )}
        </div>
    );
}

function CapabilityContent({ item }: { item: ModelItem }) {
    const { model, group } = item;
    const icons: Record<string, ReactNode> = {
        image: <ImageIcon className="h-3.5 w-3.5" />,
        pdf: <FileTextIcon className="h-3.5 w-3.5" />,
        audio: <AudioIcon className="h-3.5 w-3.5" />,
        video: <VideoIcon className="h-3.5 w-3.5" />,
        reasoning: <BrainIcon className="h-3.5 w-3.5" />,
        tool: <ToolIcon className="h-3.5 w-3.5" />,
    };
    const rows = modelCapabilityFlags(model).map((flag) => ({
        icon: icons[flag.key] ?? <ToolIcon className="h-3.5 w-3.5" />,
        label: flag.label,
        value: flag.supported,
    }));

    return (
        <div className="flex flex-col gap-2 text-[12px] leading-4">
            <div className="flex items-center gap-2">
                <ModelGlyph name={model.name} id={model.id} />
                <span className="truncate text-[12px] font-medium text-[var(--fg)]">
                    {model.name}
                </span>
            </div>
            <div className="flex flex-col gap-1.5">
                <div className="flex items-center gap-4">
                    <span className="shrink-0 text-[var(--fg-muted)]">
                        提供商
                    </span>
                    <span className="ml-auto min-w-0 truncate text-right text-[var(--fg)]">
                        {group.providerName}
                    </span>
                </div>
                {model.contextWindow != null && (
                    <div className="flex items-center gap-4">
                        <span className="shrink-0 text-[var(--fg-muted)]">
                            上下文
                        </span>
                        <span className="ml-auto min-w-0 truncate text-right tabular-nums text-[var(--fg)]">
                            {formatContextWindow(model.contextWindow)}
                        </span>
                    </div>
                )}
            </div>
            {rows.length > 0 && (
                <div className="flex flex-col gap-1.5 border-t border-[var(--border)] pt-2">
                    {rows.map((row) => (
                        <div
                            key={row.label}
                            className="flex items-center gap-4"
                        >
                            <span className="flex items-center gap-2 text-[var(--fg-muted)]">
                                <span className="text-[var(--fg-muted)]">
                                    {row.icon}
                                </span>
                                {row.label}
                            </span>
                            <span className="ml-auto">
                                {row.value ? (
                                    <CheckIcon className="h-3.5 w-3.5 text-[var(--fg)]" />
                                ) : (
                                    <span className="block w-3.5 text-center text-[var(--fg-faint)]">
                                        —
                                    </span>
                                )}
                            </span>
                        </div>
                    ))}
                </div>
            )}
        </div>
    );
}

function ModelGlyph({ name, id }: { name: string; id: string }) {
    const source = (name || id || "M").trim();
    const ch = Array.from(source)[0]?.toUpperCase() ?? "M";
    return (
        <span className="flex h-5 w-5 shrink-0 items-center justify-center rounded-[4px] bg-[var(--fill-soft)] font-mono text-[10px] font-medium text-[var(--fg-muted)]">
            {ch}
        </span>
    );
}

function RefreshIcon({ className }: { className?: string }) {
    return (
        <svg
            className={className}
            viewBox="0 0 24 24"
            fill="none"
            stroke="currentColor"
            strokeWidth="1.8"
            strokeLinecap="round"
            strokeLinejoin="round"
            aria-hidden="true"
        >
            <path d="M21 12a9 9 0 0 0-15.3-6.4L3 8" />
            <path d="M3 3v5h5" />
            <path d="M3 12a9 9 0 0 0 15.3 6.4L21 16" />
            <path d="M21 21v-5h-5" />
        </svg>
    );
}
