package ch.jinyanshao.reconciler.application.port.out;

import ch.jinyanshao.reconciler.domain.model.Invoice;
import ch.jinyanshao.reconciler.domain.model.QrBillFormat;
import ch.jinyanshao.reconciler.domain.model.QrBillLanguage;

public interface QrBillGeneratorPort {

    byte[] generate(Invoice invoice, QrBillFormat format, QrBillLanguage language);
}
