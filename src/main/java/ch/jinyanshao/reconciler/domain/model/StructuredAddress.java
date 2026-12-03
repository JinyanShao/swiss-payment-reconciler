package ch.jinyanshao.reconciler.domain.model;

import ch.jinyanshao.reconciler.domain.exception.DomainValidationException;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * SIX Swiss Payment Standards (SPS 2025/2026) mandatory structured postal address.
 * Unstructured / combined address lines are rejected.
 */
public record StructuredAddress(
        String name,
        String street,
        String houseNumber,
        String postalCode,
        String town,
        String countryCode
) {

    private static final Pattern ISO_COUNTRY_PATTERN = Pattern.compile("^[A-Z]{2}$");

    public StructuredAddress {
        name = requireBounded(name, "Address name", 70);
        street = requireBounded(street, "Street", 70);
        houseNumber = requireBounded(houseNumber, "House number", 16);
        postalCode = requireBounded(postalCode, "Postal code", 16);
        town = requireBounded(town, "Town", 35);
        if (countryCode == null || countryCode.isBlank()) {
            throw new DomainValidationException("Country code is required");
        }
        countryCode = countryCode.trim().toUpperCase(Locale.ROOT);
        if (!ISO_COUNTRY_PATTERN.matcher(countryCode).matches()) {
            throw new DomainValidationException(
                    "Invalid ISO 3166-1 alpha-2 country code: " + countryCode);
        }
    }

    private static String requireBounded(String value, String fieldName, int maxLength) {
        if (value == null || value.isBlank()) {
            throw new DomainValidationException(fieldName + " is required for SPS structured address");
        }
        String trimmed = value.trim();
        if (trimmed.length() > maxLength) {
            throw new DomainValidationException(
                    "%s exceeds SIX SPS maximum length of %d characters".formatted(fieldName, maxLength));
        }
        return trimmed;
    }
}
