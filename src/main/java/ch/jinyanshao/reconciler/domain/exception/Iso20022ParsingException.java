package ch.jinyanshao.reconciler.domain.exception;

public class Iso20022ParsingException extends RuntimeException {

    public Iso20022ParsingException(String message) {
        super(message);
    }

    public Iso20022ParsingException(String message, Throwable cause) {
        super(message, cause);
    }
}
