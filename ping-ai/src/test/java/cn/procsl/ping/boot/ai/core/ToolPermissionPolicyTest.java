package cn.procsl.ping.boot.ai.core;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.tool.metadata.DefaultToolMetadata;
import org.springframework.ai.tool.metadata.ToolMetadata;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("工具权限规则策略")
class ToolPermissionPolicyTest {

    private static final ToolMetadata CONFIRM_METADATA = new DefaultToolMetadata(false, true);
    private static final ToolMetadata NO_CONFIRM_METADATA = new DefaultToolMetadata(false, false);

    @Test
    @DisplayName("通配符支持跨空格与斜杠、单字符 ? 以及正则特殊字符字面量")
    void wildcardSemantics() {
        PermissionRule shellAll = PermissionRule.of("shell", "git status *", "allow");
        assertTrue(shellAll.matches("shell", "git status --short"));
        assertFalse(shellAll.matches("shell", "git status"), "带前导空格的通配模式不覆盖无参数裸命令");
        assertTrue(PermissionRule.of("shell", "git status", "allow").matches("shell", "git status"));
        assertFalse(shellAll.matches("shell", "git push origin main"));

        PermissionRule crossSlash = PermissionRule.of("*", "src/*", "deny");
        assertTrue(crossSlash.matches("read", "src/main/java/A.java"));

        PermissionRule question = PermissionRule.of("read", "file?.txt", "ask");
        assertTrue(question.matches("read", "file1.txt"));
        assertFalse(question.matches("read", "file12.txt"));

        PermissionRule specialChars = PermissionRule.of("read", "a(1).+b$[x]/*.java", "deny");
        assertTrue(specialChars.matches("read", "a(1).+b$[x]/Main.java"));
        assertFalse(specialChars.matches("read", "aX1Yb$[x]/Main.java"));

        assertFalse(shellAll.matches("bash", "git status --short"), "工具名不匹配通配规则不命中");
        assertTrue(PermissionRule.of("*", "*", "deny").matches("anything", "任意内容"));
    }

    @Test
    @DisplayName("规则 last-match-wins，未命中规则时回退工具确认开关与元数据默认值")
    void lastMatchWinsAndFallback() {
        List<PermissionRule> rules = List.of(
            PermissionRule.of("shell", "*", "ask"),
            PermissionRule.of("shell", "git *", "allow"),
            PermissionRule.of("shell", "git push *", "deny"),
            PermissionRule.of("read", ".env*", "deny"));
        ToolPermissionPolicy policy = new ToolPermissionPolicy(rules,
            Map.of("shell", false, "write", true));

        assertEquals(PermissionEffect.ALLOW,
            policy.effectOf("shell", "{\"command\":\"git status\"}", null));
        assertEquals(PermissionEffect.DENY,
            policy.effectOf("shell", "{\"command\":\"git push origin main\"}", null));
        assertEquals(PermissionEffect.ASK,
            policy.effectOf("shell", "{\"command\":\"rm -rf /tmp/x\"}", null), "显式规则覆盖布尔确认开关");
        assertEquals(PermissionEffect.DENY,
            policy.effectOf("read", "{\"path\":\".env.local\"}", null));
        assertEquals(PermissionEffect.ASK,
            policy.effectOf("write", "{\"path\":\"a.txt\"}", null), "无规则命中走确认开关");
        assertEquals(PermissionEffect.ASK,
            policy.effectOf("other", "{}", CONFIRM_METADATA), "无配置时回退工具元数据");
        assertEquals(PermissionEffect.ALLOW,
            policy.effectOf("other", "{}", NO_CONFIRM_METADATA));

        ToolPermissionPolicy policyFromMetadata = ToolPermissionPolicy.fromConfirmations(Map.of());
        assertFalse(policyFromMetadata.requiresConfirmation(
            new AssistantMessage.ToolCall("1", "function", "other", "{}"), NO_CONFIRM_METADATA));
        assertTrue(policyFromMetadata.asConfirmationPolicy().requiresConfirmation(
            new AssistantMessage.ToolCall("2", "function", "other", "{}"), CONFIRM_METADATA));
    }

    @Test
    @DisplayName("各工具资源参数提取优先级与异常 JSON 容错")
    void resourceExtraction() {
        assertEquals("git status -s",
            ToolPermissionPolicy.resourceOf("shell", "{\"command\":\"  git status -s  \"}"));
        assertEquals("ls", ToolPermissionPolicy.resourceOf("bash", "{\"cmd\":\"ls\"}"));
        assertEquals("src/A.java", ToolPermissionPolicy.resourceOf("read", "{\"file_path\":\"src/A.java\"}"));
        assertEquals("a.txt", ToolPermissionPolicy.resourceOf("write", "{\"path\":\"a.txt\"}"));
        assertEquals("id-123", ToolPermissionPolicy.resourceOf("read", "{\"file_id\":\"id-123\"}"));
        assertEquals("**/*.java", ToolPermissionPolicy.resourceOf("glob", "{\"pattern\":\"**/*.java\"}"));
        assertEquals("@Service", ToolPermissionPolicy.resourceOf("grep", "{\"regex\":\"@Service\"}"));
        assertEquals("", ToolPermissionPolicy.resourceOf("shell", "not json"));
        assertEquals("", ToolPermissionPolicy.resourceOf("shell", "[1,2]"));
        assertEquals("", ToolPermissionPolicy.resourceOf("unknown", "{\"foo\":\"bar\"}"));
        assertEquals("", ToolPermissionPolicy.resourceOf("shell", null));
    }

