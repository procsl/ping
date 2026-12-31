import { useMemo } from "react";
import type {
    AgentConfigView,
    ConfigApi,
    FileApi,
    ModelConfigView,
    SettingsApi,
    WorkspaceApi,
} from "../sdk";
import { createSettingsApi } from "../sdk";
import SettingsDialog from "./settings/SettingsDialog";
import type { SettingsSection } from "./settings/SettingsDialog";

type Props = {
    open: boolean;
    api: ConfigApi;
    fileApi: FileApi;
    agents: AgentConfigView[];
    models: ModelConfigView[];
    onClose: () => void;
    onAgentsChanged: () => Promise<void>;
    onModelsChanged: () => Promise<void>;
    settingsApi?: SettingsApi;
    initialSection?: SettingsSection;
    workspaceApi?: WorkspaceApi;
};

export default function ConfigDialog(props: Props) {
    const fallbackSettingsApi = useMemo(() => createSettingsApi(), []);
    return (
        <SettingsDialog
            open={props.open}
            configApi={props.api}
            settingsApi={props.settingsApi ?? fallbackSettingsApi}
            workspaceApi={props.workspaceApi}
            fileApi={props.fileApi}
            agents={props.agents}
            models={props.models}
            onClose={props.onClose}
            onAgentsChanged={props.onAgentsChanged}
            onModelsChanged={props.onModelsChanged}
            initialSection={props.initialSection}
        />
    );
}
