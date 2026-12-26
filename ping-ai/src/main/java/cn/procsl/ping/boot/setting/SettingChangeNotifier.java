package cn.procsl.ping.boot.setting;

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

    Runnable subscribe(String system, Settings.ChangeListener listener) {
        if (listener == null) {
            throw Settings.invalid("SETTING_INVALID_ARGUMENT", "变更监听器不能为空");
        }
        CopyOnWriteArrayList<Settings.ChangeListener> list =
            listeners.computeIfAbsent(system, key -> new CopyOnWriteArrayList<>());
        list.add(listener);
        return () -> {
            list.remove(listener);
            if (list.isEmpty()) {
                listeners.remove(system, list);
            }
        };
    }

    void notifyAfterCommit(String system, Settings.Change change) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    dispatch(system, change);
                }
            });
        } else {
            dispatch(system, change);
        }
    }

    private void dispatch(String system, Settings.Change change) {
        List<Settings.ChangeListener> current = listeners.get(system);
        if (current == null) {
            return;
        }
        for (Settings.ChangeListener listener : current) {
            try {
                listener.changed(change);
            } catch (RuntimeException error) {
                log.warn("设置变更监听器执行失败 system={} scope={}: {}",
                    system, change.scope(), error.getMessage());
            }
        }
    }
}
