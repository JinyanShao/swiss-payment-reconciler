package ch.jinyanshao.reconciler.concurrency;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ConcurrencyLabSupportSafetyTest {

    @ParameterizedTest
    @CsvSource({
            "jdbc:postgresql://localhost:32768/test?loggerLevel=OFF, test",
            "jdbc:postgresql://127.0.0.1:55433/reconciler_lab16, reconciler_lab16",
            "jdbc:postgresql://[::1]:55433/reconciler_test, reconciler_test"
    })
    @DisplayName("Allows TRUNCATE only on isolated loopback non-5432 test databases")
    void allowsIsolatedTestDatabases(String url, String currentDb) {
        JdbcTemplate jdbc = mockJdbc(url, currentDb);

        ConcurrencyLabSupport.resetDb(jdbc);

        verify(jdbc).execute(org.mockito.ArgumentMatchers.startsWith("TRUNCATE TABLE "));
    }

    @ParameterizedTest
    @CsvSource({
            "jdbc:postgresql://localhost:5432/reconciler, reconciler",
            "jdbc:postgresql://127.0.0.1:5432/test, test",
            "jdbc:postgresql://localhost/test, test",
            "jdbc:postgresql://db.example.com:55433/reconciler_test, reconciler_test",
            "jdbc:postgresql://127.0.0.1:55433/reconciler_prod, reconciler_prod",
            "jdbc:postgresql://127.0.0.1:55433/postgres, postgres",
            "jdbc:postgresql://127.0.0.1:55433/reconciler, reconciler",
            "jdbc:postgresql://127.0.0.1:55433/reconciler_lab16, reconciler",
            "'jdbc:postgresql://127.0.0.1:55433,prod.internal:5432/reconciler_lab16', reconciler_lab16",
            "jdbc:h2:mem:test, test"
    })
    @DisplayName("Refuses TRUNCATE on any non-isolated, default-port, remote, or mismatched database")
    void rejectsUnsafeDatabaseTargetsBeforeTruncate(String url, String currentDb) {
        JdbcTemplate jdbc = mockJdbc(url, currentDb);

        assertThatThrownBy(() -> ConcurrencyLabSupport.resetDb(jdbc))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Refusing to truncate");

        verify(jdbc, never()).execute(anyString());
    }

    @Test
    @DisplayName("Refuses TRUNCATE when JDBC URL or current_database() is missing")
    void rejectsNullMetadataBeforeTruncate() {
        JdbcTemplate nullUrl = mockJdbc(null, "test");
        assertThatThrownBy(() -> ConcurrencyLabSupport.resetDb(nullUrl))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Refusing to truncate");
        verify(nullUrl, never()).execute(anyString());

        JdbcTemplate nullDb = mockJdbc("jdbc:postgresql://127.0.0.1:55433/reconciler_lab16", null);
        assertThatThrownBy(() -> ConcurrencyLabSupport.resetDb(nullDb))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Refusing to truncate");
        verify(nullDb, never()).execute(anyString());
    }

    @SuppressWarnings("unchecked")
    private JdbcTemplate mockJdbc(String url, String currentDb) {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.execute(any(ConnectionCallback.class))).thenReturn(url);
        when(jdbc.queryForObject(eq("SELECT current_database()"), eq(String.class))).thenReturn(currentDb);
        return jdbc;
    }
}