    @Test
    @DisplayName("规则构造与规格字符串解析的参数校验")
    void ruleValidationAndSpecParsing() {
        PermissionRule colonSpec = PermissionRule.parseSpec("read:/tmp/a:b:deny");
        assertEquals("read", colonSpec.tool());
        assertEquals("/tmp/a:b", colonSpec.resource());
        assertEquals(PermissionEffect.DENY, colonSpec.effect());

        assertEquals("*", new PermissionRule(" ", null, PermissionEffect.ALLOW).tool());
        assertEquals("*", new PermissionRule("*", "", PermissionEffect.ALLOW).resource());
        assertEquals("*", PermissionRule.of("read", null, "ask").resource());

        assertThrows(IllegalArgumentException.class, () -> PermissionRule.parseSpec("shell:allow"));
        assertThrows(IllegalArgumentException.class, () -> PermissionRule.parseSpec("shell::deny:extra:"));
        assertThrows(IllegalArgumentException.class, () -> PermissionRule.parseSpec("shell::deny"));
        assertThrows(IllegalArgumentException.class, () -> PermissionEffect.parse("maybe"));
        assertThrows(IllegalArgumentException.class, () -> PermissionEffect.parse(null));
        assertThrows(IllegalArgumentException.class, () -> new PermissionRule("read", "*", null));
        assertThrows(IllegalArgumentException.class,
            () -> PermissionRule.fromMap(Map.of("tool", "read")));

        assertEquals("allow", PermissionEffect.ALLOW.value());
        assertEquals("ask", PermissionEffect.ASK.value());
        assertEquals("deny", PermissionEffect.DENY.value());
    }

    @Test
    @DisplayName("PermissionRuleService 三层规则优先级、元数据容错与 JSON 配置解析")
    void permissionRuleServiceLayers() {
        ToolSettingService toolSettings = mock(ToolSettingService.class);
        when(toolSettings.effectiveSessionConfirmations(org.mockito.ArgumentMatchers.anyString()))
            .thenReturn(Map.of("shell", true));

        String globalJson = """
            [{"tool":"shell","resource":"*","effect":"ask"},
             {"tool":"shell","resource":"git *","effect":"allow"}]
            """;
        PermissionRuleService service = new PermissionRuleService(toolSettings, JsonMapper.builder().build(), globalJson);
        assertEquals(2, service.globalRules().size());

        Map<String, Object> metadata = Map.of(
            PermissionRuleService.METADATA_KEY, List.of(
                Map.of("tool", "shell", "resource", "git push *", "effect", "ask"),
                Map.of("tool", "shell", "resource", "bad-effect", "effect", "bogus"),
                "not-a-map"));
        List<PermissionRule> extra = List.of(PermissionRule.of("shell", "git push origin main", "deny"));

        ToolPermissionPolicy policy = service.policyForMetadata(metadata, extra);
        assertEquals(PermissionEffect.ALLOW,
            policy.effectOf("shell", "{\"command\":\"git status\"}", null), "global 规则生效");
        assertEquals(PermissionEffect.DENY,
            policy.effectOf("shell", "{\"command\":\"git push origin main\"}", null), "运行级规则覆盖全局与会话");
        assertEquals(PermissionEffect.ASK,
            policy.effectOf("shell", "{\"command\":\"ls\"}", null));
        assertEquals(PermissionEffect.ASK,
            policy.effectOf("shell", "{\"command\":\"git push origin dev\"}", null), "会话规则覆盖全局 git * allow");
        assertEquals(PermissionEffect.ALLOW,
            policy.effectOf("shell", "{\"command\":\"git status\"}", null));

        List<Map<String, String>> stored = PermissionRuleService.normalizeForStorage(extra);
        assertEquals(List.of("deny"), stored.stream().map(m -> m.get("effect")).toList());
        assertEquals(1, PermissionRuleService.parseMetadataRules(
            Map.of(PermissionRuleService.METADATA_KEY, stored)).size());
        assertEquals(List.of(), PermissionRuleService.parseMetadataRules(null));
        assertEquals(List.of(), PermissionRuleService.normalizeForStorage(List.of()));

        PermissionRuleService blankGlobal = new PermissionRuleService(toolSettings,
            JsonMapper.builder().build(), " ");
        assertEquals(List.of(), blankGlobal.globalRules());
        assertThrows(IllegalArgumentException.class, () -> new PermissionRuleService(toolSettings,
            JsonMapper.builder().build(), "{broken json"));
        assertThrows(IllegalArgumentException.class, () -> new PermissionRuleService(toolSettings,
            JsonMapper.builder().build(), "[{\"tool\":\"x\",\"effect\":\"bad\"}]"));

        ToolPermissionPolicy fallbackConfirm = new ToolPermissionPolicy(List.of(), Map.of());
        assertEquals(PermissionEffect.ALLOW, fallbackConfirm.effectOf("x", "{}", null));
        assertEquals(PermissionEffect.ASK, fallbackConfirm.effectOf("x", "{}", CONFIRM_METADATA));
    }
}
