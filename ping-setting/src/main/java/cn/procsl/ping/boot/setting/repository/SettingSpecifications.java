package cn.procsl.ping.boot.setting.repository;

import cn.procsl.ping.boot.setting.domain.SettingDefinition;
import cn.procsl.ping.boot.setting.domain.SettingScope;
import cn.procsl.ping.boot.setting.domain.SettingValue;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.jpa.domain.Specification;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public final class SettingSpecifications {

    private SettingSpecifications() {
    }

    public static Specification<SettingScope> scopes(String namespace) {
        return (root, query, builder) -> builder.equal(root.get("namespace"), namespace);
    }

    public static Specification<SettingScope> scope(String namespace, String name) {
        return (root, query, builder) -> builder.and(
            builder.equal(root.get("namespace"), namespace),
            builder.equal(root.get("name"), name));
    }

    public static Specification<SettingDefinition> definitions(String namespace) {
        return (root, query, builder) -> builder.equal(root.get("namespace"), namespace);
    }

    public static Specification<SettingDefinition> definition(String namespace, String key) {
        return (root, query, builder) -> builder.and(
            builder.equal(root.get("namespace"), namespace),
            builder.equal(root.get("settingKey"), key));
    }

    public static Specification<SettingValue> values(String namespace, String scopeName, String scopeId) {
        return (root, query, builder) -> builder.and(
            builder.equal(root.get("namespace"), namespace),
            builder.equal(root.get("scopeName"), scopeName),
            builder.equal(root.get("scopeId"), scopeId));
    }

    public static Specification<SettingValue> valuesByKey(String namespace, String key) {
        return (root, query, builder) -> builder.and(
            builder.equal(root.get("namespace"), namespace),
            builder.equal(root.get("settingKey"), key));
    }

    public static Specification<SettingValue> valuesInScopes(String namespace, Map<String, String> scopeIds) {
        return (root, query, builder) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(builder.equal(root.get("namespace"), namespace));
            List<Predicate> scopePredicates = new ArrayList<>();
            for (Map.Entry<String, String> entry : scopeIds.entrySet()) {
                scopePredicates.add(builder.and(
                    builder.equal(root.get("scopeName"), entry.getKey()),
                    builder.equal(root.get("scopeId"), entry.getValue())));
            }
            if (!scopePredicates.isEmpty()) {
                predicates.add(builder.or(scopePredicates.toArray(Predicate[]::new)));
            }
            return builder.and(predicates.toArray(Predicate[]::new));
        };
    }
}
