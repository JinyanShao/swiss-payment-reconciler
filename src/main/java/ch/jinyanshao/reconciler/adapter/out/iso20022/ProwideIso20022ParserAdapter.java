package ch.jinyanshao.reconciler.adapter.out.iso20022;

import ch.jinyanshao.reconciler.application.port.out.Iso20022ParserPort;
import ch.jinyanshao.reconciler.domain.exception.Iso20022ParsingException;
import ch.jinyanshao.reconciler.domain.model.CreditDebitIndicator;
import ch.jinyanshao.reconciler.domain.model.Currency;
import ch.jinyanshao.reconciler.domain.model.Iso20022MessageType;
import ch.jinyanshao.reconciler.domain.model.Money;
import ch.jinyanshao.reconciler.domain.model.ParsedBankMessage;
import ch.jinyanshao.reconciler.domain.model.ParsedBankMessage.ParsedTransaction;
import ch.jinyanshao.reconciler.domain.model.ReferenceType;
import ch.jinyanshao.reconciler.domain.model.SwissIban;
import com.prowidesoftware.swift.model.mx.MxCamt05300108;
import com.prowidesoftware.swift.model.mx.MxCamt05400108;
import com.prowidesoftware.swift.model.mx.dic.AccountNotification17;
import com.prowidesoftware.swift.model.mx.dic.AccountStatement9;
import com.prowidesoftware.swift.model.mx.dic.ActiveOrHistoricCurrencyAndAmount;
import com.prowidesoftware.swift.model.mx.dic.BankToCustomerDebitCreditNotificationV08;
import com.prowidesoftware.swift.model.mx.dic.BankToCustomerStatementV08;
import com.prowidesoftware.swift.model.mx.dic.BankTransactionCodeStructure4;
import com.prowidesoftware.swift.model.mx.dic.BankTransactionCodeStructure5;
import com.prowidesoftware.swift.model.mx.dic.BankTransactionCodeStructure6;
import com.prowidesoftware.swift.model.mx.dic.CashAccount39;
import com.prowidesoftware.swift.model.mx.dic.CreditDebitCode;
import com.prowidesoftware.swift.model.mx.dic.CreditorReferenceInformation2;
import com.prowidesoftware.swift.model.mx.dic.DateAndDateTime2Choice;
import com.prowidesoftware.swift.model.mx.dic.DocumentType3Code;
import com.prowidesoftware.swift.model.mx.dic.EntryDetails9;
import com.prowidesoftware.swift.model.mx.dic.EntryTransaction10;
import com.prowidesoftware.swift.model.mx.dic.GroupHeader81;
import com.prowidesoftware.swift.model.mx.dic.RemittanceInformation16;
import com.prowidesoftware.swift.model.mx.dic.ReportEntry10;
import com.prowidesoftware.swift.model.mx.dic.StructuredRemittanceInformation16;
import com.prowidesoftware.swift.model.mx.dic.TransactionReferences6;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.StringJoiner;
import org.springframework.stereotype.Component;

@Component
public class ProwideIso20022ParserAdapter implements Iso20022ParserPort {

    private static final String BOOKED_STATUS_CODE = "BOOK";

    private final XxeSafeXmlGuard xmlGuard;

    public ProwideIso20022ParserAdapter(XxeSafeXmlGuard xmlGuard) {
        this.xmlGuard = xmlGuard;
    }

    @Override
    public ParsedBankMessage parse(byte[] xmlPayload) {
        XxeSafeXmlGuard.VerifiedXmlPayload verified = xmlGuard.verifyAndClassify(xmlPayload);
        return switch (verified.messageType()) {
            case CAMT_054_001_08 -> parseCamt054(verified.xmlContent());
            case CAMT_053_001_08 -> parseCamt053(verified.xmlContent());
        };
    }

