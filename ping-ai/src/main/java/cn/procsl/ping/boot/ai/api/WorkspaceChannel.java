package cn.procsl.ping.boot.ai.api;

import cn.procsl.ping.boot.ai.channel.Mapping;
import cn.procsl.ping.boot.ai.workspace.Workspaces;
import org.springframework.stereotype.Component;

@Component
public class WorkspaceChannel {

    private final Workspaces workspaces;

    public WorkspaceChannel(Workspaces workspaces) {
        this.workspaces = workspaces;
    }

    @Mapping("/v1/ai/workspaces")
    public Workspaces.CatalogView catalog() {
        return workspaces.catalog();
    }

    @Mapping(value = "/v1/ai/workspaces/ssh-proxies", method = "PUT")
    public Workspaces.CatalogView saveProxies(Workspaces.SaveProxiesRequest body) {
        return workspaces.saveProxies(body == null ? null : body.items());
    }

    @Mapping(value = "/v1/ai/workspaces/ssh-configs", method = "PUT")
    public Workspaces.CatalogView saveSshProfiles(Workspaces.SaveSshProfilesRequest body) {
        return workspaces.saveSshProfiles(body == null ? null : body.items());
    }

    @Mapping(value = "/v1/ai/workspaces/definitions", method = "PUT")
    public Workspaces.CatalogView saveDefinitions(Workspaces.SaveWorkspacesRequest body) {
        return workspaces.saveDefinitions(body == null ? null : body.items(), body == null ? null : body.defaultId());
    }

    @Mapping(value = "/v1/ai/workspaces/test", method = "POST")
    public Workspaces.TestResult test(Workspaces.TestRequest body) {
        return workspaces.test(body);
    }
}
