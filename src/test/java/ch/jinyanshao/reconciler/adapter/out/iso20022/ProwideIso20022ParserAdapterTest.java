package ch.jinyanshao.reconciler.adapter.out.iso20022;

import ch.jinyanshao.reconciler.domain.exception.Iso20022ParsingException;
import ch.jinyanshao.reconciler.domain.model.CreditDebitIndicator;
import ch.jinyanshao.reconciler.domain.model.Currency;
import ch.jinyanshao.reconciler.domain.model.Iso20022MessageType;
import ch.jinyanshao.reconciler.domain.model.Money;
import ch.jinyanshao.reconciler.domain.model.ParsedBankMessage;
import ch.jinyanshao.reconciler.domain.model.ReferenceType;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ProwideIso20022ParserAdapterTest {

    private final ProwideIso20022ParserAdapter parser =
            new ProwideIso20022ParserAdapter(new XxeSafeXmlGuard(5 * 1024 * 1024));

    @Test
    @DisplayName("Parses camt.054.001.08 batch notification with both QRR and SCOR TxDtls")
    void parsesCamt054Batch() throws IOException {
        byte[] bytes = new ClassPathResource("fixtures/camt054_batch_v08.xml").getContentAsByteArray();

        ParsedBankMessage parsed = parser.parse(bytes);

        assertThat(parsed.messageType()).isEqualTo(Iso20022MessageType.CAMT_054_001_08);
        assertThat(parsed.messageId()).isEqualTo("MSG-CAMT054-20261202-001");
        assertThat(parsed.primaryAccountIban().value()).isEqualTo("CH4431999123000889012");
        assertThat(parsed.transactions()).hasSize(2);

        var first = parsed.transactions().get(0);
        assertThat(first.idempotencyKey()).isEqualTo("REF:CH-BANK-TX-20261202-0001");
        assertThat(first.amount()).isEqualTo(Money.of("1000.00", Currency.CHF));
        assertThat(first.referenceType()).isEqualTo(ReferenceType.QRR);
        assertThat(first.normalizedReference()).isEqualTo("210000000003139471430009017");
        assertThat(first.debtorName()).isEqualTo("Example GmbH");

        var second = parsed.transactions().get(1);
        assertThat(second.idempotencyKey()).isEqualTo("REF:CH-BANK-TX-20261202-0002");
        assertThat(second.amount()).isEqualTo(Money.of("400.00", Currency.CHF));
        assertThat(second.referenceType()).isEqualTo(ReferenceType.SCOR);
        assertThat(second.normalizedReference()).isEqualTo("RF18539007547034");
    }

    @Test
    @DisplayName("Parses camt.053.001.08 statement and produces identical idempotency key for overlapping camt.054 tx")
    void parsesCamt053AndMatchesIdempotencyKeyAcrossMessages() throws IOException {
        byte[] camt054 = new ClassPathResource("fixtures/camt054_batch_v08.xml").getContentAsByteArray();
        byte[] camt053 = new ClassPathResource("fixtures/camt053_eod_v08.xml").getContentAsByteArray();

        ParsedBankMessage msg54 = parser.parse(camt054);
        ParsedBankMessage msg53 = parser.parse(camt053);

        assertThat(msg53.messageType()).isEqualTo(Iso20022MessageType.CAMT_053_001_08);
        assertThat(msg53.transactions()).hasSize(2);
        // Same bank credit in camt.053 and camt.054 yields identical idempotency key
        assertThat(msg53.transactions().get(0).idempotencyKey())
                .isEqualTo(msg54.transactions().get(0).idempotencyKey());
        // Second entry is a DBIT bank charge with structured ISO 20022 BkTxCd
        assertThat(msg53.transactions().get(1).creditDebitIndicator()).isEqualTo(CreditDebitIndicator.DBIT);
        assertThat(msg53.transactions().get(1).amount()).isEqualTo(Money.of("12.50", Currency.CHF));
        assertThat(msg53.transactions().get(1).bankTxCode()).isEqualTo("ACMT/MDOP/CHRG");
    }

    @Test
    @DisplayName("Rejects deprecated legacy camt.054.001.04 namespace with clear SPS diagnostic")
    void rejectsLegacy2009Schema() {
        String legacyXml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <Document xmlns="urn:iso:std:iso:20022:tech:xsd:camt.054.001.04">
                    <BkToCstmrDbtCdtNtfctn/>
                </Document>
                """;
        assertThatThrownBy(() -> parser.parse(legacyXml.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(Iso20022ParsingException.class)
                .hasMessageContaining("deprecated")
                .hasMessageContaining("camt.054.001.08");
    }

    @Test
    @DisplayName("Blocks XXE external entity injection attack at pre-flight XML guard")
    void blocksXxeAttack() {
        String xxePayload = """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE foo [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>
                <Document xmlns="urn:iso:std:iso:20022:tech:xsd:camt.054.001.08">
                    <BkToCstmrDbtCdtNtfctn><GrpHdr><MsgId>&xxe;</MsgId></GrpHdr></BkToCstmrDbtCdtNtfctn>
                </Document>
                """;
        assertThatThrownBy(() -> parser.parse(xxePayload.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(Iso20022ParsingException.class)
                .hasMessageContaining("DOCTYPE");
    }

    @Test
    @DisplayName("Blocks Billion Laughs entity expansion DoS payload")
    void blocksBillionLaughsEntityExpansion() {
        String bomb = """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE lolz [
                  <!ENTITY lol "lol">
                  <!ENTITY lol2 "&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;">
                  <!ENTITY lol3 "&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;">
                ]>
                <Document xmlns="urn:iso:std:iso:20022:tech:xsd:camt.054.001.08">
                    <BkToCstmrDbtCdtNtfctn><GrpHdr><MsgId>&lol3;</MsgId></GrpHdr></BkToCstmrDbtCdtNtfctn>
                </Document>
                """;
        assertThatThrownBy(() -> parser.parse(bomb.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(Iso20022ParsingException.class);
    }

    @Test
    @DisplayName("Rejects oversized XML payload before parsing")
    void rejectsOversizedPayload() {
        ProwideIso20022ParserAdapter tinyLimitParser =
                new ProwideIso20022ParserAdapter(new XxeSafeXmlGuard(64));
        byte[] big = ("<Document xmlns=\"urn:iso:std:iso:20022:tech:xsd:camt.054.001.08\">"
                + "A".repeat(100) + "</Document>").getBytes(StandardCharsets.UTF_8);

        assertThatThrownBy(() -> tinyLimitParser.parse(big))
                .isInstanceOf(Iso20022ParsingException.class)
                .hasMessageContaining("exceeds maximum allowed limit");
    }

    @Test
    @DisplayName("Multi-statement camt.053 preserves per-account IBAN and skips non-BOOK (PDNG/INFO) entries")
    void preservesPerAccountIbanAndFiltersNonBookedEntries() {
        String xml = """
                <?xml version="1.0" encoding="ISO-8859-1"?>
                <Document xmlns="urn:iso:std:iso:20022:tech:xsd:camt.053.001.08">
                  <BkToCstmrStmt>
                    <GrpHdr><MsgId>MULTI-ACCT-01</MsgId><CreDtTm>2026-12-02T22:00:00+01:00</CreDtTm></GrpHdr>
                    <Stmt>
                      <Id>STMT-CHF</Id>
                      <Acct><Id><IBAN>CH4431999123000889012</IBAN></Id><Ccy>CHF</Ccy></Acct>
                      <Ntry>
                        <Amt Ccy="CHF">100.00</Amt><CdtDbtInd>CRDT</CdtDbtInd>
                        <Sts><Cd>BOOK</Cd></Sts>
                        <BookgDt><Dt>2026-12-02</Dt></BookgDt><ValDt><Dt>2026-12-02</Dt></ValDt>
                        <AcctSvcrRef>SUMMARY-BATCH-REF</AcctSvcrRef>
                        <NtryDtls>
                          <TxDtls>
                            <Amt Ccy="CHF">40.00</Amt><CdtDbtInd>CRDT</CdtDbtInd>
                            <RltdPties><Dbtr><Pty><Nm>Muster-Übung AG</Nm></Pty></Dbtr></RltdPties>
                          </TxDtls>
                          <TxDtls>
                            <Amt Ccy="CHF">60.00</Amt><CdtDbtInd>CRDT</CdtDbtInd>
                            <RltdPties><Dbtr><Pty><Nm>Exemple-Élan SA</Nm></Pty></Dbtr></RltdPties>
                          </TxDtls>
                        </NtryDtls>
                      </Ntry>
                      <Ntry>
                        <Amt Ccy="CHF">999.00</Amt><CdtDbtInd>CRDT</CdtDbtInd>
                        <Sts><Cd>PDNG</Cd></Sts>
                        <BookgDt><Dt>2026-12-02</Dt></BookgDt><ValDt><Dt>2026-12-02</Dt></ValDt>
                      </Ntry>
                    </Stmt>
                    <Stmt>
                      <Id>STMT-EUR</Id>
                      <Acct><Id><IBAN>CH5800791123000889012</IBAN></Id><Ccy>EUR</Ccy></Acct>
                      <Ntry>
                        <Amt Ccy="EUR">250.00</Amt><CdtDbtInd>CRDT</CdtDbtInd>
                        <Sts><Cd>BOOK</Cd></Sts>
                        <BookgDt><Dt>2026-12-02</Dt></BookgDt><ValDt><Dt>2026-12-02</Dt></ValDt>
                        <AcctSvcrRef>EUR-TX-001</AcctSvcrRef>
                      </Ntry>
                    </Stmt>
                  </BkToCstmrStmt>
                </Document>
                """;

        ParsedBankMessage parsed = parser.parse(xml.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));

        // 2 CHF batch tx + 1 EUR tx; PDNG entry must be ignored
        assertThat(parsed.transactions()).hasSize(3);
        var tx1 = parsed.transactions().get(0);
        var tx2 = parsed.transactions().get(1);
        var tx3 = parsed.transactions().get(2);

        assertThat(tx1.accountIban().value()).isEqualTo("CH4431999123000889012");
        assertThat(tx2.accountIban().value()).isEqualTo("CH4431999123000889012");
        assertThat(tx3.accountIban().value()).isEqualTo("CH5800791123000889012");

        // Batch tx without tx-level AcctSvcrRef must NEVER collide on SUMMARY-BATCH-REF
        assertThat(tx1.idempotencyKey()).startsWith("HASH:");
        assertThat(tx2.idempotencyKey()).startsWith("HASH:");
        assertThat(tx1.idempotencyKey()).isNotEqualTo(tx2.idempotencyKey());

        // ISO-8859-1 umlauts & accents preserved cleanly
        assertThat(tx1.debtorName()).isEqualTo("Muster-Übung AG");
        assertThat(tx2.debtorName()).isEqualTo("Exemple-Élan SA");
    }

    @Test
    @DisplayName("Rejects non-positive transaction amount in ISO 20022 XML")
    void rejectsZeroAmountTransaction() {
        String xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <Document xmlns="urn:iso:std:iso:20022:tech:xsd:camt.054.001.08">
                  <BkToCstmrDbtCdtNtfctn>
                    <GrpHdr><MsgId>ZERO-AMT</MsgId><CreDtTm>2026-12-02T10:00:00+01:00</CreDtTm></GrpHdr>
                    <Ntfctn>
                      <Id>N1</Id>
                      <Acct><Id><IBAN>CH4431999123000889012</IBAN></Id></Acct>
                      <Ntry>
                        <Amt Ccy="CHF">0.00</Amt><CdtDbtInd>CRDT</CdtDbtInd>
                        <Sts><Cd>BOOK</Cd></Sts>
                        <BookgDt><Dt>2026-12-02</Dt></BookgDt><ValDt><Dt>2026-12-02</Dt></ValDt>
                      </Ntry>
                    </Ntfctn>
                  </BkToCstmrDbtCdtNtfctn>
                </Document>
                """;

        assertThatThrownBy(() -> parser.parse(xml.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(Iso20022ParsingException.class)
                .hasMessageContaining("strictly positive");
    }

    @Test
    @DisplayName("Valid single-transaction TxDtls without individual Amt falls back to Ntry Amt")
    void allowsSingleTransactionFallbackToEntryAmount() {
        String xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <Document xmlns="urn:iso:std:iso:20022:tech:xsd:camt.054.001.08">
                  <BkToCstmrDbtCdtNtfctn>
                    <GrpHdr><MsgId>SINGLE-FALLBACK</MsgId><CreDtTm>2026-12-02T10:00:00+01:00</CreDtTm></GrpHdr>
                    <Ntfctn>
                      <Id>N1</Id>
                      <Acct><Id><IBAN>CH4431999123000889012</IBAN></Id></Acct>
                      <Ntry>
                        <Amt Ccy="CHF">350.00</Amt><CdtDbtInd>CRDT</CdtDbtInd>
                        <Sts><Cd>BOOK</Cd></Sts>
                        <BookgDt><Dt>2026-12-02</Dt></BookgDt><ValDt><Dt>2026-12-02</Dt></ValDt>
                        <NtryDtls>
                          <TxDtls>
                            <Refs><AcctSvcrRef>TX-SINGLE-01</AcctSvcrRef></Refs>
                            <RmtInf><Strd><CdtrRefInf>
                              <Tp><CdOrPrtry><Prtry>QRR</Prtry></CdOrPrtry></Tp>
                              <Ref>210000000003139471430009017</Ref>
                            </CdtrRefInf></Strd></RmtInf>
                          </TxDtls>
                        </NtryDtls>
                      </Ntry>
                    </Ntfctn>
                  </BkToCstmrDbtCdtNtfctn>
                </Document>
                """;

        ParsedBankMessage parsed = parser.parse(xml.getBytes(StandardCharsets.UTF_8));
        assertThat(parsed.transactions()).hasSize(1);
        assertThat(parsed.transactions().getFirst().amount()).isEqualTo(Money.of("350.00", Currency.CHF));
        assertThat(parsed.transactions().getFirst().idempotencyKey()).isEqualTo("REF:TX-SINGLE-01");
    }

    @Test
    @DisplayName("Rejects multi-transaction batch entry when one TxDtls omits Amt (refuses entry total fallback)")
    void rejectsBatchEntryWithSingleMissingTransactionAmount() {
        String xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <Document xmlns="urn:iso:std:iso:20022:tech:xsd:camt.054.001.08">
                  <BkToCstmrDbtCdtNtfctn>
                    <GrpHdr><MsgId>BATCH-MISSING-ONE</MsgId><CreDtTm>2026-12-02T10:00:00+01:00</CreDtTm></GrpHdr>
                    <Ntfctn>
                      <Id>N1</Id>
                      <Acct><Id><IBAN>CH4431999123000889012</IBAN></Id></Acct>
                      <Ntry>
                        <Amt Ccy="CHF">1000.00</Amt><CdtDbtInd>CRDT</CdtDbtInd>
                        <Sts><Cd>BOOK</Cd></Sts>
                        <BookgDt><Dt>2026-12-02</Dt></BookgDt><ValDt><Dt>2026-12-02</Dt></ValDt>
                        <NtryDtls>
                          <TxDtls>
                            <Refs><AcctSvcrRef>TX-1</AcctSvcrRef></Refs>
                            <Amt Ccy="CHF">600.00</Amt>
                          </TxDtls>
                          <TxDtls>
                            <Refs><AcctSvcrRef>TX-2</AcctSvcrRef></Refs>
                          </TxDtls>
                        </NtryDtls>
                      </Ntry>
                    </Ntfctn>
                  </BkToCstmrDbtCdtNtfctn>
                </Document>
                """;

        assertThatThrownBy(() -> parser.parse(xml.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(Iso20022ParsingException.class)
                .hasMessageContaining("missing mandatory <TxDtls>/<Amt>")
                .hasMessageContaining("#2");
    }

    @Test
    @DisplayName("Rejects multi-transaction batch entry when multiple TxDtls omit Amt")
    void rejectsBatchEntryWithMultipleMissingTransactionAmounts() {
        String xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <Document xmlns="urn:iso:std:iso:20022:tech:xsd:camt.054.001.08">
                  <BkToCstmrDbtCdtNtfctn>
                    <GrpHdr><MsgId>BATCH-MISSING-MULTI</MsgId><CreDtTm>2026-12-02T10:00:00+01:00</CreDtTm></GrpHdr>
                    <Ntfctn>
                      <Id>N1</Id>
                      <Acct><Id><IBAN>CH4431999123000889012</IBAN></Id></Acct>
                      <Ntry>
                        <Amt Ccy="CHF">900.00</Amt><CdtDbtInd>CRDT</CdtDbtInd>
                        <Sts><Cd>BOOK</Cd></Sts>
                        <BookgDt><Dt>2026-12-02</Dt></BookgDt><ValDt><Dt>2026-12-02</Dt></ValDt>
                        <NtryDtls>
                          <TxDtls><Refs><AcctSvcrRef>TX-1</AcctSvcrRef></Refs></TxDtls>
                          <TxDtls><Refs><AcctSvcrRef>TX-2</AcctSvcrRef></Refs><Amt Ccy="CHF">300.00</Amt></TxDtls>
                          <TxDtls><Refs><AcctSvcrRef>TX-3</AcctSvcrRef></Refs></TxDtls>
                        </NtryDtls>
                      </Ntry>
                    </Ntfctn>
                  </BkToCstmrDbtCdtNtfctn>
                </Document>
                """;

        assertThatThrownBy(() -> parser.parse(xml.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(Iso20022ParsingException.class)
                .hasMessageContaining("#1, #3");
    }

    @Test
    @DisplayName("Rejects batch and single-tx entries whose Ntry Amt is inconsistent with TxDtls amounts")
    void rejectsInconsistentEntryAndTransactionAmounts() {
        String inconsistentBatch = """
                <?xml version="1.0" encoding="UTF-8"?>
                <Document xmlns="urn:iso:std:iso:20022:tech:xsd:camt.054.001.08">
                  <BkToCstmrDbtCdtNtfctn>
                    <GrpHdr><MsgId>BATCH-SUM-MISMATCH</MsgId><CreDtTm>2026-12-02T10:00:00+01:00</CreDtTm></GrpHdr>
                    <Ntfctn>
                      <Id>N1</Id>
                      <Acct><Id><IBAN>CH4431999123000889012</IBAN></Id></Acct>
                      <Ntry>
                        <Amt Ccy="CHF">1500.00</Amt><CdtDbtInd>CRDT</CdtDbtInd>
                        <Sts><Cd>BOOK</Cd></Sts>
                        <BookgDt><Dt>2026-12-02</Dt></BookgDt><ValDt><Dt>2026-12-02</Dt></ValDt>
                        <NtryDtls>
                          <TxDtls><Refs><AcctSvcrRef>TX-1</AcctSvcrRef></Refs><Amt Ccy="CHF">600.00</Amt></TxDtls>
                          <TxDtls><Refs><AcctSvcrRef>TX-2</AcctSvcrRef></Refs><Amt Ccy="CHF">400.00</Amt></TxDtls>
                        </NtryDtls>
                      </Ntry>
                    </Ntfctn>
                  </BkToCstmrDbtCdtNtfctn>
                </Document>
                """;

        assertThatThrownBy(() -> parser.parse(inconsistentBatch.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(Iso20022ParsingException.class)
                .hasMessageContaining("inconsistent");

        String inconsistentSingle = """
                <?xml version="1.0" encoding="UTF-8"?>
                <Document xmlns="urn:iso:std:iso:20022:tech:xsd:camt.053.001.08">
                  <BkToCstmrStmt>
                    <GrpHdr><MsgId>SINGLE-MISMATCH</MsgId><CreDtTm>2026-12-02T22:00:00+01:00</CreDtTm></GrpHdr>
                    <Stmt>
                      <Id>S1</Id>
                      <Acct><Id><IBAN>CH4431999123000889012</IBAN></Id></Acct>
                      <Ntry>
                        <Amt Ccy="CHF">500.00</Amt><CdtDbtInd>CRDT</CdtDbtInd>
                        <Sts><Cd>BOOK</Cd></Sts>
                        <BookgDt><Dt>2026-12-02</Dt></BookgDt><ValDt><Dt>2026-12-02</Dt></ValDt>
                        <NtryDtls>
                          <TxDtls><Refs><AcctSvcrRef>TX-SINGLE</AcctSvcrRef></Refs><Amt Ccy="CHF">450.00</Amt></TxDtls>
                        </NtryDtls>
                      </Ntry>
                    </Stmt>
                  </BkToCstmrStmt>
                </Document>
                """;

        assertThatThrownBy(() -> parser.parse(inconsistentSingle.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(Iso20022ParsingException.class)
                .hasMessageContaining("inconsistent");
    }

    @Test
    @DisplayName("Skips raw sum check when entry carries charges (gross vs net) or FX currency differences")
    void allowsGrossNetDifferenceWhenChargesOrDifferentCurrenciesPresent() {
        String xmlWithCharges = """
                <?xml version="1.0" encoding="UTF-8"?>
                <Document xmlns="urn:iso:std:iso:20022:tech:xsd:camt.053.001.08">
                  <BkToCstmrStmt>
                    <GrpHdr><MsgId>CHARGES-NET</MsgId><CreDtTm>2026-12-02T22:00:00+01:00</CreDtTm></GrpHdr>
                    <Stmt>
                      <Id>S1</Id>
                      <Acct><Id><IBAN>CH4431999123000889012</IBAN></Id></Acct>
                      <Ntry>
                        <Amt Ccy="CHF">995.00</Amt><CdtDbtInd>CRDT</CdtDbtInd>
                        <Sts><Cd>BOOK</Cd></Sts>
                        <BookgDt><Dt>2026-12-02</Dt></BookgDt><ValDt><Dt>2026-12-02</Dt></ValDt>
                        <Chrgs><TtlChrgsAndTaxAmt Ccy="CHF">5.00</TtlChrgsAndTaxAmt></Chrgs>
                        <NtryDtls>
                          <TxDtls><Refs><AcctSvcrRef>TX-GROSS-1</AcctSvcrRef></Refs><Amt Ccy="CHF">600.00</Amt></TxDtls>
                          <TxDtls><Refs><AcctSvcrRef>TX-GROSS-2</AcctSvcrRef></Refs><Amt Ccy="CHF">400.00</Amt></TxDtls>
                        </NtryDtls>
                      </Ntry>
                    </Stmt>
                  </BkToCstmrStmt>
                </Document>
                """;

        ParsedBankMessage parsed = parser.parse(xmlWithCharges.getBytes(StandardCharsets.UTF_8));
        assertThat(parsed.transactions()).hasSize(2);
        assertThat(parsed.transactions().get(0).amount()).isEqualTo(Money.of("600.00", Currency.CHF));
        assertThat(parsed.transactions().get(1).amount()).isEqualTo(Money.of("400.00", Currency.CHF));
    }
}
