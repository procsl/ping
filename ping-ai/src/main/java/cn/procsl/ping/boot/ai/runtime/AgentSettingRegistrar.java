package cn.procsl.ping.boot.ai.runtime;

import cn.procsl.ping.boot.ai.runtime.RuntimeSettingsResolver;
import cn.procsl.ping.boot.setting.Settings;
import cn.procsl.ping.boot.setting.SettingsFactory;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class AgentSettingRegistrar {

    private final SettingsFactory factory;

    public AgentSettingRegistrar(SettingsFactory factory) {
        this.factory = factory;
    }

    @PostConstruct
    public void initialize() {
        Settings settings = factory.open(RuntimeSettingsResolver.NAMESPACE);
        settings.registerScopes(List.of(
            new Settings.ScopeSeed(RuntimeSettingsResolver.SCOPE_GLOBAL, 0, "全局默认设置"),
            new Settings.ScopeSeed(RuntimeSettingsResolver.SCOPE_PROJECT, 1, "项目级覆盖"),
            new Settings.ScopeSeed(RuntimeSettingsResolver.SCOPE_SESSION, 2, "会话级覆盖")));
        settings.registerDefinitions(List.of(
            new Settings.DefinitionSeed(RuntimeSettingsResolver.AGENT_DEFAULT_ID,
                Settings.ValueType.LONG.name(),
                "新会话默认使用的 Agent 配置 ID，未设置时使用 ID 最小的 Agent", null),
            new Settings.DefinitionSeed(RuntimeSettingsResolver.MODEL_DEFAULT_REF,
                Settings.ValueType.JSON.name(),
                "新会话默认模型引用，结构为 {config_id, model_name}，未设置时遵循 Agent 自身模型", null),
            new Settings.DefinitionSeed(RuntimeSettingsResolver.REASONING_EFFORT,
                Settings.ValueType.STRING.name(),
                "模型推理强度：default/none/minimal/low/medium/high/xhigh/max", "default"),
            new Settings.DefinitionSeed(RuntimeSettingsResolver.TOOLS_CONFIRMATIONS,
                Settings.ValueType.JSON.name(),
                "工具调用前确认开关覆盖映射：工具名 -> 是否确认", null),
            new Settings.DefinitionSeed(RuntimeSettingsResolver.PERMISSIONS_RULES,
                Settings.ValueType.JSON.name(),
                "权限规则列表，每项包含 tool、resource、effect", null)));
    }
}
