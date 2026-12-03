package ch.jinyanshao.reconciler.adapter.in.web;

import ch.jinyanshao.reconciler.domain.exception.DomainValidationException;
import ch.jinyanshao.reconciler.domain.exception.DuplicateResourceException;
import ch.jinyanshao.reconciler.domain.exception.InvalidInvoiceStateException;
import ch.jinyanshao.reconciler.domain.exception.Iso20022ParsingException;
import ch.jinyanshao.reconciler.domain.exception.LedgerImbalanceException;
import ch.jinyanshao.reconciler.domain.exception.ResourceNotFoundException;
import jakarta.persistence.OptimisticLockException;
import java.net.URI;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(DomainValidationException.class)
    public ProblemDetail handleDomainValidation(DomainValidationException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
        problem.setType(URI.create("urn:swiss-reconciler:problem:domain-validation"));
        problem.setTitle("Domain Validation Failed");
        return problem;
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ProblemDetail handleBeanValidation(MethodArgumentNotValidException ex) {
        List<String> errors = ex.getBindingResult().getFieldErrors().stream()
                .map(err -> err.getField() + ": " + err.getDefaultMessage())
                .toList();
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.BAD_REQUEST, "Request payload validation failed");
        problem.setType(URI.create("urn:swiss-reconciler:problem:request-validation"));
        problem.setTitle("Invalid Request Payload");
        problem.setProperty("errors", errors);
        return problem;
    }

    @ExceptionHandler(Iso20022ParsingException.class)
    public ProblemDetail handleIso20022Parsing(Iso20022ParsingException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.UNPROCESSABLE_CONTENT, ex.getMessage());
        problem.setType(URI.create("urn:swiss-reconciler:problem:iso20022-invalid"));
        problem.setTitle("ISO 20022 Message Rejected");
        return problem;
    }

    @ExceptionHandler(ResourceNotFoundException.class)
    public ProblemDetail handleNotFound(ResourceNotFoundException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
        problem.setType(URI.create("urn:swiss-reconciler:problem:not-found"));
        problem.setTitle("Resource Not Found");
        return problem;
    }

    @ExceptionHandler({DuplicateResourceException.class, InvalidInvoiceStateException.class})
    public ProblemDetail handleDomainConflict(RuntimeException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
        problem.setType(URI.create("urn:swiss-reconciler:problem:conflict"));
        problem.setTitle("State Conflict");
        return problem;
    }

    @ExceptionHandler({OptimisticLockingFailureException.class, OptimisticLockException.class})
    public ProblemDetail handleOptimisticLockConflict(Exception ex) {
        log.warn("Concurrent modification conflict detected: {}", ex.getMessage());
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.CONFLICT,
                "Concurrent modification detected; please reload the latest resource state and retry");
        problem.setType(URI.create("urn:swiss-reconciler:problem:concurrent-modification"));
        problem.setTitle("Concurrent Modification Conflict");
        return problem;
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ProblemDetail handleDataIntegrityViolation(DataIntegrityViolationException ex) {
        log.warn("Database integrity constraint violated: {}", ex.getMostSpecificCause().getMessage());
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.CONFLICT,
                "Request violates a uniqueness or accounting integrity constraint");
        problem.setType(URI.create("urn:swiss-reconciler:problem:integrity-conflict"));
        problem.setTitle("Data Integrity Conflict");
        return problem;
    }

    @ExceptionHandler(LedgerImbalanceException.class)
    public ProblemDetail handleLedgerImbalance(LedgerImbalanceException ex) {
        log.error("Double-entry ledger invariant violation: {}", ex.getMessage(), ex);
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.INTERNAL_SERVER_ERROR, "Double-entry accounting invariant check failed");
        problem.setType(URI.create("urn:swiss-reconciler:problem:ledger-invariant"));
        problem.setTitle("Double-Entry Ledger Invariant Violation");
        return problem;
    }

    @ExceptionHandler(Exception.class)
    public ProblemDetail handleUnexpected(Exception ex) {
        log.error("Unhandled server error", ex);
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.INTERNAL_SERVER_ERROR, "An unexpected internal error occurred");
        problem.setType(URI.create("urn:swiss-reconciler:problem:internal-error"));
        problem.setTitle("Internal Server Error");
        return problem;
    }
}
