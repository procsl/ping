package cn.procsl.ping.boot.setting;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

@Repository
class JpaSettingStore implements SettingStore {

    @PersistenceContext
    private EntityManager entityManager;

    @Override
    @Transactional(readOnly = true)
    public List<SettingScope> findScopes(String system) {
        return entityManager.createQuery(
                "select s from SettingScope s where s.system = :system "
                    + "order by s.sortOrder asc, s.name asc",
                SettingScope.class)
            .setParameter("system", system)
            .getResultList();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<SettingScope> findScope(String system, String name) {
        List<SettingScope> result = entityManager.createQuery(
                "select s from SettingScope s where s.system = :system and s.name = :name",
                SettingScope.class)
            .setParameter("system", system)
            .setParameter("name", name)
            .setMaxResults(1)
            .getResultList();
        return result.stream().findFirst();
    }

    @Override
    @Transactional
    public void saveScope(SettingScope scope) {
        save(scope);
    }

    @Override
    @Transactional(readOnly = true)
    public List<SettingDefinition> findDefinitions(String system) {
        return entityManager.createQuery(
                "select d from SettingDefinition d where d.system = :system "
                    + "order by d.settingKey asc",
                SettingDefinition.class)
            .setParameter("system", system)
            .getResultList();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<SettingDefinition> findDefinition(String system, String key) {
        List<SettingDefinition> result = entityManager.createQuery(
                "select d from SettingDefinition d "
                    + "where d.system = :system and d.settingKey = :key",
                SettingDefinition.class)
            .setParameter("system", system)
            .setParameter("key", key)
            .setMaxResults(1)
            .getResultList();
        return result.stream().findFirst();
    }

    @Override
    @Transactional
    public void saveDefinition(SettingDefinition definition) {
        save(definition);
    }

    @Override
    @Transactional(readOnly = true)
    public List<SettingValue> findValues(String system, String scopeName, String scopeId) {
        return entityManager.createQuery(
                "select v from SettingValue v where v.system = :system "
                    + "and v.scopeName = :scopeName and v.scopeId = :scopeId "
                    + "order by v.settingKey asc",
                SettingValue.class)
            .setParameter("system", system)
            .setParameter("scopeName", scopeName)
            .setParameter("scopeId", scopeId)
            .getResultList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<SettingValue> findValuesByKey(String system, String key) {
        return entityManager.createQuery(
                "select v from SettingValue v where v.system = :system and v.settingKey = :key",
                SettingValue.class)
            .setParameter("system", system)
            .setParameter("key", key)
            .getResultList();
    }

    @Override
    @Transactional
    public void saveValue(SettingValue value) {
        save(value);
    }

    @Override
    @Transactional
    public void deleteValue(SettingValue value) {
        entityManager.remove(entityManager.contains(value) ? value : entityManager.merge(value));
    }

    private void save(Object entity) {
        if (entityManager.contains(entity)) {
            return;
        }
        entityManager.merge(entity);
    }
}
