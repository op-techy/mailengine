package com.mailengine.mailengine.importscale;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;
import org.springframework.test.context.support.DirtiesContextTestExecutionListener;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What a graceful shutdown (SIGTERM → context close, as on a restart or redeploy) does to
 * imports that are running or queued.
 *
 * <p>Spring waits up to {@code spring.lifecycle.timeout-per-shutdown-phase} (30 s) for the
 * import pool, then closes the database layer. Imports not finished by then can't record their
 * outcome and remain 'processing' until the next startup, when {@code ImportRecovery} marks them
 * failed (see ImportScaleTest#startupRecoveryFailsUploadsLeftProcessing). This test measures the
 * shutdown side of that.
 *
 * <p>The test closes its own application context, so it gets a dedicated one (the property
 * below makes it distinct), and only the listeners that don't touch the context after the
 * test are kept.
 */
@TestPropertySource(properties = "scale.context=shutdown")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestExecutionListeners(
        listeners = {DependencyInjectionTestExecutionListener.class, DirtiesContextTestExecutionListener.class},
        mergeMode = TestExecutionListeners.MergeMode.REPLACE_DEFAULTS)
class ImportShutdownTest extends ImportScaleSupport {

    /** Enough work that 10 uploads can't finish inside Spring's 30 s shutdown-phase timeout. */
    private static final int ROWS = 10_000;

    @Autowired ConfigurableApplicationContext context;

    /**
     * Of 10 uploads, 4 start running and 6 wait in the import queue. Once the running ones are partway through, the
     * context is closed, which is what SIGTERM does on a restart or redeploy.
     */
    @Test
    void gracefulShutdownWaitsThenLeavesUnfinishedUploadsForStartupRecovery() throws Exception {
        List<Long> uploadIds = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            String prefix = "s" + UUID.randomUUID().toString().substring(0, 8) + "-";
            uploadIds.add(upload(newList("shutdown-" + i).getId(), "s.csv", csv(prefix, ROWS)));
        }
        Thread.sleep(2_000);

        long start = System.nanoTime();
        context.close();
        double closeSeconds = (System.nanoTime() - start) / 1e9;

        Map<String, Integer> byStatus = new LinkedHashMap<>();
        try (Connection c = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             Statement st = c.createStatement()) {
            String ids = uploadIds.toString().replace('[', '(').replace(']', ')');
            try (ResultSet rs = st.executeQuery(
                    "select status, count(*) from file_uploads where id in " + ids + " group by status order by status")) {
                while (rs.next()) byStatus.put(rs.getString(1), rs.getInt(2));
            }
        }

        String line = String.format(Locale.ROOT,
                "graceful shutdown with 10 uploads x " + ROWS + " rows in flight: close() blocked %.1fs, statuses after: %s",
                closeSeconds, byStatus);
        System.out.println("SCALE | " + line);
        Path results = Path.of("build", "scale-results.txt");
        Files.createDirectories(results.getParent());
        Files.writeString(results, line + System.lineSeparator(), StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);

        assertThat(closeSeconds).as("close() should give imports the shutdown grace period, not wait forever")
                .isLessThan(45);
        assertThat(byStatus.keySet()).as("every upload is completed, failed, or awaiting startup recovery")
                .isSubsetOf("completed", "failed", "processing");
    }
}