    private ParsedBankMessage parseCamt054(String xml) {
        MxCamt05400108 mx = MxCamt05400108.parse(xml);
        if (mx == null || mx.getBkToCstmrDbtCdtNtfctn() == null) {
            throw new Iso20022ParsingException("Failed to parse camt.054.001.08 payload structure");
        }
        BankToCustomerDebitCreditNotificationV08 body = mx.getBkToCstmrDbtCdtNtfctn();
        GroupHeader81 header = requireHeader(body.getGrpHdr());
        if (body.getNtfctn() == null || body.getNtfctn().isEmpty()) {
            throw new Iso20022ParsingException("camt.054.001.08 message contains no <Ntfctn> elements");
        }

        SwissIban primaryAccountIban = extractAccountIban(body.getNtfctn().getFirst().getAcct());
        List<ParsedTransaction> transactions = new ArrayList<>();
        for (AccountNotification17 notification : body.getNtfctn()) {
            SwissIban notificationIban = extractAccountIban(notification.getAcct());
            if (notification.getNtry() != null) {
                for (ReportEntry10 entry : notification.getNtry()) {
                    extractTransactionsFromEntry(notificationIban, entry, transactions);
                }
            }
        }
        return new ParsedBankMessage(
                Iso20022MessageType.CAMT_054_001_08,
                truncate(header.getMsgId().trim(), 70),
                primaryAccountIban,
                header.getCreDtTm() != null ? header.getCreDtTm().toInstant() : null,
                transactions
        );
    }

    private ParsedBankMessage parseCamt053(String xml) {
        MxCamt05300108 mx = MxCamt05300108.parse(xml);
        if (mx == null || mx.getBkToCstmrStmt() == null) {
            throw new Iso20022ParsingException("Failed to parse camt.053.001.08 payload structure");
        }
        BankToCustomerStatementV08 body = mx.getBkToCstmrStmt();
        GroupHeader81 header = requireHeader(body.getGrpHdr());
        if (body.getStmt() == null || body.getStmt().isEmpty()) {
            throw new Iso20022ParsingException("camt.053.001.08 message contains no <Stmt> elements");
        }

        SwissIban primaryAccountIban = extractAccountIban(body.getStmt().getFirst().getAcct());
        List<ParsedTransaction> transactions = new ArrayList<>();
        for (AccountStatement9 statement : body.getStmt()) {
            SwissIban statementIban = extractAccountIban(statement.getAcct());
            if (statement.getNtry() != null) {
                for (ReportEntry10 entry : statement.getNtry()) {
                    extractTransactionsFromEntry(statementIban, entry, transactions);
                }
            }
        }
        return new ParsedBankMessage(
                Iso20022MessageType.CAMT_053_001_08,
                truncate(header.getMsgId().trim(), 70),
                primaryAccountIban,
                header.getCreDtTm() != null ? header.getCreDtTm().toInstant() : null,
                transactions
        );
    }

