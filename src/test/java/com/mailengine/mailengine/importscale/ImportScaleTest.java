package com.mailengine.mailengine.importscale;

import com.mailengine.mailengine.entity.FileUpload;
import com.mailengine.mailengine.entity.RecipientList;
import com.mailengine.mailengine.entity.enums.UploadStatus;
import com.mailengine.mailengine.service.EmailService;
import com.mailengine.mailengine.service.ImportRecovery;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MvcResult;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/**
 * Measures how the recipient import behaves at volume and under concurrency.
 * Every measurement is printed as a "SCALE |" line and appended to build/scale-results.txt.
 *
 * <p>Run: {@code ./gradlew scaleTest -PimportRows=1000,10000,50000}
 */
class ImportScaleTest extends ImportScaleSupport {

    private static final Path RESULTS = Path.of("build", "scale-results.txt");
    private static final int CONCURRENT_ROWS = 2_000;

    @Autowired EntityManagerFactory entityManagerFactory;
    @Autowired JdbcTemplate jdbc;
    @Autowired EmailService emailService;
    @Autowired ImportRecovery importRecovery;

    static List<Integer> rowCounts() {
        return configuredRowCounts();
    }

    // ── Throughput ──────────────────────────────────────────────────────────

    @ParameterizedTest(name = "CSV, {0} rows")
    @MethodSource("rowCounts")
    void csvThroughput(int rows) throws Exception {
        measureImport("csv", rows, csv(prefix(), rows), "scale.csv");
    }

    @ParameterizedTest(name = "XLSX, {0} rows")
    @MethodSource("rowCounts")
    void xlsxThroughput(int rows) throws Exception {
        measureImport("xlsx", rows, xlsx(prefix(), rows), "scale.xlsx");
    }

    private void measureImport(String kind, int rows, byte[] file, String filename) throws Exception {
        RecipientList list = newList(kind + "-" + rows);
        Statistics stats = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        stats.clear();
        Duration timeout = Duration.ofMillis(Math.max(120_000, rows * 30L));

        long start = System.nanoTime();
        FileUpload done;
        long peakMb;
        try (HeapSampler heap = new HeapSampler()) {
            long uploadId = upload(list.getId(), filename, file);
            done = awaitFinishedOrStalled(uploadId, list.getId(), timeout, Duration.ofSeconds(60));
            peakMb = heap.peakMb();
        }
        double seconds = (System.nanoTime() - start) / 1e9;
        int members = members(list.getId());
        long statements = stats.getPrepareStatementCount();

        record(String.format(Locale.ROOT,
                "%-4s rows=%-7d file=%6.2fMB status=%-10s imported=%-7d seconds=%8.1f rows/s=%7.0f "
                        + "statements=%-9d stmts/row=%4.1f peakHeap=%dMB/%dMB",
                kind, rows, file.length / 1048576.0, done.getStatus(), members, seconds,
                members / Math.max(seconds, 0.001), statements, statements / (double) Math.max(members, 1),
                peakMb, HeapSampler.maxHeapMb()));

        assertThat(done.getStatus())
                .as("%s import of %d rows did not finish cleanly within %s (%d rows imported so far)",
                        kind, rows, timeout, members)
                .isEqualTo(UploadStatus.completed);
        assertThat(done.getImportedRows()).isEqualTo(rows);
        assertThat(members).isEqualTo(rows);
    }

    // ── Concurrency ─────────────────────────────────────────────────────────

