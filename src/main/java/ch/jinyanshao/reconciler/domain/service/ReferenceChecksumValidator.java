package ch.jinyanshao.reconciler.domain.service;

import ch.jinyanshao.reconciler.domain.exception.DomainValidationException;
import java.math.BigInteger;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Pure domain checksum utilities for Swiss QRR (SIX Modulo 10 recursive)
 * and ISO 11649 Creditor Reference SCOR (Mod 97-10).
 */
public final class ReferenceChecksumValidator {

    private static final int[] MOD10_TABLE = {0, 9, 4, 6, 8, 2, 7, 1, 3, 5};
    private static final Pattern QRR_26_DIGITS = Pattern.compile("^\\d{26}$");
    private static final Pattern QRR_27_DIGITS = Pattern.compile("^\\d{27}$");
    private static final Pattern SCOR_BODY = Pattern.compile("^[A-Z0-9]{1,21}$");
    private static final Pattern SCOR_FULL = Pattern.compile("^RF\\d{2}[A-Z0-9]{1,21}$");
    private static final BigInteger NINETY_SEVEN = BigInteger.valueOf(97);

    private ReferenceChecksumValidator() {
    }

    public static int computeMod10RecursiveCheckDigit(String digits) {
        if (digits == null || !digits.matches("^\\d+$")) {
            throw new DomainValidationException("Modulo 10 recursive input must contain digits only");
        }
        int carry = 0;
        for (int i = 0; i < digits.length(); i++) {
            int digit = digits.charAt(i) - '0';
            carry = MOD10_TABLE[(carry + digit) % 10];
        }
        return (10 - carry) % 10;
    }

    public static String generateQrReference(String twentySixDigits) {
        String normalized = normalizeDigits(twentySixDigits);
        if (!QRR_26_DIGITS.matcher(normalized).matches()) {
            throw new DomainValidationException("QRR base payload must be exactly 26 digits");
        }
        int checkDigit = computeMod10RecursiveCheckDigit(normalized);
        return normalized + checkDigit;
    }

    public static boolean isValidQrReference(String rawReference) {
        if (rawReference == null || rawReference.isBlank()) {
            return false;
        }
        String normalized = rawReference.replaceAll("\\s+", "");
        if (!QRR_27_DIGITS.matcher(normalized).matches()) {
            return false;
        }
        int expectedCheckDigit = computeMod10RecursiveCheckDigit(normalized.substring(0, 26));
        int actualCheckDigit = normalized.charAt(26) - '0';
        return expectedCheckDigit == actualCheckDigit;
    }

    public static String generateCreditorReference(String rawBody) {
        if (rawBody == null || rawBody.isBlank()) {
            throw new DomainValidationException("SCOR reference body must not be blank");
        }
        String normalizedBody = rawBody.replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
        if (!SCOR_BODY.matcher(normalizedBody).matches()) {
            throw new DomainValidationException(
                    "SCOR reference body must be 1..21 alphanumeric characters");
        }
        String rearranged = normalizedBody + "RF00";
        int remainder = toMod97Integer(rearranged).mod(NINETY_SEVEN).intValue();
        int checkDigits = 98 - remainder;
        return "RF%02d%s".formatted(checkDigits, normalizedBody);
    }

    public static boolean isValidCreditorReference(String rawReference) {
        if (rawReference == null || rawReference.isBlank()) {
            return false;
        }
        String normalized = rawReference.replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
        if (!SCOR_FULL.matcher(normalized).matches()) {
            return false;
        }
        int checkDigits = Integer.parseInt(normalized.substring(2, 4));
        if (checkDigits < 2 || checkDigits > 98) {
            return false;
        }
        String rearranged = normalized.substring(4) + normalized.substring(0, 4);
        return toMod97Integer(rearranged).mod(NINETY_SEVEN).intValue() == 1;
    }

    private static String normalizeDigits(String input) {
        if (input == null) {
            throw new DomainValidationException("QRR input must not be null");
        }
        return input.replaceAll("\\s+", "");
    }

    private static BigInteger toMod97Integer(String alphanumeric) {
        StringBuilder numeric = new StringBuilder(alphanumeric.length() * 2);
        for (int i = 0; i < alphanumeric.length(); i++) {
            char ch = alphanumeric.charAt(i);
            if (ch >= '0' && ch <= '9') {
                numeric.append(ch);
            } else if (ch >= 'A' && ch <= 'Z') {
                numeric.append(ch - 'A' + 10);
            } else {
                throw new DomainValidationException("Unexpected character in ISO 11649 reference: " + ch);
            }
        }
        return new BigInteger(numeric.toString());
    }
}
