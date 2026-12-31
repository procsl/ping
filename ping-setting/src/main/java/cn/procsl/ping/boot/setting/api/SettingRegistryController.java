package cn.procsl.ping.boot.setting.api;

import cn.procsl.ping.boot.common.ErrorVO;
import cn.procsl.ping.boot.setting.service.Settings;
import cn.procsl.ping.boot.setting.service.SettingsFactory;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@Validated
@Tag(name = "SettingRegistry", description = "设置作用域与定义的管理注册接口（管理侧权限控制）")
@ApiResponses({
    @ApiResponse(responseCode = "400", description = "命名空间或注册参数不合法",
        content = @Content(schema = @Schema(implementation = ErrorVO.class)))
})
public class SettingRegistryController {

    private final SettingsFactory factory;

    public SettingRegistryController(SettingsFactory factory) {
        this.factory = factory;
    }

    @Operation(operationId = "listSettingDefinitions", summary = "查询命名空间下的设置项定义",
        description = "返回指定命名空间已注册的全部设置项定义及其默认值、类型与描述")
    @GetMapping(path = "/v1/ai/settings/{namespace}/definitions")
    public List<Settings.DefinitionView> definitions(
        @Parameter(description = "命名空间标识", required = true, example = "agent")
        @Size(max = 64) @PathVariable String namespace) {
        return this.factory.open(namespace).schema();
    }

    @Operation(operationId = "registerSettingDefinitions", summary = "幂等注册设置项定义",
        description = "批量注册或更新设置项定义（幂等）；返回注册后的全部定义")
    @PostMapping(path = "/v1/ai/settings/{namespace}/definitions")
    public List<Settings.DefinitionView> registerDefinitions(
        @Parameter(description = "命名空间标识", required = true, example = "agent")
        @Size(max = 64) @PathVariable String namespace,
        @io.swagger.v3.oas.annotations.parameters.RequestBody(
            description = "设置项定义种子列表", required = true)
        @RequestBody @NotEmpty @Valid List<Settings.DefinitionSeed> seeds) {
        Settings settings = this.factory.open(namespace);
        settings.registerDefinitions(seeds);
        return settings.schema();
    }

    @Operation(operationId = "listSettingScopes", summary = "查询命名空间下的作用域列表",
        description = "按注册顺序返回指定命名空间的设置作用域")
    @GetMapping(path = "/v1/ai/settings/{namespace}/scopes")
    public List<Settings.ScopeView> scopes(
        @Parameter(description = "命名空间标识", required = true, example = "agent")
        @Size(max = 64) @PathVariable String namespace) {
        return this.factory.open(namespace).scopes();
    }

    @Operation(operationId = "registerSettingScopes", summary = "幂等注册作用域",
        description = "批量注册作用域并写入顺序（幂等）；返回注册后的作用域列表")
    @PostMapping(path = "/v1/ai/settings/{namespace}/scopes")
    public List<Settings.ScopeView> registerScopes(
        @Parameter(description = "命名空间标识", required = true, example = "agent")
        @Size(max = 64) @PathVariable String namespace,
        @io.swagger.v3.oas.annotations.parameters.RequestBody(
            description = "作用域种子列表（列表顺序即展示顺序）", required = true)
        @RequestBody @NotEmpty @Valid List<Settings.ScopeSeed> seeds) {
        Settings settings = this.factory.open(namespace);
        settings.registerScopes(seeds);
        return settings.scopes();
    }
}
