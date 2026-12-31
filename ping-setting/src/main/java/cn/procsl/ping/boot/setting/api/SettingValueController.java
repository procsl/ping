package cn.procsl.ping.boot.setting.api;

import cn.procsl.ping.boot.common.ErrorVO;
import cn.procsl.ping.boot.setting.domain.SettingException;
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
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@RestController
@Validated
@Tag(name = "SettingValue", description = "设置值读取与修改接口（运行时业务侧权限控制）")
@ApiResponses({
    @ApiResponse(responseCode = "400", description = "参数或设置值校验失败",
        content = @Content(schema = @Schema(implementation = ErrorVO.class))),
    @ApiResponse(responseCode = "404", description = "设置项或作用域不存在",
        content = @Content(schema = @Schema(implementation = ErrorVO.class)))
})
@RequiredArgsConstructor
public class SettingValueController {

    private final SettingsFactory factory;

    @Operation(operationId = "resolveSettingValues", summary = "按作用域链解析生效设置值",
        description = "按作用域注册的 sort_order 由低到高合并计算生效值，并返回每个键的来源作用域")
    @GetMapping(path = "/v1/ai/settings/{namespace}/resolved-values")
    public Settings.ResolvedView resolvedValues(
        @Parameter(description = "命名空间标识", required = true, example = "agent")
        @Size(max = 64) @PathVariable String namespace,
        @Parameter(description = "作用域名称列表，实际优先级由作用域注册的 sort_order 决定")
        @RequestParam(value = "scope", required = false) List<String> scopes,
        @Parameter(description = "与作用域名称一一对应的作用域实例 ID 列表")
        @RequestParam(value = "scope_id", required = false) List<String> scopeIds) {
        return this.factory.open(namespace).resolve(toScopeRefs(scopes, scopeIds));
    }

    @Operation(operationId = "getSettingScopeValues", summary = "读取指定作用域的设置值",
        description = "读取单个作用域实例下的设置键值集合")
    @GetMapping(path = "/v1/ai/settings/{namespace}/scopes/{scope}/values")
    public Settings.ValuesView values(
        @Parameter(description = "命名空间标识", required = true, example = "agent")
        @Size(max = 64) @PathVariable String namespace,
        @Parameter(description = "作用域名称", required = true, example = "global")
        @Size(max = 64) @PathVariable String scope,
        @Parameter(description = "作用域实例 ID（全局作用域可省略）")
        @Size(max = 255) @RequestParam(value = "scope_id", required = false) String scopeId) {
        return this.factory.open(namespace).values(new Settings.ScopeRef(scope, scopeId));
    }

    @Operation(operationId = "patchSettingScopeValues", summary = "批量写入或清除设置值",
        description = "对指定作用域实例批量覆盖 values 中的键并清除 clear 中列出的键，返回写入后的作用域值")
    @PatchMapping(path = "/v1/ai/settings/{namespace}/scopes/{scope}/values")
    public Settings.ValuesView patchValues(
        @Parameter(description = "命名空间标识", required = true, example = "agent")
        @Size(max = 64) @PathVariable String namespace,
        @Parameter(description = "作用域名称", required = true, example = "global")
        @Size(max = 64) @PathVariable String scope,
        @Parameter(description = "作用域实例 ID（全局作用域可省略）")
        @Size(max = 255) @RequestParam(value = "scope_id", required = false) String scopeId,
        @io.swagger.v3.oas.annotations.parameters.RequestBody(
            description = "要覆盖的键值与要清除的键列表", required = false)
        @Valid @RequestBody(required = false) PatchRequest body) {
        Settings settings = this.factory.open(namespace);
        Settings.ScopeRef ref = new Settings.ScopeRef(scope, scopeId);
        return settings.write(new Settings.Write(ref,
            body == null ? Map.of() : body.values(),
            body == null ? List.of() : body.clear()));
    }

    @Operation(operationId = "putSettingValue", summary = "设置单个键的设置值",
        description = "在指定作用域实例下写入单个键的值，返回写入后的作用域值")
    @PutMapping(path = "/v1/ai/settings/{namespace}/scopes/{scope}/values/{key}")
    public Settings.ValuesView putValue(
        @Parameter(description = "命名空间标识", required = true, example = "agent")
        @Size(max = 64) @PathVariable String namespace,
        @Parameter(description = "作用域名称", required = true, example = "global")
        @Size(max = 64) @PathVariable String scope,
        @Parameter(description = "设置项 key", required = true, example = "demo.limit")
        @Size(max = 200) @PathVariable String key,
        @Parameter(description = "作用域实例 ID（全局作用域可省略）")
        @Size(max = 255) @RequestParam(value = "scope_id", required = false) String scopeId,
        @io.swagger.v3.oas.annotations.parameters.RequestBody(
            description = "设置值包装对象", required = false)
        @Valid @RequestBody(required = false) ValueRequest body) {
        if (body == null) {
            throw new SettingException("SETTING_INVALID_ARGUMENT", "设置值请求体不能为空");
        }
        Settings settings = this.factory.open(namespace);
        Settings.ScopeRef ref = new Settings.ScopeRef(scope, scopeId);
        return settings.write(new Settings.Write(ref, Map.of(key, body.value()), List.of()));
    }

    @Operation(operationId = "deleteSettingValue", summary = "清除单个键的设置值",
        description = "删除指定作用域实例下的覆盖值，使其回退到继承或默认值")
    @DeleteMapping(path = "/v1/ai/settings/{namespace}/scopes/{scope}/values/{key}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteValue(
        @Parameter(description = "命名空间标识", required = true, example = "agent")
        @Size(max = 64) @PathVariable String namespace,
        @Parameter(description = "作用域名称", required = true, example = "global")
        @Size(max = 64) @PathVariable String scope,
        @Parameter(description = "设置项 key", required = true, example = "demo.limit")
        @Size(max = 200) @PathVariable String key,
        @Parameter(description = "作用域实例 ID（全局作用域可省略）")
        @Size(max = 255) @RequestParam(value = "scope_id", required = false) String scopeId) {
        Settings settings = this.factory.open(namespace);
        settings.write(new Settings.Write(new Settings.ScopeRef(scope, scopeId),
            Map.of(), List.of(key)));
    }

    private static List<Settings.ScopeRef> toScopeRefs(List<String> scopes, List<String> scopeIds) {
        List<String> names = scopes == null ? List.of() : scopes;
        List<String> ids = scopeIds == null ? List.of() : scopeIds;
        if (ids.size() > names.size()) {
            throw new SettingException("SETTING_INVALID_ARGUMENT", "scope_id 数量不能超过 scope");
        }
        List<Settings.ScopeRef> refs = new ArrayList<>(names.size());
        for (int i = 0; i < names.size(); i++) {
            refs.add(new Settings.ScopeRef(names.get(i), i < ids.size() ? ids.get(i) : ""));
        }
        return refs;
    }

    public record ValueRequest(@NotNull @Schema(description = "设置值，须符合定义的值类型") Object value) {
    }

    public record PatchRequest(
        @Size(max = 200) @Schema(description = "要覆盖写入的键值映射") Map<String, Object> values,
        @Size(max = 200) @Schema(description = "要清除覆盖值的键列表") List<String> clear) {
    }
}
