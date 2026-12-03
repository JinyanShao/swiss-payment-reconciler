package ch.jinyanshao.reconciler.domain.model;

import ch.jinyanshao.reconciler.domain.exception.DomainValidationException;
import java.math.BigInteger;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Validated Swiss / Liechtenstein IBAN (CH / LI, 21 characters) with ISO 13616 Mod-97
 * verification and SIX QR-IBAN (IID 30000-31999) detection.
 */
public final class SwissIban {

    private static final Pattern SWISS_IBAN_PATTERN = Pattern.compile("^(CH|LI)\\d{2}\\d{5}[A-Z0-9]{12}$");
    private static final BigInteger NINETY_SEVEN = BigInteger.valueOf(97);
    private static final int QR_IID_MIN = 30_000;
    private static final int QR_IID_MAX = 31_999;

    private final String normalized;
    private final int institutionId;

    private SwissIban(String normalized, int institutionId) {
        this.normalized = normalized;
        this.institutionId = institutionId;
    }

    public static SwissIban of(String rawIban) {
        if (rawIban == null || rawIban.isBlank()) {
            throw new DomainValidationException("IBAN must not be blank");
        }
        String normalized = rawIban.replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
        if (!SWISS_IBAN_PATTERN.matcher(normalized).matches()) {
            throw new DomainValidationException(
                    "Invalid Swiss/Liechtenstein IBAN format '%s'; expected 21-character CH/LI IBAN"
                            .formatted(rawIban));
        }
        int checkDigits = Integer.parseInt(normalized.substring(2, 4));
        if (checkDigits < 2 || checkDigits > 98) {
            throw new DomainValidationException(
                    "IBAN check digits must be between 02 and 98 per ISO 13616: " + rawIban);
        }
        if (!passesMod97(normalized)) {
            throw new DomainValidationException("IBAN failed ISO 13616 Mod-97 checksum: " + rawIban);
        }
        int iid = Integer.parseInt(normalized.substring(4, 9));
        return new SwissIban(normalized, iid);
    }

    public String value() {
        return normalized;
    }

    public int institutionId() {
        return institutionId;
    }

    /**
     * SIX Swiss Payment Standards allocate institution identifiers 30000..31999 exclusively to QR-IBANs.
     */
    public boolean isQrIban() {
        return institutionId >= QR_IID_MIN && institutionId <= QR_IID_MAX;
    }

    public String formatted() {
        StringBuilder sb = new StringBuilder(26);
        for (int i = 0; i < normalized.length(); i++) {
            if (i > 0 && i % 4 == 0) {
                sb.append(' ');
            }
            sb.append(normalized.charAt(i));
        }
        return sb.toString();
    }

    private static boolean passesMod97(String iban) {
        String rearranged = iban.substring(4) + iban.substring(0, 4);
        StringBuilder numeric = new StringBuilder(rearranged.length() * 2);
        for (int i = 0; i < rearranged.length(); i++) {
            char ch = rearranged.charAt(i);
            if (ch >= '0' && ch <= '9') {
                numeric.append(ch);
            } else {
                numeric.append(ch - 'A' + 10);
            }
        }
        return new BigInteger(numeric.toString()).mod(NINETY_SEVEN).intValue() == 1;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof SwissIban other)) {
            return false;
        }
        return normalized.equals(other.normalized);
    }

    @Override
    public int hashCode() {
        return Objects.hash(normalized);
    }

    @Override
    public String toString() {
        return normalized;
    }
}
