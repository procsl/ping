package cn.procsl.ping.boot.ai.config;

public final class AgentSettingKeys {

    public static final String SYSTEM = "ai";
    public static final String SCOPE_GLOBAL = "global";
    public static final String SCOPE_PROJECT = "project";
    public static final String SCOPE_SESSION = "session";

    public static final String AGENT_DEFAULT_ID = "agent.default_id";
    public static final String MODEL_DEFAULT_REF = "model.default_ref";
    public static final String REASONING_EFFORT = "runtime.reasoning_effort";
    public static final String TOOLS_CONFIRMATIONS = "tools.confirmations";
    public static final String PERMISSIONS_RULES = "permissions.rules";

    private AgentSettingKeys() {
    }
}