    @Test
    void importPoolIsBoundedAndRefusesUploadsWhenFull() throws Exception {
        int threads = importExecutor.getCorePoolSize();
        int capacity = importExecutor.getQueueCapacity();
        int attempts = threads + capacity + 3;
        PoolSampler sampler = new PoolSampler();
        List<Long> accepted = new ArrayList<>();
        int refused = 0;
        try (sampler) {
            for (int i = 0; i < attempts; i++) {
                MvcResult r = performUpload(newList("bounded-" + i).getId(), "p.csv", csv(prefix(), CONCURRENT_ROWS));
                if (r.getResponse().getStatus() == 503) {
                    refused++;
                } else {
                    assertThat(r.getResponse().getStatus()).isEqualTo(202);
                    accepted.add(objectMapper.readTree(r.getResponse().getContentAsString()).get("uploadId").asLong());
                }
            }
            for (long id : accepted) {
                assertThat(awaitFinished(id, Duration.ofMinutes(10)).getStatus()).isEqualTo(UploadStatus.completed);
            }
        }

        record(String.format(Locale.ROOT,
                "import pool (%d threads, queue %d), %d uploads x %d rows: accepted=%d refused(503)=%d maxActive=%d maxQueued=%d",
                threads, capacity, attempts, CONCURRENT_ROWS, accepted.size(), refused,
                sampler.maxActive.get(), sampler.maxQueued.get()));
        assertThat(sampler.maxActive.get()).isLessThanOrEqualTo(threads);
        assertThat(sampler.maxQueued.get()).isLessThanOrEqualTo(capacity);
        assertThat(refused).as("uploads beyond threads + queue must be refused, not queued without limit")
                .isGreaterThanOrEqualTo(1);
    }

    @Test
    void passwordResetEmailIsNotDelayedByRunningImports() throws Exception {
        long idleDelayMs = timeEmail("idle-probe@example.test");

        int threads = importExecutor.getCorePoolSize();
        List<Long> uploadIds = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            uploadIds.add(upload(newList("busy-" + i).getId(), "b.csv", csv(prefix(), CONCURRENT_ROWS)));
        }
        awaitImportsActive(threads, Duration.ofSeconds(30));
        long busyDelayMs = timeEmail("busy-probe@example.test");
        for (long id : uploadIds) awaitFinished(id, Duration.ofMinutes(10));