    private void extractTransactionsFromEntry(
            SwissIban accountIban,
            ReportEntry10 entry,
            List<ParsedTransaction> sink
    ) {
        if (!isBookedEntry(entry)) {
            return;
        }

        LocalDate bookingDate = extractDate(entry.getBookgDt());
        LocalDate valueDate = extractDate(entry.getValDt());
        if (bookingDate == null && valueDate == null) {
            throw new Iso20022ParsingException("ISO 20022 <Ntry> is missing both BookgDt and ValDt");
        }
        if (bookingDate == null) {
            bookingDate = valueDate;
        }
        if (valueDate == null) {
            valueDate = bookingDate;
        }

        boolean reversal = Boolean.TRUE.equals(entry.isRvslInd());
        CreditDebitIndicator entryIndicator = mapIndicator(entry.getCdtDbtInd());
        Money entryAmount = extractPositiveMoney(entry.getAmt());
        String entryBankTxCode = extractBankTxCode(entry.getBkTxCd());
        List<EntryTransaction10> txDetails = flattenTxDetails(entry);

        if (txDetails.isEmpty()) {
            String entryRef = firstNonBlank(entry.getAcctSvcrRef(), entry.getNtryRef());
            String idempotencyKey = buildIdempotencyKey(
                    entryRef, null, null, bookingDate, valueDate, entryIndicator, entryAmount, null, null, 0);
            sink.add(new ParsedTransaction(
                    accountIban,
                    idempotencyKey,
                    truncateNullable(entryRef, 128),
                    null,
                    entryIndicator,
                    reversal,
                    bookingDate,
                    valueDate,
                    entryAmount,
                    null,
                    null,
                    null,
                    null,
                    null,
                    truncateNullable(entry.getAddtlNtryInf(), 280),
                    entryBankTxCode
            ));
            return;
        }

        boolean isBatchEntry = txDetails.size() > 1;
        if (isBatchEntry) {
            validateBatchTransactionAmountsPresent(txDetails);
        }

        List<Money> resolvedAmounts = new ArrayList<>(txDetails.size());
        List<CreditDebitIndicator> resolvedIndicators = new ArrayList<>(txDetails.size());
        for (EntryTransaction10 tx : txDetails) {
            Money amount = isBatchEntry
                    ? extractPositiveMoney(tx.getAmt())
                    : (tx.getAmt() != null ? extractPositiveMoney(tx.getAmt()) : entryAmount);
            CreditDebitIndicator indicator = tx.getCdtDbtInd() != null
                    ? mapIndicator(tx.getCdtDbtInd())
                    : entryIndicator;
            resolvedAmounts.add(amount);
            resolvedIndicators.add(indicator);
        }

        validateEntryAmountConsistency(entry, entryAmount, entryIndicator, txDetails, resolvedAmounts, resolvedIndicators);

        for (int txIndex = 0; txIndex < txDetails.size(); txIndex++) {
            EntryTransaction10 tx = txDetails.get(txIndex);
            Money amount = resolvedAmounts.get(txIndex);
            CreditDebitIndicator indicator = resolvedIndicators.get(txIndex);
            String bankTxCode = firstNonBlank(extractBankTxCode(tx.getBkTxCd()), entryBankTxCode);

            TransactionReferences6 refs = tx.getRefs();
            String txAcctSvcrRef = refs != null ? normalizePlaceholderId(refs.getAcctSvcrRef()) : null;
            String endToEndId = refs != null ? normalizePlaceholderId(refs.getEndToEndId()) : null;
            String txId = refs != null ? normalizePlaceholderId(refs.getTxId()) : null;
            String bankTxRef = firstNonBlank(txAcctSvcrRef, txId, entry.getAcctSvcrRef(), entry.getNtryRef());

            ExtractedReference extractedRef = extractPaymentReference(tx.getRmtInf());
            String unstructured = extractUnstructuredRemittance(tx.getRmtInf(), entry.getAddtlNtryInf());
            String debtorName = extractDebtorName(tx);
            String debtorIban = extractDebtorIban(tx);

            // Never reuse entry-level summary AcctSvcrRef as a standalone REF: key across multi-tx batch entries
            String standaloneBankRef = isBatchEntry
                    ? firstNonBlank(txAcctSvcrRef, txId)
                    : firstNonBlank(txAcctSvcrRef, txId, entry.getAcctSvcrRef());
            String batchSummaryRef = firstNonBlank(entry.getAcctSvcrRef(), entry.getNtryRef());

            String idempotencyKey = buildIdempotencyKey(
                    standaloneBankRef,
                    batchSummaryRef,
                    endToEndId,
                    bookingDate,
                    valueDate,
                    indicator,
                    amount,
                    extractedRef.normalizedReference(),
                    debtorIban,
                    isBatchEntry ? txIndex : 0
            );

            sink.add(new ParsedTransaction(
                    accountIban,
                    idempotencyKey,
                    truncateNullable(bankTxRef, 128),
                    truncateNullable(endToEndId, 70),
                    indicator,
                    reversal,
                    bookingDate,
                    valueDate,
                    amount,
                    extractedRef.type(),
                    truncateNullable(extractedRef.rawReference(), 70),
                    truncateNullable(extractedRef.normalizedReference(), 35),
                    debtorName,
                    truncateNullable(debtorIban, 34),
                    unstructured,
                    bankTxCode
            ));
        }
    }

