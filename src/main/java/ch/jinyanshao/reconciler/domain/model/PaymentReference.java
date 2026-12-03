package ch.jinyanshao.reconciler.domain.model;

import ch.jinyanshao.reconciler.domain.exception.DomainValidationException;
import ch.jinyanshao.reconciler.domain.service.ReferenceChecksumValidator;
import java.util.Locale;

/**
 * Strongly typed Swiss payment reference (QRR 27-digit Mod10 recursive, or ISO 11649 SCOR).
 */
public sealed interface PaymentReference permits PaymentReference.QrReference, PaymentReference.CreditorReference {

    ReferenceType type();

    String normalizedValue();

    static PaymentReference parse(ReferenceType type, String rawReference) {
        if (type == null) {
            throw new DomainValidationException("Reference type is required (QRR or SCOR)");
        }
        return switch (type) {
            case QRR -> QrReference.of(rawReference);
            case SCOR -> CreditorReference.of(rawReference);
        };
    }

    record QrReference(String normalizedValue) implements PaymentReference {

        public QrReference {
            if (normalizedValue == null || normalizedValue.isBlank()) {
                throw new DomainValidationException("QRR reference must not be blank");
            }
            normalizedValue = normalizedValue.replaceAll("\\s+", "");
            if (!ReferenceChecksumValidator.isValidQrReference(normalizedValue)) {
                throw new DomainValidationException(
                        "Invalid Swiss QRR reference '%s'; expected 27 digits passing Modulo 10 recursive checksum"
                                .formatted(normalizedValue));
            }
        }

        public static QrReference of(String raw) {
            return new QrReference(raw);
        }

        @Override
        public ReferenceType type() {
            return ReferenceType.QRR;
        }
    }

    record CreditorReference(String normalizedValue) implements PaymentReference {

        public CreditorReference {
            if (normalizedValue == null || normalizedValue.isBlank()) {
                throw new DomainValidationException("SCOR creditor reference must not be blank");
            }
            normalizedValue = normalizedValue.replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
            if (!ReferenceChecksumValidator.isValidCreditorReference(normalizedValue)) {
                throw new DomainValidationException(
                        "Invalid ISO 11649 SCOR reference '%s'; expected RFxx... passing Mod-97 checksum"
                                .formatted(normalizedValue));
            }
        }

        public static CreditorReference of(String raw) {
            return new CreditorReference(raw);
        }

        @Override
        public ReferenceType type() {
            return ReferenceType.SCOR;
        }
    }
}
