package ch.jinyanshao.reconciler.application.service;

import ch.jinyanshao.reconciler.adapter.in.web.SandboxController;
import ch.jinyanshao.reconciler.application.port.out.SandboxResetPort;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class SandboxConditionalRegistrationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withBean(SandboxResetPort.class, () -> mock(SandboxResetPort.class))
            .withBean(InvoiceApplicationService.class, () -> mock(InvoiceApplicationService.class))
            .withBean(ReconciliationApplicationService.class, () -> mock(ReconciliationApplicationService.class))
            .withBean(Clock.class, Clock::systemUTC)
            .withUserConfiguration(SandboxApplicationService.class, SandboxController.class);

    @Test
    @DisplayName("sandbox beans are NOT registered when reconciler.sandbox.enabled is missing")
    void disabledWhenPropertyMissing() {
        contextRunner.run(context -> {
            assertThat(context).doesNotHaveBean(SandboxApplicationService.class);
            assertThat(context).doesNotHaveBean(SandboxController.class);
        });
    }

    @Test
    @DisplayName("sandbox beans are NOT registered when reconciler.sandbox.enabled=false")
    void disabledWhenPropertyFalse() {
        contextRunner.withPropertyValues("reconciler.sandbox.enabled=false").run(context -> {
            assertThat(context).doesNotHaveBean(SandboxApplicationService.class);
            assertThat(context).doesNotHaveBean(SandboxController.class);
        });
    }

    @Test
    @DisplayName("sandbox beans ARE registered when reconciler.sandbox.enabled=true")
    void enabledWhenPropertyTrue() {
        contextRunner.withPropertyValues("reconciler.sandbox.enabled=true").run(context -> {
            assertThat(context).hasSingleBean(SandboxApplicationService.class);
            assertThat(context).hasSingleBean(SandboxController.class);
        });
    }

    @Test
    @DisplayName("application.yml defaults SANDBOX_ENABLED to false")
    void applicationYmlDefaultsToFalse() throws IOException {
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("application.yml")) {
            assertThat(in).isNotNull();
            String yaml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertThat(yaml).contains("enabled: ${SANDBOX_ENABLED:false}");
        }
    }
}
