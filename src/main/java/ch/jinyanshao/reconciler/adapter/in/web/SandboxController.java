package ch.jinyanshao.reconciler.adapter.in.web;

import ch.jinyanshao.reconciler.application.service.SandboxApplicationService;
import ch.jinyanshao.reconciler.application.service.SandboxApplicationService.SandboxSeedSummary;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/sandbox")
@ConditionalOnProperty(name = "reconciler.sandbox.enabled", havingValue = "true", matchIfMissing = false)
@Tag(name = "Interactive Sandbox", description = "Controlled demo dataset seeding and reset for interactive cockpit")
public class SandboxController {

    private final SandboxApplicationService sandboxService;

    public SandboxController(SandboxApplicationService sandboxService) {
        this.sandboxService = sandboxService;
    }

    @PostMapping("/seed")
    @Operation(summary = "Reset transactional tables and seed a realistic Swiss SME reconciliation scenario")
    public SandboxSeedSummary seedDemoDataset() {
        return sandboxService.seedDemoDataset();
    }

    @PostMapping("/reset")
    @Operation(summary = "Clear all transactional tables for a blank sandbox state")
    public void resetSandbox() {
        sandboxService.resetEmpty();
    }
}
