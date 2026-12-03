package ch.jinyanshao.reconciler.application.port.out;

import ch.jinyanshao.reconciler.domain.model.ParsedBankMessage;

public interface Iso20022ParserPort {

    ParsedBankMessage parse(byte[] xmlPayload);
}
