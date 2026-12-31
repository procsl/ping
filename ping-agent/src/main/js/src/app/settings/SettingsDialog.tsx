import { useEffect, useState } from "react";
import type {
    AgentConfigView,
    ConfigApi,
    FileApi,
    ModelConfigView,
    SettingsApi,
    WorkspaceApi,
} from "../../sdk";
import { createWorkspaceApi } from "../../sdk";
import {
    ChevronLeftIcon,
    ChevronRightIcon,
    CodeIcon,
    CloseIcon,
    SettingsIcon,
    ShieldIcon,
    SparklesIcon,
    ToolIcon,
} from "../icons";
import { IconButton, ModalShell } from "../ui";
import AgentPanel from "./panels/AgentPanel";
import GeneralPanel from "./panels/GeneralPanel";
import PermissionsPanel from "./panels/PermissionsPanel";
import ProviderPanel from "./panels/ProviderPanel";
import ToolsPanel from "./panels/ToolsPanel";
import WorkspacesPanel from "./panels/WorkspacesPanel";

export type SettingsSection = "general" | "agents" | "providers" | "tools" | "permissions" | "workspaces";

const DEFAULT_WORKSPACE_API = createWorkspaceApi();

type Props = {
    open: boolean;
    configApi: ConfigApi;
    settingsApi: SettingsApi;
    fileApi: FileApi;
    agents: AgentConfigView[];
    models: ModelConfigView[];
    onClose: () => void;
    onAgentsChanged: () => Promise<void>;
    onModelsChanged: () => Promise<void>;
    initialSection?: SettingsSection;
    workspaceApi?: WorkspaceApi;
};

const NAV_ITEMS: Array<{
    id: SettingsSection;
    label: string;
    description: string;
    icon: React.ReactNode;
}> = [
    {
        id: "general",
        label: "通用",
        description: "外观与全局默认",
        icon: <SettingsIcon className="h-4 w-4"/>,
    },
    {
        id: "agents",
        label: "Agent",
        description: "角色与模型配置",
        icon: <SparklesIcon className="h-4 w-4"/>,
    },
    {
        id: "providers",
        label: "模型供应商",
        description: "接口、密钥与模型",
        icon: <CodeIcon className="h-4 w-4"/>,
    },
    {
        id: "tools",
        label: "工具",
        description: "全局调用确认策略",
        icon: <ToolIcon className="h-4 w-4"/>,
    },
    {
        id: "workspaces",
        label: "工作区",
        description: "本地目录、SSH 与代理",
        icon: <CodeIcon className="h-4 w-4"/>,
    },
    {
        id: "permissions",
        label: "权限",
        description: "allow / ask / deny 规则",
        icon: <ShieldIcon className="h-4 w-4"/>,
    },
];

