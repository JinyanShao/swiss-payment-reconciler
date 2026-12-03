package ch.jinyanshao.reconciler.adapter.out.qrbill;

import ch.jinyanshao.reconciler.domain.model.Currency;
import ch.jinyanshao.reconciler.domain.model.Invoice;
import ch.jinyanshao.reconciler.domain.model.Money;
import ch.jinyanshao.reconciler.domain.model.PaymentReference;
import ch.jinyanshao.reconciler.domain.model.QrBillFormat;
import ch.jinyanshao.reconciler.domain.model.QrBillLanguage;
import ch.jinyanshao.reconciler.domain.model.StructuredAddress;
import ch.jinyanshao.reconciler.domain.model.SwissIban;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static org.assertj.core.api.Assertions.assertThat;

class CodecreteQrBillAdapterTest {

    private final CodecreteQrBillAdapter adapter = new CodecreteQrBillAdapter();

    private static final StructuredAddress CREDITOR = new StructuredAddress(
            "Helvetia Precision AG", "Bahnhofstrasse", "12", "8001", "Zürich", "CH");
    private static final StructuredAddress DEBTOR = new StructuredAddress(
            "Romandie Biotech SA", "Rue du Rhône", "40", "1204", "Genève", "CH");

    @ParameterizedTest
    @EnumSource(QrBillLanguage.class)
    @DisplayName("Generates valid SIX QR-Bill PDF (>5 KB, %PDF-) in DE/FR/IT/EN for QR-IBAN + QRR")
    void generatesValidPdfInAllFourLanguages(QrBillLanguage language) {
        Invoice invoice = Invoice.issue(
                "INV-QR-001",
                SwissIban.of("CH44 3199 9123 0008 8901 2"),
                CREDITOR,
                DEBTOR,
                PaymentReference.QrReference.of("21 00000 00003 13947 14300 09017"),
                Money.of("1949.75", Currency.CHF),
                LocalDate.of(2026, 12, 1),
                LocalDate.of(2026, 12, 31),
                "Annual enterprise license",
                Instant.parse("2026-12-01T08:00:00Z")
        );

        byte[] pdf = adapter.generate(invoice, QrBillFormat.PDF, language);

        assertThat(pdf.length).isGreaterThan(5_000);
        String header = new String(pdf, 0, 5, StandardCharsets.US_ASCII);
        assertThat(header).isEqualTo("%PDF-");
    }

    @Test
    @DisplayName("Generates valid SIX QR-Bill SVG in EUR for standard IBAN + SCOR reference")
    void generatesValidSvgForEurScorInvoice() {
        Invoice invoice = Invoice.issue(
                "INV-SCOR-002",
                SwissIban.of("CH58 0079 1123 0008 8901 2"),
                CREDITOR,
                DEBTOR,
                PaymentReference.CreditorReference.of("RF18 5390 0754 7034"),
                Money.of("480.00", Currency.EUR),
                LocalDate.of(2026, 12, 1),
                LocalDate.of(2026, 12, 31),
                "SEPA EUR invoice",
                Instant.parse("2026-12-01T08:00:00Z")
        );

        byte[] svgBytes = adapter.generate(invoice, QrBillFormat.SVG, QrBillLanguage.FR);
        String svg = new String(svgBytes, StandardCharsets.UTF_8);

        assertThat(svg).contains("<svg");
        assertThat(svg).contains("EUR");
        assertThat(svg).contains("RF18 5390 0754 7034");
    }
}