        record(String.format(Locale.ROOT,
                "email password-reset delay: idle=%dms, while %d imports x %d rows run=%dms",
                idleDelayMs, threads, CONCURRENT_ROWS, busyDelayMs));
        assertThat(busyDelayMs)
                .as("emails run on their own pool now, so imports must not hold them up")
                .isLessThan(1_000);
    }

    @Test
    void twoParallelImportsOfTheSameNewAddressesBothComplete() throws Exception {
        String shared = prefix();
        byte[] file = csv(shared, CONCURRENT_ROWS);
        RecipientList listA = newList("same-a");
        RecipientList listB = newList("same-b");
        long a = upload(listA.getId(), "a.csv", file);
        long b = upload(listB.getId(), "b.csv", file);

        FileUpload doneA = awaitFinished(a, Duration.ofMinutes(10));
        FileUpload doneB = awaitFinished(b, Duration.ofMinutes(10));
        Integer recipients = jdbc.queryForObject(
                "select count(*) from recipients where email like ?", Integer.class, shared + "%");

        record(String.format(Locale.ROOT,
                "same %d new emails imported into 2 lists at once: A=%s(imported %s) B=%s(imported %s) recipients=%d",
                CONCURRENT_ROWS, doneA.getStatus(), doneA.getImportedRows(),
                doneB.getStatus(), doneB.getImportedRows(), recipients));
        assertThat(List.of(doneA.getStatus(), doneB.getStatus())).containsOnly(UploadStatus.completed);
        assertThat(members(listA.getId())).isEqualTo(CONCURRENT_ROWS);
        assertThat(members(listB.getId())).isEqualTo(CONCURRENT_ROWS);
        assertThat(recipients).isEqualTo(CONCURRENT_ROWS);
        assertThat(listRepository.findById(listB.getId()).orElseThrow().getRecipientCount()).isEqualTo(CONCURRENT_ROWS);
    }

    @Test
    void startupRecoveryFailsUploadsLeftProcessing() {
        FileUpload stuck = new FileUpload();
        stuck.setFileName("interrupted.csv");
        stuck.setStatus(UploadStatus.processing);
        stuck.setRecipientList(newList("interrupted"));
        stuck = uploadRepository.save(stuck);

        int recovered = importRecovery.failInterruptedImports();

        assertThat(recovered).isGreaterThanOrEqualTo(1);
        assertThat(uploadRepository.findById(stuck.getId()).orElseThrow().getStatus()).isEqualTo(UploadStatus.failed);
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    /** Calls EmailService on the shared pool and returns ms until the sender is actually invoked. */
    private long timeEmail(String to) throws InterruptedException {
        CountDownLatch sent = new CountDownLatch(1);
        AtomicLong sentAt = new AtomicLong();
        when(emailSender.send(eq(to), any(), any(), any(), any())).thenAnswer(inv -> {
            sentAt.set(System.nanoTime());
            sent.countDown();
            return "msg-id";
        });
        long start = System.nanoTime();
        emailService.sendPasswordResetEmail(to, "token");
        assertThat(sent.await(10, TimeUnit.MINUTES)).as("email to %s was never sent", to).isTrue();
        return (sentAt.get() - start) / 1_000_000;
    }

    /**
     * Like awaitFinished, but also gives up once no new rows have landed for {@code stall}:
     * an import whose thread died (e.g. OutOfMemoryError) never leaves 'processing'.
     */
    private FileUpload awaitFinishedOrStalled(long uploadId, long listId, Duration timeout, Duration stall)
            throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        int lastCount = -1;
        long lastChange = System.nanoTime();
        while (true) {
            FileUpload upload = uploadRepository.findById(uploadId).orElseThrow();
            if (upload.getStatus() != UploadStatus.processing || System.nanoTime() > deadline) return upload;
            int count = members(listId);
            if (count != lastCount) {
                lastCount = count;
                lastChange = System.nanoTime();
            } else if (System.nanoTime() - lastChange > stall.toNanos()) {
                System.out.println("SCALE | upload " + uploadId + " stalled at " + count
                        + " rows with no progress for " + stall.toSeconds() + "s (import thread likely died)");
                return upload;
            }
            Thread.sleep(500);
        }
    }

    private void awaitImportsActive(int count, Duration timeout) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (importExecutor.getActiveCount() < count && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertThat(importExecutor.getActiveCount()).isGreaterThanOrEqualTo(count);
    }

    private int members(long listId) {
        Integer n = jdbc.queryForObject(
                "select count(*) from recipient_list_members where recipient_list_id = ?", Integer.class, listId);
        return n == null ? 0 : n;
    }

    private static String prefix() {
        return "u" + UUID.randomUUID().toString().substring(0, 8) + "-";
    }

    private static void record(String line) throws IOException {
        System.out.println("SCALE | " + line);
        Files.createDirectories(RESULTS.getParent());
        Files.writeString(RESULTS, line + System.lineSeparator(), StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    @AfterAll
    static void separator() throws IOException {
        Files.writeString(RESULTS, "----" + System.lineSeparator(), StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    /** Samples the import pool: busiest moment and longest queue. */
    private final class PoolSampler implements AutoCloseable {
        final AtomicInteger maxActive = new AtomicInteger();
        final AtomicInteger maxQueued = new AtomicInteger();
        private volatile boolean running = true;
        private final Thread thread = new Thread(() -> {
            while (running) {
                maxActive.accumulateAndGet(importExecutor.getActiveCount(), Math::max);
                maxQueued.accumulateAndGet(importExecutor.getThreadPoolExecutor().getQueue().size(), Math::max);
                try { Thread.sleep(5); } catch (InterruptedException e) { return; }
            }
        }, "pool-sampler");

        PoolSampler() {
            thread.setDaemon(true);
            thread.start();
        }

        @Override public void close() { running = false; thread.interrupt(); }
    }
}
