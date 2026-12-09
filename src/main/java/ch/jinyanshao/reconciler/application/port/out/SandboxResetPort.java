package ch.jinyanshao.reconciler.application.port.out;

/**
 * Port for resetting transactional sandbox tables without altering immutable reference accounts.
 */
public interface SandboxResetPort {

    void resetTransactionalData();
}
