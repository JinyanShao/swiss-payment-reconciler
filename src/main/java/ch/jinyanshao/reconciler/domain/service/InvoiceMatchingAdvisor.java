package ch.jinyanshao.reconciler.domain.service;

import ch.jinyanshao.reconciler.domain.model.BankTransaction;
import ch.jinyanshao.reconciler.domain.model.Invoice;
import ch.jinyanshao.reconciler.domain.model.MatchingCandidate;
import ch.jinyanshao.reconciler.domain.model.Money;
import ch.jinyanshao.reconciler.domain.model.ReconciliationRecord;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.Normalizer;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Pure deterministic domain advisor that scores open/partially-paid invoices against
 * unmatched incoming bank credits to assist finance operators in manual allocation.
 */
public class InvoiceMatchingAdvisor {

    private static final int MIN_CONFIDENCE_THRESHOLD = 25;
    private static final int MAX_SCORE = 100;
    private static final BigDecimal OVERPAYMENT_TOLERANCE_RATIO = new BigDecimal("0.10");
    private static final Pattern DIACRITICS = Pattern.compile("\\p{M}+");
    private static final Pattern NON_ALPHANUMERIC_SPACE = Pattern.compile("[^a-z0-9 ]");
    private static final Pattern MULTI_SPACE = Pattern.compile("\\s+");

    public List<MatchingCandidate> suggestMatches(
            ReconciliationRecord record,
            BankTransaction transaction,
            List<Invoice> candidateInvoices,
            int maxSuggestions
    ) {
        Objects.requireNonNull(record, "record must not be null");
        Objects.requireNonNull(transaction, "transaction must not be null");
        if (maxSuggestions <= 0 || candidateInvoices == null || candidateInvoices.isEmpty()) {
            return List.of();
        }
        if (!transaction.isIncomingCredit() || !record.suspenseAmount().isPositive()) {
            return List.of();
        }

        return candidateInvoices.stream()
                .filter(inv -> inv.status().isPayable())
                .filter(inv -> inv.totalAmount().currency() == transaction.amount().currency())
                .map(inv -> scoreCandidate(transaction, inv))
                .filter(candidate -> candidate.confidenceScore() >= MIN_CONFIDENCE_THRESHOLD)
                .sorted(Comparator.comparingInt(MatchingCandidate::confidenceScore).reversed()
                        .thenComparing(MatchingCandidate::dueDate)
                        .thenComparing(MatchingCandidate::invoiceNumber))
                .limit(maxSuggestions)
                .toList();
    }

    private MatchingCandidate scoreCandidate(BankTransaction tx, Invoice invoice) {
        int score = 0;
        List<String> reasons = new ArrayList<>();

        score += evaluateAmount(tx.amount(), invoice.remainingAmount(), reasons);
        score += evaluateDebtorName(tx.debtorName(), invoice.debtorAddress().name(), reasons);
        score += evaluateInvoiceNumberHint(tx, invoice.invoiceNumber(), reasons);

        // Date proximity alone should not qualify an unrelated invoice; only boost substantive matches
        if (score > 0 && isWithinPaymentWindow(tx.bookingDate(), invoice.issueDate(), invoice.dueDate())) {
            score += 10;
            reasons.add("Booking date within invoice payment window");
        }

        return new MatchingCandidate(
                invoice.id(),
                invoice.invoiceNumber(),
                invoice.debtorAddress().name(),
                invoice.totalAmount().currency(),
                invoice.remainingAmount().amount(),
                invoice.dueDate(),
                Math.min(MAX_SCORE, score),
                reasons
        );
    }

    private int evaluateAmount(Money txAmount, Money remaining, List<String> reasons) {
        int cmp = txAmount.compareTo(remaining);
        if (cmp == 0) {
            reasons.add("Exact remaining amount match");
            return 50;
        }
        if (cmp < 0) {
            reasons.add("Partial payment candidate against remaining balance");
            return 25;
        }
        BigDecimal excess = txAmount.amount().subtract(remaining.amount());
        BigDecimal maxTolerance = remaining.amount()
                .multiply(OVERPAYMENT_TOLERANCE_RATIO)
                .setScale(4, RoundingMode.HALF_UP);
        if (excess.compareTo(maxTolerance) <= 0) {
            reasons.add("Close amount match (potential overpayment within 10%)");
            return 15;
        }
        return 0;
    }

    private int evaluateDebtorName(String txDebtorName, String invoiceDebtorName, List<String> reasons) {
        String left = normalizeText(txDebtorName);
        String right = normalizeText(invoiceDebtorName);
        if (left.isEmpty() || right.isEmpty()) {
            return 0;
        }
        if (left.equals(right)) {
            reasons.add("Exact debtor name match");
            return 30;
        }
        if (left.contains(right) || right.contains(left) || hasHighTokenOverlap(left, right)) {
            reasons.add("Partial debtor name match");
            return 20;
        }
        return 0;
    }

    private int evaluateInvoiceNumberHint(BankTransaction tx, String invoiceNumber, List<String> reasons) {
        String compactInvoiceNo = compactAlphanumeric(invoiceNumber);
        if (compactInvoiceNo.length() < 4) {
            return 0;
        }
        String remittance = compactAlphanumeric(tx.remittanceUnstructured());
        String rawRef = compactAlphanumeric(tx.rawReference());
        if (remittance.contains(compactInvoiceNo) || rawRef.contains(compactInvoiceNo)) {
            reasons.add("Invoice number mentioned in remittance text");
            return 20;
        }
        return 0;
    }

    private boolean isWithinPaymentWindow(LocalDate bookingDate, LocalDate issueDate, LocalDate dueDate) {
        return !bookingDate.isBefore(issueDate) && !bookingDate.isAfter(dueDate.plusDays(30));
    }

    private boolean hasHighTokenOverlap(String left, String right) {
        Set<String> leftTokens = new HashSet<>(Arrays.asList(left.split(" ")));
        Set<String> rightTokens = new HashSet<>(Arrays.asList(right.split(" ")));
        leftTokens.removeIf(t -> t.length() < 2);
        rightTokens.removeIf(t -> t.length() < 2);
        if (leftTokens.isEmpty() || rightTokens.isEmpty()) {
            return false;
        }
        int intersection = 0;
        for (String token : leftTokens) {
            if (rightTokens.contains(token)) {
                intersection++;
            }
        }
        int union = leftTokens.size() + rightTokens.size() - intersection;
        return union > 0 && (intersection * 100 / union) >= 50;
    }

    private String normalizeText(String input) {
        if (input == null || input.isBlank()) {
            return "";
        }
        String decomposed = Normalizer.normalize(input, Normalizer.Form.NFD);
        String withoutAccents = DIACRITICS.matcher(decomposed).replaceAll("");
        String clean = NON_ALPHANUMERIC_SPACE.matcher(withoutAccents.toLowerCase(Locale.ROOT)).replaceAll(" ");
        return MULTI_SPACE.matcher(clean).replaceAll(" ").trim();
    }

    private String compactAlphanumeric(String input) {
        return normalizeText(input).replace(" ", "");
    }
}
