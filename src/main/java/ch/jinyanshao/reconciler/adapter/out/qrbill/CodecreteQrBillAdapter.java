package ch.jinyanshao.reconciler.adapter.out.qrbill;

import ch.jinyanshao.reconciler.application.port.out.QrBillGeneratorPort;
import ch.jinyanshao.reconciler.domain.exception.DomainValidationException;
import ch.jinyanshao.reconciler.domain.model.Invoice;
import ch.jinyanshao.reconciler.domain.model.QrBillFormat;
import ch.jinyanshao.reconciler.domain.model.QrBillLanguage;
import ch.jinyanshao.reconciler.domain.model.StructuredAddress;
import net.codecrete.qrbill.generator.Address;
import net.codecrete.qrbill.generator.Bill;
import net.codecrete.qrbill.generator.BillFormat;
import net.codecrete.qrbill.generator.GraphicsFormat;
import net.codecrete.qrbill.generator.Language;
import net.codecrete.qrbill.generator.OutputSize;
import net.codecrete.qrbill.generator.QRBill;
import net.codecrete.qrbill.generator.ValidationResult;
import org.springframework.stereotype.Component;

@Component
public class CodecreteQrBillAdapter implements QrBillGeneratorPort {

    @Override
    public byte[] generate(Invoice invoice, QrBillFormat format, QrBillLanguage language) {
        Bill bill = new Bill();
        bill.setAccount(invoice.creditorIban().value());
        bill.setAmount(invoice.totalAmount().amount());
        bill.setCurrency(invoice.totalAmount().currency().name());
        bill.setReference(invoice.paymentReference().normalizedValue());
        bill.setCreditor(toStructuredAddress(invoice.creditorAddress()));
        bill.setDebtor(toStructuredAddress(invoice.debtorAddress()));
        if (invoice.additionalInfo() != null) {
            bill.setUnstructuredMessage(invoice.additionalInfo());
        }

        BillFormat billFormat = new BillFormat();
        billFormat.setGraphicsFormat(format == QrBillFormat.PDF ? GraphicsFormat.PDF : GraphicsFormat.SVG);
        billFormat.setOutputSize(OutputSize.QR_BILL_EXTRA_SPACE);
        billFormat.setLanguage(mapLanguage(language));
        bill.setFormat(billFormat);

        ValidationResult validation = QRBill.validate(bill);
        if (!validation.isValid()) {
            String details = validation.getValidationMessages().stream()
                    .map(msg -> msg.getField() + ": " + msg.getMessageKey())
                    .reduce((a, b) -> a + "; " + b)
                    .orElse("invalid QR-Bill payload");
            throw new DomainValidationException("SIX QR-Bill validation failed: " + details);
        }

        return QRBill.generate(bill);
    }

    private Address toStructuredAddress(StructuredAddress source) {
        Address address = new Address();
        address.setName(source.name());
        address.setStreet(source.street());
        address.setHouseNo(source.houseNumber());
        address.setPostalCode(source.postalCode());
        address.setTown(source.town());
        address.setCountryCode(source.countryCode());
        return address;
    }

    private Language mapLanguage(QrBillLanguage language) {
        return switch (language) {
            case DE -> Language.DE;
            case FR -> Language.FR;
            case IT -> Language.IT;
            case EN -> Language.EN;
        };
    }
}