    private void validateBatchTransactionAmountsPresent(List<EntryTransaction10> txDetails) {
        List<String> missingPositions = new ArrayList<>();
        for (int i = 0; i < txDetails.size(); i++) {
            ActiveOrHistoricCurrencyAndAmount amt = txDetails.get(i).getAmt();
            if (amt == null || amt.getValue() == null || amt.getCcy() == null || amt.getCcy().isBlank()) {
                missingPositions.add("#" + (i + 1));
            }
        }
        if (!missingPositions.isEmpty()) {
            throw new Iso20022ParsingException(
                    ("ISO 20022 multi-transaction <Ntry> (%d TxDtls) is missing mandatory <TxDtls>/<Amt> at position(s) %s; "
                            + "refusing fallback to entry total")
                            .formatted(txDetails.size(), String.join(", ", missingPositions)));
        }
    }

    /**
     * Cross-checks <Ntry>/<Amt> against the net sum of <TxDtls>/<Amt> when all transactions share
     * the entry currency and no <Chrgs> or <AmtDtls> (FX/gross-net) adjustments are present.
     */
    private void validateEntryAmountConsistency(
            ReportEntry10 entry,
            Money entryAmount,
            CreditDebitIndicator entryIndicator,
            List<EntryTransaction10> txDetails,
            List<Money> resolvedAmounts,
            List<CreditDebitIndicator> resolvedIndicators
    ) {
        if (entry.getChrgs() != null || entry.getAmtDtls() != null) {
            return;
        }
        for (int i = 0; i < txDetails.size(); i++) {
            EntryTransaction10 tx = txDetails.get(i);
            if (tx.getChrgs() != null || tx.getAmtDtls() != null) {
                return;
            }
            if (resolvedAmounts.get(i).currency() != entryAmount.currency()) {
                return;
            }
        }

        BigDecimal netSum = BigDecimal.ZERO;
        for (int i = 0; i < resolvedAmounts.size(); i++) {
            BigDecimal txAmount = resolvedAmounts.get(i).amount();
            if (resolvedIndicators.get(i) == entryIndicator) {
                netSum = netSum.add(txAmount);
            } else {
                netSum = netSum.subtract(txAmount);
            }
        }

        if (netSum.compareTo(entryAmount.amount()) != 0) {
            throw new Iso20022ParsingException(
                    "ISO 20022 <Ntry> amount (%s) is inconsistent with net <TxDtls> sum (%s %s across %d transaction(s))"
                            .formatted(entryAmount, entryAmount.currency(), netSum.toPlainString(), txDetails.size()));
        }
    }

    private String extractBankTxCode(BankTransactionCodeStructure4 bkTxCd) {
        if (bkTxCd == null || bkTxCd.getDomn() == null) {
            return null;
        }
        BankTransactionCodeStructure5 domn = bkTxCd.getDomn();
        BankTransactionCodeStructure6 fmly = domn.getFmly();
        if (domn.getCd() == null || domn.getCd().isBlank()
                || fmly == null
                || fmly.getCd() == null || fmly.getCd().isBlank()
                || fmly.getSubFmlyCd() == null || fmly.getSubFmlyCd().isBlank()) {
            return null;
        }
        String combined = domn.getCd().trim() + "/" + fmly.getCd().trim() + "/" + fmly.getSubFmlyCd().trim();
        return truncate(combined.toUpperCase(Locale.ROOT), 32);
    }

    /**
     * Under SIX Swiss Payment Standards, only booked movements (Sts/Cd = BOOK) settle receivables.
     * Pending (PDNG) and informational (INFO) entries are ignored.
     */
    private boolean isBookedEntry(ReportEntry10 entry) {
        if (entry.getSts() == null) {
            return true;
        }
        String code = entry.getSts().getCd();
        if (code == null || code.isBlank()) {
            return true;
        }
        return BOOKED_STATUS_CODE.equalsIgnoreCase(code.trim());
    }

