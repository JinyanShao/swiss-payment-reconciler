package ch.jinyanshao.reconciler.domain.model;

import java.time.Instant;
import java.util.UUID;

public record ImportBatch(
        UUID id,
        String fileName,
        String fileSha256,
        ImportBatchStatus status,
        Iso20022MessageType messageType,
        String messageId,
        SwissIban accountIban,
        Instant creationTimestamp,
        int totalEntries,
        int processedEntries,
        int duplicateEntries,
        Instant importedAt
) {
}
