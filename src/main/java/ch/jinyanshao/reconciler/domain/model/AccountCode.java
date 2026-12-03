package ch.jinyanshao.reconciler.domain.model;

import ch.jinyanshao.reconciler.domain.exception.DomainValidationException;
import java.util.Arrays;

/**
 * Swiss KMU Chart of Accounts (Kontenrahmen KMU) subset for receivables and cash clearing.
 */
public enum AccountCode {

    BANK("1020", "Bank Account (CHF/EUR Clearing)", EntrySide.DEBIT),
    SUSPENSE("1090", "Unallocated Receipts Suspense", EntrySide.CREDIT),
    ACCOUNTS_RECEIVABLE("1100", "Accounts Receivable (Trade Debtors)", EntrySide.DEBIT),
    CUSTOMER_OVERPAYMENTS("2050", "Customer Overpayment Liability", EntrySide.CREDIT),
    OPERATING_REVENUE("3000", "Operating Revenue", EntrySide.CREDIT),
    BANK_CHARGES("6940", "Bank Charges and Settlement Fees", EntrySide.DEBIT);

    private final String code;
    private final String displayName;
    private final EntrySide normalSide;

    AccountCode(String code, String displayName, EntrySide normalSide) {
        this.code = code;
        this.displayName = displayName;
        this.normalSide = normalSide;
    }

    public String code() {
        return code;
    }

    public String displayName() {
        return displayName;
    }

    public EntrySide normalSide() {
        return normalSide;
    }

    public static AccountCode fromCode(String code) {
        return Arrays.stream(values())
                .filter(account -> account.code.equals(code))
                .findFirst()
                .orElseThrow(() -> new DomainValidationException("Unknown KMU ledger account code: " + code));
    }
}
