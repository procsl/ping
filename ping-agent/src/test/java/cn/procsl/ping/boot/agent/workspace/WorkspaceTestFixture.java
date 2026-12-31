package cn.procsl.ping.boot.agent.workspace;

import cn.procsl.ping.boot.setting.service.Settings;
import cn.procsl.ping.boot.setting.service.SettingsFactory;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public final class WorkspaceTestFixture {

    private WorkspaceTestFixture() {
    }

    public static WorkspaceRegistry create(Path defaultLocalRoot) {
        return create(defaultLocalRoot, Path.of(System.getProperty("java.io.tmpdir"),
            "test-known-hosts-" + System.nanoTime()));
    }

    @SuppressWarnings("unchecked")
    private static final Map<WorkspaceRegistry, Map<String, Map<String, Object>>> STORES = new java.util.WeakHashMap<>();

    public static Map<String, Object> globalValues(WorkspaceRegistry workspaces) {
        synchronized (STORES) {
            return copy(STORES.get(workspaces).get("global:"));
        }
    }

    public static void putSetting(WorkspaceRegistry workspaces, String key, Object value) {
        synchronized (STORES) {
            STORES.get(workspaces).computeIfAbsent("global:", k -> new ConcurrentHashMap<>()).put(key, value);
        }
    }

    public static WorkspaceRegistry create(Path defaultLocalRoot, Path knownHostsFile) {
        Map<String, Map<String, Object>> values = new ConcurrentHashMap<>();
        Settings settings = mock(Settings.class);
        when(settings.values(any())).thenAnswer(inv -> {
            Settings.ScopeRef ref = inv.getArgument(0);
            return new Settings.ValuesView(ref, copy(values.get(scopeKey(ref))));
        });
        when(settings.resolve(anyList())).thenAnswer(inv -> {
            List<Settings.ScopeRef> refs = inv.getArgument(0);
            Map<String, Object> merged = new LinkedHashMap<>();
            for (Settings.ScopeRef ref : refs) {
                merged.putAll(values.getOrDefault(scopeKey(ref), Map.of()));
            }
            return new Settings.ResolvedView(copy(merged), Map.of());
        });
        doAnswer(inv -> {
            Settings.Write write = inv.getArgument(0);
            String key = scopeKey(write.scope());
            Map<String, Object> current = new ConcurrentHashMap<>(values.getOrDefault(key, Map.of()));
            if (write.values() != null) current.putAll(write.values());
            if (write.clear() != null) write.clear().forEach(current::remove);
            values.put(key, current);
            return new Settings.ResolvedView(copy(current), Map.of());
        }).when(settings).write(any());
        doAnswer(inv -> null).when(settings).registerDefinitions(anyList());

        SettingsFactory factory = mock(SettingsFactory.class);
        when(factory.open("ai")).thenReturn(settings);
        WorkspaceRegistry workspaces = new WorkspaceRegistry(factory, defaultLocalRoot.toString(), "");
        workspaces.initialize();
        synchronized (STORES) {
            STORES.put(workspaces, values);
        }
        return workspaces;
    }

    private static String scopeKey(Settings.ScopeRef ref) {
        return ref.name() + ":" + (ref.id() == null ? "" : ref.id());
    }

    private static Map<String, Object> copy(Map<String, Object> source) {
        return source == null ? new LinkedHashMap<>() : new LinkedHashMap<>(source);
    }
}
