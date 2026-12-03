package ch.jinyanshao.reconciler.domain;

import ch.jinyanshao.reconciler.domain.exception.DomainValidationException;
import ch.jinyanshao.reconciler.domain.exception.LedgerImbalanceException;
import ch.jinyanshao.reconciler.domain.model.AccountCode;
import ch.jinyanshao.reconciler.domain.model.Currency;
import ch.jinyanshao.reconciler.domain.model.EntrySide;
import ch.jinyanshao.reconciler.domain.model.JournalEntry;
import ch.jinyanshao.reconciler.domain.model.JournalEntryType;
import ch.jinyanshao.reconciler.domain.model.JournalLine;
import ch.jinyanshao.reconciler.domain.model.Money;
import ch.jinyanshao.reconciler.domain.model.PaymentReference;
import ch.jinyanshao.reconciler.domain.model.ReferenceType;
import ch.jinyanshao.reconciler.domain.model.StructuredAddress;
import ch.jinyanshao.reconciler.domain.model.SwissIban;
import ch.jinyanshao.reconciler.domain.service.ReferenceChecksumValidator;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SwissDomainPrimitivesTest {

    // Official SIX QR-IBAN sample (IID 31999)
    static final String VALID_QR_IBAN = "CH44 3199 9123 0008 8901 2";
    // Official SIX standard Swiss IBAN sample (IID 00762)
    static final String VALID_STANDARD_IBAN = "CH58 0079 1123 0008 8901 2";
    // Official SIX QRR sample (27 digits)
    static final String VALID_QRR = "21 00000 00003 13947 14300 09017";
    // Official ISO 11649 SCOR sample
    static final String VALID_SCOR = "RF18 5390 0754 7034";

    @Test
    @DisplayName("SwissIban validates Mod-97 checksum and distinguishes QR-IBAN (30000-31999) from standard IBAN")
    void swissIbanValidationAndQrIbanDetection() {
        SwissIban qrIban = SwissIban.of(VALID_QR_IBAN);
        assertThat(qrIban.isQrIban()).isTrue();
        assertThat(qrIban.institutionId()).isEqualTo(31999);
        assertThat(qrIban.value()).isEqualTo("CH4431999123000889012");
        assertThat(qrIban.formatted()).isEqualTo("CH44 3199 9123 0008 8901 2");

        SwissIban stdIban = SwissIban.of(VALID_STANDARD_IBAN);
        assertThat(stdIban.isQrIban()).isFalse();
        assertThat(stdIban.institutionId()).isEqualTo(791);

        assertThatThrownBy(() -> SwissIban.of("CH45 3199 9123 0008 8901 2"))
                .isInstanceOf(DomainValidationException.class)
                .hasMessageContaining("Mod-97");

        assertThatThrownBy(() -> SwissIban.of("DE89 3704 0044 0532 0130 00"))
                .isInstanceOf(DomainValidationException.class)
                .hasMessageContaining("CH/LI");
    }

    @Test
    @DisplayName("QRR Modulo 10 recursive and SCOR ISO 11649 checksums reject single-digit tampering")
    void paymentReferenceChecksumVerification() {
        PaymentReference qrr = PaymentReference.parse(ReferenceType.QRR, VALID_QRR);
        assertThat(qrr.type()).isEqualTo(ReferenceType.QRR);
        assertThat(qrr.normalizedValue()).isEqualTo("210000000003139471430009017");

        String generatedQrr = ReferenceChecksumValidator.generateQrReference("21000000000313947143000901");
        assertThat(generatedQrr).isEqualTo("210000000003139471430009017");

        // Tamper last check digit 7 -> 8
        assertThatThrownBy(() -> PaymentReference.QrReference.of("210000000003139471430009018"))
                .isInstanceOf(DomainValidationException.class);

        PaymentReference scor = PaymentReference.parse(ReferenceType.SCOR, VALID_SCOR);
        assertThat(scor.type()).isEqualTo(ReferenceType.SCOR);
        assertThat(scor.normalizedValue()).isEqualTo("RF18539007547034");

        String generatedScor = ReferenceChecksumValidator.generateCreditorReference("539007547034");
        assertThat(generatedScor).isEqualTo("RF18539007547034");

        // Tamper SCOR check digit RF18 -> RF19
        assertThatThrownBy(() -> PaymentReference.CreditorReference.of("RF19539007547034"))
                .isInstanceOf(DomainValidationException.class);
    }

    @Test
    @DisplayName("Money enforces currency safety and scale precision without floating-point arithmetic")
    void moneyInvariants() {
        Money a = Money.of("125.50", Currency.CHF);
        Money b = Money.of(new BigDecimal("74.50"), Currency.CHF);
        assertThat(a.add(b)).isEqualTo(Money.of("200.00", Currency.CHF));
        assertThat(a.subtract(b)).isEqualTo(Money.of("51.00", Currency.CHF));

        assertThatThrownBy(() -> a.add(Money.of("10.00", Currency.EUR)))
                .isInstanceOf(DomainValidationException.class)
                .hasMessageContaining("Currency mismatch");

        assertThatThrownBy(() -> Money.of("10.123", Currency.CHF))
                .isInstanceOf(DomainValidationException.class)
                .hasMessageContaining("precision");
    }

    @Test
    @DisplayName("StructuredAddress enforces SIX SPS 2025/2026 mandatory fields")
    void structuredAddressValidation() {
        StructuredAddress addr = new StructuredAddress(
                "Helvetia Cloud AG", "Bahnhofstrasse", "42", "8001", "Zürich", "ch");
        assertThat(addr.countryCode()).isEqualTo("CH");

        assertThatThrownBy(() -> new StructuredAddress(
                "Helvetia Cloud AG", "Bahnhofstrasse", " ", "8001", "Zürich", "CH"))
                .isInstanceOf(DomainValidationException.class)
                .hasMessageContaining("House number");
    }

    @Test
    @DisplayName("JournalEntry enforces balanced double-entry invariant and generates exact opposite reversal")
    void journalEntryBalanceAndReversal() {
        Instant now = Instant.parse("2026-12-02T10:00:00Z");
        JournalEntry balanced = JournalEntry.create(
                JournalEntryType.INVOICE_ISSUED,
                "INV-2026-0001",
                "Issue invoice",
                LocalDate.of(2026, 12, 2),
                Currency.CHF,
                now,
                List.of(
                        JournalLine.debit(AccountCode.ACCOUNTS_RECEIVABLE, Money.of("500.00", Currency.CHF), "AR"),
                        JournalLine.credit(AccountCode.OPERATING_REVENUE, Money.of("500.00", Currency.CHF), "Rev")
                )
        );
        assertThat(balanced.totalDebit()).isEqualTo(Money.of("500.00", Currency.CHF));
        assertThat(balanced.totalCredit()).isEqualTo(Money.of("500.00", Currency.CHF));

        JournalEntry reversal = balanced.createReversal(LocalDate.of(2026, 12, 3), "Invoice cancelled", now);
        assertThat(reversal.reversalOfEntryId()).isEqualTo(balanced.id());
        assertThat(reversal.entryType()).isEqualTo(JournalEntryType.REVERSAL);
        assertThat(reversal.lines()).anyMatch(l ->
                l.accountCode() == AccountCode.ACCOUNTS_RECEIVABLE && l.side() == EntrySide.CREDIT);
        assertThat(reversal.lines()).anyMatch(l ->
                l.accountCode() == AccountCode.OPERATING_REVENUE && l.side() == EntrySide.DEBIT);

        assertThatThrownBy(() -> JournalEntry.create(
                JournalEntryType.INVOICE_ISSUED,
                "INV-BAD",
                "Unbalanced",
                LocalDate.of(2026, 12, 2),
                Currency.CHF,
                now,
                List.of(
                        JournalLine.debit(AccountCode.ACCOUNTS_RECEIVABLE, Money.of("500.00", Currency.CHF), "AR"),
                        JournalLine.credit(AccountCode.OPERATING_REVENUE, Money.of("499.95", Currency.CHF), "Rev")
                )
        )).isInstanceOf(LedgerImbalanceException.class);
    }
}
