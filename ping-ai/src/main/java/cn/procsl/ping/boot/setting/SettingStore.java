package cn.procsl.ping.boot.setting;

import java.util.List;
import java.util.Optional;

interface SettingStore {

    List<SettingScope> findScopes(String system);

    Optional<SettingScope> findScope(String system, String name);

    void saveScope(SettingScope scope);

    List<SettingDefinition> findDefinitions(String system);

    Optional<SettingDefinition> findDefinition(String system, String key);

    void saveDefinition(SettingDefinition definition);

    List<SettingValue> findValues(String system, String scopeName, String scopeId);

    List<SettingValue> findValuesByKey(String system, String key);

    void saveValue(SettingValue value);

    void deleteValue(SettingValue value);
}