    private List<EntryTransaction10> flattenTxDetails(ReportEntry10 entry) {
        List<EntryTransaction10> result = new ArrayList<>();
        if (entry.getNtryDtls() != null) {
            for (EntryDetails9 detail : entry.getNtryDtls()) {
                if (detail.getTxDtls() != null) {
                    result.addAll(detail.getTxDtls());
                }
            }
        }
        return result;
    }

    private ExtractedReference extractPaymentReference(RemittanceInformation16 rmtInf) {
        if (rmtInf == null || rmtInf.getStrd() == null) {
            return ExtractedReference.EMPTY;
        }
        for (StructuredRemittanceInformation16 strd : rmtInf.getStrd()) {
            CreditorReferenceInformation2 cdtrRef = strd.getCdtrRefInf();
            if (cdtrRef == null || cdtrRef.getRef() == null || cdtrRef.getRef().isBlank()) {
                continue;
            }
            String rawRef = cdtrRef.getRef().trim();
            ReferenceType refType = resolveReferenceType(cdtrRef, rawRef);
            String normalized = normalizeReference(refType, rawRef);
            return new ExtractedReference(refType, rawRef, normalized);
        }
        return ExtractedReference.EMPTY;
    }

    private ReferenceType resolveReferenceType(CreditorReferenceInformation2 cdtrRef, String rawRef) {
        if (cdtrRef.getTp() != null && cdtrRef.getTp().getCdOrPrtry() != null) {
            var choice = cdtrRef.getTp().getCdOrPrtry();
            if (choice.getPrtry() != null && "QRR".equalsIgnoreCase(choice.getPrtry().trim())) {
                return ReferenceType.QRR;
            }
            if (choice.getCd() == DocumentType3Code.SCOR) {
                return ReferenceType.SCOR;
            }
        }
        String compact = rawRef.replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
        if (compact.startsWith("RF")) {
            return ReferenceType.SCOR;
        }
        if (compact.matches("^\\d{27}$")) {
            return ReferenceType.QRR;
        }
        return null;
    }

    private String normalizeReference(ReferenceType type, String rawRef) {
        String compact = rawRef.replaceAll("\\s+", "");
        if (type == ReferenceType.SCOR) {
            return compact.toUpperCase(Locale.ROOT);
        }
        return compact;
    }

    private String extractUnstructuredRemittance(RemittanceInformation16 rmtInf, String fallback) {
        if (rmtInf != null && rmtInf.getUstrd() != null && !rmtInf.getUstrd().isEmpty()) {
            String joined = String.join(" ", rmtInf.getUstrd()).trim();
            if (!joined.isEmpty()) {
                return truncate(joined, 280);
            }
        }
        return truncateNullable(fallback, 280);
    }

    private String extractDebtorName(EntryTransaction10 tx) {
        if (tx.getRltdPties() == null || tx.getRltdPties().getDbtr() == null) {
            return null;
        }
        var dbtr = tx.getRltdPties().getDbtr();
        if (dbtr.getPty() != null && dbtr.getPty().getNm() != null) {
            return truncate(dbtr.getPty().getNm().trim(), 140);
        }
        return null;
    }

    private String extractDebtorIban(EntryTransaction10 tx) {
        if (tx.getRltdPties() == null
                || tx.getRltdPties().getDbtrAcct() == null
                || tx.getRltdPties().getDbtrAcct().getId() == null) {
            return null;
        }
        String iban = tx.getRltdPties().getDbtrAcct().getId().getIBAN();
        return iban == null ? null : iban.replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
    }

    private GroupHeader81 requireHeader(GroupHeader81 header) {
        if (header == null || header.getMsgId() == null || header.getMsgId().isBlank()) {
            throw new Iso20022ParsingException("ISO 20022 message is missing mandatory <GrpHdr>/<MsgId>");
        }
        return header;
    }

