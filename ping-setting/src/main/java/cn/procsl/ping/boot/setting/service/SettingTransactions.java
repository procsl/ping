package cn.procsl.ping.boot.setting.service;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

final class SettingTransactions {

    private static final int MAX_ATTEMPTS = 3;

    private SettingTransactions() {
    }

    static void execute(TransactionTemplate transactions, Runnable action) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            action.run();
            return;
        }
        for (int attempt = 1; ; attempt++) {
            try {
                transactions.executeWithoutResult(status -> action.run());
                return;
            } catch (DataIntegrityViolationException | OptimisticLockingFailureException error) {
                if (attempt >= MAX_ATTEMPTS) {
                    throw error;
                }
            }
        }
    }
}
