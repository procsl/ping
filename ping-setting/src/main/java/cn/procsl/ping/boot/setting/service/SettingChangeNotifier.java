package cn.procsl.ping.boot.setting.service;

import cn.procsl.ping.boot.setting.domain.SettingException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

@Component
class SettingChangeNotifier {

    private static final Logger log = LoggerFactory.getLogger(SettingChangeNotifier.class);

    private final ConcurrentHashMap<String, CopyOnWriteArrayList<Settings.ChangeListener>> listeners =
        new ConcurrentHashMap<>();

    Runnable subscribe(String namespace, Settings.ChangeListener listener) {
        if (listener == null) {
            throw new SettingException("SETTING_INVALID_ARGUMENT", "变更监听器不能为空");
        }
        listeners.compute(namespace, (key, current) -> {
            CopyOnWriteArrayList<Settings.ChangeListener> target =
                current == null ? new CopyOnWriteArrayList<>() : current;
            target.add(listener);
            return target;
        });
        return () -> listeners.computeIfPresent(namespace, (key, current) -> {
            current.remove(listener);
            return current.isEmpty() ? null : current;
        });
    }

    void notifyAfterCommit(String namespace, Settings.Change change) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    dispatch(namespace, change);
                }
            });
        } else {
            dispatch(namespace, change);
        }
    }

    private void dispatch(String namespace, Settings.Change change) {
        List<Settings.ChangeListener> current = listeners.get(namespace);
        if (current == null) {
            return;
        }
        for (Settings.ChangeListener listener : current) {
            try {
                listener.changed(change);
            } catch (RuntimeException error) {
                log.warn("设置变更监听器执行失败 namespace={} scope={}: {}",
                    namespace, change.scope(), error.getMessage());
            }
        }
    }
}