    private SwissIban extractAccountIban(CashAccount39 acct) {
        if (acct == null || acct.getId() == null || acct.getId().getIBAN() == null) {
            throw new Iso20022ParsingException("ISO 20022 message is missing account <Acct>/<Id>/<IBAN>");
        }
        return SwissIban.of(acct.getId().getIBAN());
    }

    private Money extractPositiveMoney(ActiveOrHistoricCurrencyAndAmount amt) {
        if (amt == null || amt.getValue() == null || amt.getCcy() == null) {
            throw new Iso20022ParsingException("ISO 20022 entry is missing mandatory amount or currency");
        }
        Money money = Money.of(amt.getValue(), Currency.fromCode(amt.getCcy()));
        if (!money.isPositive()) {
            throw new Iso20022ParsingException(
                    "ISO 20022 transaction amount must be strictly positive, got: " + money);
        }
        return money;
    }

    private CreditDebitIndicator mapIndicator(CreditDebitCode code) {
        if (code == null) {
            throw new Iso20022ParsingException("ISO 20022 entry is missing mandatory <CdtDbtInd>");
        }
        return code == CreditDebitCode.CRDT ? CreditDebitIndicator.CRDT : CreditDebitIndicator.DBIT;
    }

    private LocalDate extractDate(DateAndDateTime2Choice choice) {
        if (choice == null) {
            return null;
        }
        if (choice.getDt() != null) {
            return choice.getDt();
        }
        if (choice.getDtTm() != null) {
            return choice.getDtTm().toLocalDate();
        }
        return null;
    }

    /**
     * Produces a deterministic transaction idempotency key that remains identical across
     * intraday camt.054 notifications and end-of-day camt.053 statements for the same bank booking,
     * while preventing collisions across distinct transactions inside a single batch entry.
     */
    private String buildIdempotencyKey(
            String standaloneBankRef,
            String batchSummaryRef,
            String endToEndId,
            LocalDate bookingDate,
            LocalDate valueDate,
            CreditDebitIndicator indicator,
            Money amount,
            String normalizedReference,
            String debtorIban,
            int batchTxIndex
    ) {
        if (standaloneBankRef != null && !standaloneBankRef.isBlank() && standaloneBankRef.length() <= 120) {
            return "REF:" + standaloneBankRef.trim();
        }
        StringJoiner joiner = new StringJoiner("|");
        joiner.add(batchSummaryRef != null ? batchSummaryRef : "");
        joiner.add(String.valueOf(batchTxIndex));
        joiner.add(String.valueOf(bookingDate));
        joiner.add(String.valueOf(valueDate));
        joiner.add(indicator.name());
        joiner.add(amount.currency().name());
        joiner.add(amount.amount().toPlainString());
        joiner.add(normalizedReference != null ? normalizedReference : "");
        joiner.add(endToEndId != null ? endToEndId : "");
        joiner.add(debtorIban != null ? debtorIban : "");
        return "HASH:" + sha256Hex(joiner.toString());
    }

    private String normalizePlaceholderId(String value) {
        if (value == null || value.isBlank() || "NOTPROVIDED".equalsIgnoreCase(value.trim())) {
            return null;
        }
        return value.trim();
    }

    private String firstNonBlank(String... candidates) {
        for (String candidate : candidates) {
            if (candidate != null && !candidate.isBlank()) {
                return candidate.trim();
            }
        }
        return null;
    }

    private String truncate(String value, int maxLen) {
        return value.length() <= maxLen ? value : value.substring(0, maxLen);
    }

    private String truncateNullable(String value, int maxLen) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        return truncate(trimmed, maxLen);
    }

    private String sha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
        }
    }

    private record ExtractedReference(ReferenceType type, String rawReference, String normalizedReference) {
        static final ExtractedReference EMPTY = new ExtractedReference(null, null, null);
    }
}
