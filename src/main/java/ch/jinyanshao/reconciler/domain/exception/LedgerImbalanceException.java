package ch.jinyanshao.reconciler.domain.exception;

public class LedgerImbalanceException extends RuntimeException {

    public LedgerImbalanceException(String message) {
        super(message);
    }
}