export default function SettingsDialog({
    open,
    configApi,
    settingsApi,
    fileApi,
    agents,
    models,
    onClose,
    onAgentsChanged,
    onModelsChanged,
    initialSection = "general",
    workspaceApi = DEFAULT_WORKSPACE_API,
}: Props) {
    const [section, setSection] = useState<SettingsSection>(initialSection);
    const [mobileDetail, setMobileDetail] = useState(false);

    useEffect(() => {
        if (open) {
            setSection(initialSection);
            setMobileDetail(false);
        }
    }, [initialSection, open]);

    const selectSection = (next: SettingsSection) => {
        setSection(next);
        setMobileDetail(true);
    };

    const active = NAV_ITEMS.find(item => item.id === section) ?? NAV_ITEMS[0];

    return (
        <ModalShell
            open={open}
            onClose={onClose}
            ariaLabel="设置中心"
            mobileSheet={false}
            fullscreenOnMobile
            className="h-[100dvh] max-h-[100dvh] w-full max-w-none sm:h-[86vh] sm:max-h-[86vh] sm:w-[calc(100vw-32px)] sm:max-w-[1040px] sm:rounded-[14px]"
        >
            <header className="flex shrink-0 items-center gap-2.5 border-b border-[var(--border)] px-4 pb-3 pt-[calc(0.75rem+env(safe-area-inset-top))] sm:px-5 sm:py-3.5">
                <span className="flex h-8 w-8 shrink-0 items-center justify-center rounded-[8px] border border-[var(--border)] bg-[var(--bg-deep)] text-[var(--fg-muted)]">
                    <SettingsIcon className="h-4 w-4"/>
                </span>
                <div className="min-w-0 flex-1">
                    <h2 className="truncate text-[15px] font-medium leading-5 text-[var(--fg)] sm:text-[14px]">设置中心</h2>
                    <p className="hidden truncate text-[11px] leading-4 text-[var(--fg-muted)] sm:block">
                        全局设置由后端持久化，会话设置可按需覆盖与恢复继承
                    </p>
                </div>
                <IconButton aria-label="关闭设置中心" onClick={onClose}>
                    <CloseIcon className="h-4 w-4"/>
                </IconButton>
            </header>

            <div className="flex min-h-0 flex-1 overflow-hidden">
                <aside
                    className={`${mobileDetail ? "hidden" : "flex"} w-full shrink-0 flex-col border-[var(--border)] bg-[var(--bg-deep)] p-2.5 md:flex md:w-[210px] md:border-r`}
                >
                    <nav className="flex-1 space-y-1 overflow-y-auto" aria-label="设置分类">
                        {NAV_ITEMS.map(item => {
                            const activeItem = item.id === section;
                            return (
                                <button
                                    key={item.id}
                                    type="button"
                                    aria-label={item.label}
                                    aria-current={activeItem ? "page" : undefined}
                                    onClick={() => selectSection(item.id)}
                                    className={`flex w-full items-center gap-2.5 rounded-[8px] px-2.5 py-2 text-left transition-colors ${
                                        activeItem
                                            ? "bg-[var(--bg-surface)] text-[var(--fg)] shadow-[var(--card-shadow)]"
                                            : "text-[var(--fg-muted)] hover:bg-[var(--fill-soft)] hover:text-[var(--fg)]"
                                    }`}
                                >
                                    <span className={`flex h-7 w-7 shrink-0 items-center justify-center rounded-[6px] ${
                                        activeItem
                                            ? "bg-[var(--contrast-bg)] text-[var(--contrast-fg)]"
                                            : "bg-[var(--fill-soft)] text-[var(--fg-muted)]"
                                    }`}>
                                        {item.icon}
                                    </span>
                                    <span className="min-w-0 flex-1">
                                        <span className="block truncate text-[12px] font-medium leading-4">
                                            {item.label}
                                        </span>
                                        <span className="mt-0.5 block truncate text-[10px] leading-3.5 text-[var(--fg-faint)]">
                                            {item.description}
                                        </span>
                                    </span>
                                    <ChevronRightIcon className="h-3.5 w-3.5 shrink-0 text-[var(--fg-faint)] md:hidden"/>
                                </button>
                            );
                        })}
                    </nav>
                    <div className="mt-3 hidden rounded-[8px] border border-[var(--border)] bg-[var(--bg-surface)] px-2.5 py-2 text-[10px] leading-4 text-[var(--fg-faint)] md:block">
                        主题偏好保存在本机，其余业务设置以服务端为准。
                    </div>
                </aside>

                <section className={`${mobileDetail ? "flex" : "hidden"} min-w-0 flex-1 flex-col overflow-hidden md:flex`}>
                    <div className="flex shrink-0 items-center gap-2 border-b border-[var(--border)] px-3 py-2.5 md:hidden">
                        <IconButton
                            size="sm"
                            aria-label="返回设置分类"
                            onClick={() => setMobileDetail(false)}
                        >
                            <ChevronLeftIcon className="h-4 w-4"/>
                        </IconButton>
                        <span className="text-[13px] font-medium text-[var(--fg)]">{active.label}</span>
                    </div>
                    <div className="min-h-0 flex-1 overflow-y-auto p-4 pb-[calc(1rem+env(safe-area-inset-bottom))] sm:p-5">
                        {section === "general" && (
                            <GeneralPanel settingsApi={settingsApi} agents={agents} models={models}/>
                        )}
                        {section === "agents" && (
                            <AgentPanel
                                api={configApi}
                                settingsApi={settingsApi}
                                fileApi={fileApi}
                                agents={agents}
                                models={models}
                                onAgentsChanged={onAgentsChanged}
                            />
                        )}
                        {section === "providers" && (
                            <ProviderPanel
                                api={configApi}
                                models={models}
                                onModelsChanged={onModelsChanged}
                            />
                        )}
                        {section === "tools" && <ToolsPanel api={configApi}/>}
                        {section === "workspaces" && <WorkspacesPanel api={workspaceApi}/>}
                        {section === "permissions" && (
                            <PermissionsPanel settingsApi={settingsApi} configApi={configApi}/>
                        )}
                    </div>
                </section>
            </div>
        </ModalShell>
    );
}
