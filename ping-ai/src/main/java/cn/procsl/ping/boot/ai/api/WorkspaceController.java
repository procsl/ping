package cn.procsl.ping.boot.ai.api;

import cn.procsl.ping.boot.ai.workspace.Workspaces;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/ai/workspaces")
public class WorkspaceController {

    private final Workspaces workspaces;

    public WorkspaceController(Workspaces workspaces) {
        this.workspaces = workspaces;
    }

    @GetMapping
    public Workspaces.CatalogView catalog() {
        return workspaces.catalog();
    }

    @PutMapping("/ssh-proxies")
    public Workspaces.CatalogView saveProxies(@RequestBody(required = false) Workspaces.SaveProxiesRequest body) {
        return workspaces.saveProxies(body == null ? null : body.items());
    }

    @PutMapping("/ssh-configs")
    public Workspaces.CatalogView saveSshProfiles(@RequestBody(required = false) Workspaces.SaveSshProfilesRequest body) {
        return workspaces.saveSshProfiles(body == null ? null : body.items());
    }

    @PutMapping("/definitions")
    public Workspaces.CatalogView saveDefinitions(@RequestBody(required = false) Workspaces.SaveWorkspacesRequest body) {
        return workspaces.saveDefinitions(body == null ? null : body.items(), body == null ? null : body.defaultId());
    }

    @PostMapping("/test")
    public Workspaces.TestResult test(@RequestBody(required = false) Workspaces.TestRequest body) {
        return workspaces.test(body);
    }
}
