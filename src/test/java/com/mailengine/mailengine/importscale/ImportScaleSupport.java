package com.mailengine.mailengine.importscale;

import com.mailengine.mailengine.config.ImportExecutorConfig;
import com.mailengine.mailengine.entity.FileUpload;
import com.mailengine.mailengine.entity.RecipientList;
import com.mailengine.mailengine.entity.enums.Role;
import com.mailengine.mailengine.entity.enums.UploadStatus;
import com.mailengine.mailengine.repository.FileUploadRepository;
import com.mailengine.mailengine.repository.RecipientListRepository;
import com.mailengine.mailengine.service.CompositeEmailSender;
import com.mailengine.mailengine.support.TestUsers;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.junit.jupiter.api.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.PostgreSQLContainer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

/**
 * Shared setup for the import scale tests: one Postgres container (started once per JVM),
 * the full application context with fake credentials, and the outbound email sender mocked
 * so nothing ever leaves the machine.
 *
 * <p>Uploads go through the real HTTP endpoint and the real {@code @Async} thread pool.
 */
@Tag("scale")
@SpringBootTest
@AutoConfigureMockMvc
abstract class ImportScaleSupport {

    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    static {
        POSTGRES.start();
        // Without Ryuk nothing else removes the container, so stop it when the test JVM exits
        Runtime.getRuntime().addShutdownHook(new Thread(POSTGRES::stop, "stop-postgres"));
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        r.add("spring.datasource.username", POSTGRES::getUsername);
        r.add("spring.datasource.password", POSTGRES::getPassword);
        r.add("spring.jpa.properties.hibernate.generate_statistics", () -> "true");
        // Fake values for every external service: these override anything spring-dotenv loads from .env
        r.add("jwt.secret", () -> TestUsers.SECRET);
        r.add("jwt.expiration", () -> "3600000");
        r.add("MAIL_HOST", () -> "localhost");
        r.add("MAIL_PORT", () -> "2525");
        r.add("MAIL_USERNAME", () -> "test");
        r.add("MAIL_PASSWORD", () -> "test");
        r.add("RESEND_API_KEY", () -> "re_test_dummy");
        r.add("aws.region", () -> "us-east-1");
        r.add("aws.access-key-id", () -> "test");
        r.add("aws.secret-access-key", () -> "test");
        r.add("aws.from-email", () -> "noreply@example.test");
        r.add("aws.s3.bucket", () -> "test-bucket");
        r.add("ipinfo.token", () -> "test");
        r.add("app.base-url", () -> "http://localhost:8080");
        // Production config logs Spring at DEBUG; that would only make these runs slower and noisier
        r.add("logging.level.org.springframework", () -> "WARN");
        r.add("logging.level.org.hibernate", () -> "WARN");
        r.add("logging.level.com.mailengine", () -> "WARN");
    }

    @MockitoBean CompositeEmailSender emailSender;   // the @Primary EmailSender

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired RecipientListRepository listRepository;
    @Autowired FileUploadRepository uploadRepository;
    @Autowired ThreadPoolTaskExecutor applicationTaskExecutor;   // default @Async pool (emails)
    @Autowired @Qualifier(ImportExecutorConfig.IMPORT_EXECUTOR) ThreadPoolTaskExecutor importExecutor;

    static final UsernamePasswordAuthenticationToken ADMIN;

    static {
        var admin = TestUsers.user(1L, Role.admin);
        ADMIN = new UsernamePasswordAuthenticationToken(admin, null, admin.getAuthorities());
    }

    /** Row counts to test, from -PimportRows=1000,10000 (passed through as the import.rows system property). */
    static List<Integer> configuredRowCounts() {
        return Arrays.stream(System.getProperty("import.rows", "1000").split(","))
                .map(String::trim).filter(s -> !s.isEmpty()).map(Integer::parseInt).toList();
    }

    RecipientList newList(String name) {
        RecipientList list = new RecipientList();
        list.setName(name);
        list.setRecipientCount(0);
        return listRepository.save(list);
    }

    /** CSV with {@code rows} unique addresses, prefixed so separate tests never collide. */
    static byte[] csv(String prefix, int rows) {
        StringBuilder sb = new StringBuilder(rows * 48).append("email,first_name,last_name\n");
        for (int i = 0; i < rows; i++) {
            sb.append(prefix).append(i).append("@scale.test,First").append(i).append(",Last").append(i).append('\n');
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    /** XLSX built with POI's streaming writer, so the test itself stays light on memory. */
    static byte[] xlsx(String prefix, int rows) throws IOException {
        try (SXSSFWorkbook wb = new SXSSFWorkbook(200); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("Recipients");
            Row header = sheet.createRow(0);
            header.createCell(0).setCellValue("email");
            header.createCell(1).setCellValue("first_name");
            header.createCell(2).setCellValue("last_name");
            for (int i = 0; i < rows; i++) {
                Row r = sheet.createRow(i + 1);
                r.createCell(0).setCellValue(prefix + i + "@scale.test");
                r.createCell(1).setCellValue("First" + i);
                r.createCell(2).setCellValue("Last" + i);
            }
            wb.write(out);
            wb.dispose();
            return out.toByteArray();
        }
    }

    /** Uploads through the real endpoint and returns the raw response. */
    MvcResult performUpload(long listId, String filename, byte[] content) throws Exception {
        return mvc.perform(multipart("/api/recipient-lists/{id}/upload", listId)
                        .file(new MockMultipartFile("file", filename, "application/octet-stream", content))
                        .with(authentication(ADMIN)))
                .andReturn();
    }

    /** Uploads through the real endpoint; returns the uploadId from the 202 response. */
    long upload(long listId, String filename, byte[] content) throws Exception {
        MvcResult result = performUpload(listId, filename, content);
        int status = result.getResponse().getStatus();
        if (status != 202) {
            throw new IllegalStateException("upload returned " + status + ": " + result.getResponse().getContentAsString());
        }
        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());
        return body.get("uploadId").asLong();
    }

    /** Polls until the upload leaves 'processing' or the timeout passes (then returns it still processing). */
    FileUpload awaitFinished(long uploadId, Duration timeout) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        FileUpload upload;
        do {
            upload = uploadRepository.findById(uploadId).orElseThrow();
            if (upload.getStatus() != UploadStatus.processing) return upload;
            Thread.sleep(100);
        } while (System.nanoTime() < deadline);
        return upload;
    }

    /** Samples heap usage on a daemon thread; peak() is the highest value seen. */
    static final class HeapSampler implements AutoCloseable {
        private final MemoryMXBean memory = ManagementFactory.getMemoryMXBean();
        private final AtomicLong peak = new AtomicLong();
        private final Thread thread;
        private volatile boolean running = true;

        HeapSampler() {
            System.gc();
            thread = new Thread(() -> {
                while (running) {
                    peak.accumulateAndGet(memory.getHeapMemoryUsage().getUsed(), Math::max);
                    try { Thread.sleep(20); } catch (InterruptedException e) { return; }
                }
            }, "heap-sampler");
            thread.setDaemon(true);
            thread.start();
        }

        long peakMb() { return peak.get() / (1024 * 1024); }

        static long maxHeapMb() { return Runtime.getRuntime().maxMemory() / (1024 * 1024); }

        @Override public void close() { running = false; thread.interrupt(); }
    }
}
