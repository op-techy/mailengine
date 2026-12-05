package com.mailengine.mailengine.service;

import com.mailengine.mailengine.entity.FileUpload;
import com.mailengine.mailengine.entity.Recipient;
import com.mailengine.mailengine.entity.RecipientList;
import com.mailengine.mailengine.entity.RecipientListMember;
import com.mailengine.mailengine.entity.enums.RecipientStatus;
import com.mailengine.mailengine.entity.enums.UploadStatus;
import com.mailengine.mailengine.repository.FileUploadRepository;
import com.mailengine.mailengine.repository.PendingUploadFileRepository;
import com.mailengine.mailengine.repository.RecipientListMemberRepository;
import com.mailengine.mailengine.repository.RecipientListRepository;
import com.mailengine.mailengine.repository.RecipientRepository;
import com.mailengine.mailengine.repository.SuppressionListRepository;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.dao.DataIntegrityViolationException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * Edge cases for the recipient import ({@link FileUploadService#processImport}).
 *
 * <p>Outside Spring, {@code @Async} does nothing, so the import runs synchronously on the
 * test thread. Repositories are mocks backed by an in-memory store, so the service sees
 * the rows it saved earlier in the same file, just as it would against the database.
 *
 * <p>Several tests here started life as failing "should but does not" tests that exposed a
 * defect; they now guard the fix.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class FileUploadServiceTest {

    private static final long LIST_ID = 10L;
    private static final long UPLOAD_ID = 20L;
    private static final String HEADER = "email,first_name,last_name\n";

    @Mock FileUploadRepository fileUploadRepository;
    @Mock RecipientRepository recipientRepository;
    @Mock RecipientListRepository recipientListRepository;
    @Mock RecipientListMemberRepository memberRepository;
    @Mock SuppressionListRepository suppressionRepository;
    @Mock PendingUploadFileRepository pendingUploadFileRepository;

    private FileUploadService service;
    private FileUpload upload;
    private RecipientList list;

    private final Map<String, Recipient> recipientsByEmail = new LinkedHashMap<>();
    private final Set<String> memberships = new HashSet<>();
    private final Set<String> suppressed = new HashSet<>();
    private final AtomicLong ids = new AtomicLong(100);
    /** Per-email hooks run when that recipient is saved, to simulate DB failures and races. */
    private final Map<String, Runnable> saveFailures = new HashMap<>();

    /**
     * Backs the repository mocks with an in-memory database: recipients by email, list memberships as
     * "listId:recipientId" strings, and suppressed addresses. Saving a recipient fails like the database does when an
     * email or name is longer than its VARCHAR(255) column. The mocks are lenient because this store wires every
     * repository method up front.
     */
    @BeforeEach
    void setUp() {
        service = new FileUploadService(fileUploadRepository, recipientRepository,
                recipientListRepository, memberRepository, suppressionRepository, pendingUploadFileRepository);

        list = new RecipientList();
        list.setId(LIST_ID);
        list.setName("Customers");
        list.setRecipientCount(0);

        upload = new FileUpload();
        upload.setId(UPLOAD_ID);
        upload.setStatus(UploadStatus.processing);
        upload.setRecipientList(list);

        when(fileUploadRepository.findById(UPLOAD_ID)).thenReturn(Optional.of(upload));
        when(recipientListRepository.findById(LIST_ID)).thenReturn(Optional.of(list));
        when(suppressionRepository.existsByEmail(anyString())).thenAnswer(i -> suppressed.contains(i.<String>getArgument(0)));
        when(recipientRepository.existsByEmail(anyString())).thenAnswer(i -> recipientsByEmail.containsKey(i.<String>getArgument(0)));
        when(recipientRepository.findByEmail(anyString())).thenAnswer(i -> Optional.ofNullable(recipientsByEmail.get(i.<String>getArgument(0))));
        when(recipientRepository.save(any(Recipient.class))).thenAnswer(i -> {
            Recipient r = i.getArgument(0);
            Runnable failure = saveFailures.get(r.getEmail());
            if (failure != null) failure.run();
            for (String v : new String[]{r.getEmail(), r.getFirstName(), r.getLastName()}) {
                if (v != null && v.length() > 255) {
                    throw new DataIntegrityViolationException("value too long for type character varying(255)");
                }
            }
            if (r.getId() == null) r.setId(ids.incrementAndGet());
            recipientsByEmail.put(r.getEmail(), r);
            return r;
        });
        when(recipientListRepository.refreshRecipientCount(LIST_ID)).thenAnswer(i -> {
            int count = (int) memberships.stream().filter(m -> m.startsWith(LIST_ID + ":")).count();
            list.setRecipientCount(count);
            return 1;
        });
        when(memberRepository.existsByRecipientListIdAndRecipientId(anyLong(), anyLong()))
                .thenAnswer(i -> memberships.contains(i.getArgument(0) + ":" + i.getArgument(1)));
        when(memberRepository.save(any(RecipientListMember.class))).thenAnswer(i -> {
            RecipientListMember m = i.getArgument(0);
            memberships.add(m.getId().getRecipientListId() + ":" + m.getId().getRecipientId());
            return m;
        });
    }

    // ── Headers ─────────────────────────────────────────────────────────────

    @Nested
    @DisplayName("CSV headers")
    class Headers {

        @Test
        void standardFileImportsEveryRow() {
            importCsv(HEADER + "a@x.com,Ann,Lee\nb@x.com,Bob,Ray\n");

            assertResult(UploadStatus.completed, 2, 2, 0, 0);
            assertThat(list.getRecipientCount()).isEqualTo(2);
            assertThat(recipientsByEmail.get("a@x.com").getFirstName()).isEqualTo("Ann");
        }

        @Test
        void columnsMayBeReorderedAndDifferentlyCased() {
            importCsv(" Last_Name , EMAIL ,First_Name\nLee,a@x.com,Ann\n");

            assertResult(UploadStatus.completed, 1, 1, 0, 0);
            assertThat(recipientsByEmail.get("a@x.com").getLastName()).isEqualTo("Lee");
        }

        @Test
        void extraColumnsAreIgnored() {
            importCsv("email,first_name,last_name,company,phone\na@x.com,Ann,Lee,Acme,123\n");

            assertResult(UploadStatus.completed, 1, 1, 0, 0);
        }

        @ParameterizedTest
        @ValueSource(strings = {"email,first_name\n", "first_name,last_name\n", "mail,first,last\n"})
        void missingRequiredColumnFailsWholeUpload(String header) {
            importCsv(header + "a@x.com,Ann,Lee\n");

            assertThat(upload.getStatus()).isEqualTo(UploadStatus.failed);
            assertThat(recipientsByEmail).isEmpty();
        }

        @Test
        void headerOnlyFileCompletesWithZeroRows() {
            importCsv(HEADER);

            assertResult(UploadStatus.completed, 0, 0, 0, 0);
        }

        @Test
        void emptyFileFails() {
            importCsv("");

            assertThat(upload.getStatus()).isEqualTo(UploadStatus.failed);
        }

        /** Excel's "CSV UTF-8" format adds the bytes EF BB BF at the start of the file. */
        @Test
        void acceptsUtf8BomWrittenByExcel() {
            byte[] bom = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
            byte[] body = (HEADER + "a@x.com,Ann,Lee\n").getBytes(StandardCharsets.UTF_8);
            byte[] file = new byte[bom.length + body.length];
            System.arraycopy(bom, 0, file, 0, bom.length);
            System.arraycopy(body, 0, file, bom.length, body.length);

            service.processImport(UPLOAD_ID, file, "export.csv", LIST_ID);

            assertResult(UploadStatus.completed, 1, 1, 0, 0);
            assertThat(recipientsByEmail).containsOnlyKeys("a@x.com");
        }
    }

    // ── Row contents ────────────────────────────────────────────────────────

    @Nested
    @DisplayName("CSV rows")
    class Rows {

        /** A blank line, a blank email and a whitespace email are skipped; a short row with an email still imports. */
        @Test
        void blankAndShortRowsAreSkippedNotFatal() {
            importCsv(HEADER + "\n,Ann,Lee\nb@x.com\n   ,x,y\nc@x.com,Cat,Day\n");

            assertThat(upload.getStatus()).isEqualTo(UploadStatus.completed);
            assertThat(recipientsByEmail).containsOnlyKeys("b@x.com", "c@x.com");
            assertThat(upload.getSkippedRows()).isEqualTo(3);
            assertThat(recipientsByEmail.get("b@x.com").getFirstName()).isNull();
        }

        @Test
        void quotedCommasQuotesAndLineBreaksSurvive() {
            importCsv(HEADER + "a@x.com,\"Ann, Jr.\",\"O\"\"Brien\nSecond line\"\n");

            assertThat(upload.getStatus()).isEqualTo(UploadStatus.completed);
            Recipient r = recipientsByEmail.get("a@x.com");
            assertThat(r.getFirstName()).isEqualTo("Ann, Jr.");
            assertThat(r.getLastName()).isEqualTo("O\"Brien\nSecond line");
        }

        @Test
        void emailIsTrimmedAndLowercased() {
            importCsv(HEADER + "  Ann.Lee@Example.COM  ,Ann,Lee\n");

            assertThat(recipientsByEmail).containsOnlyKeys("ann.lee@example.com");
        }

        @Test
        void nonAsciiNamesAreKept() {
            importCsv(HEADER + "z@x.com,Zoë,Ñúñez\n");

            assertThat(recipientsByEmail.get("z@x.com").getLastName()).isEqualTo("Ñúñez");
        }

        @Test
        void invalidEmailAddressesAreSkipped() {
            importCsv(HEADER + "not-an-email,A,B\nfoo@,C,D\n@bar.com,E,F\na b@x.com,G,H\nok@x.com,I,J\n");

            assertResult(UploadStatus.completed, 5, 1, 4, 0);
            assertThat(recipientsByEmail.keySet()).containsOnly("ok@x.com");
        }

        /** A 256-character email and a 256-character name don't fit the VARCHAR(255) columns. */
        @Test
        void overlongEmailOrNameIsSkippedWithoutFailingTheUpload() {
            String tooLong = "a".repeat(250) + "@x.com";
            importCsv(HEADER + "first@x.com,A,B\n" + tooLong + ",C,D\nname@x.com," + "n".repeat(256)
                    + ",E\nlast@x.com,F,G\n");

            assertResult(UploadStatus.completed, 4, 2, 2, 0);
            assertThat(recipientsByEmail).containsOnlyKeys("first@x.com", "last@x.com");
        }

        /** An unterminated quote makes the rest of the file unreadable. */
        @Test
        void listCountMatchesWhatWasImportedWhenTheFileBreaksPartway() {
            importCsv(HEADER + "one@x.com,A,B\ntwo@x.com,C,D\nthree@x.com,\"Unclosed,E\nfour@x.com,G,H\n");

            assertThat(upload.getStatus()).isEqualTo(UploadStatus.failed);
            assertThat(memberships).as("rows before the break stay imported").hasSize(2);
            assertThat(list.getRecipientCount())
                    .as("recipientCount must match the memberships that were actually created")
                    .isEqualTo(2);
            assertThat(upload.getImportedRows()).isEqualTo(2);
        }

        @Test
        void rowThatFailsInTheDatabaseIsSkippedAndTheRestImport() {
            saveFailures.put("boom@x.com", () -> {
                throw new org.springframework.dao.QueryTimeoutException("statement timeout");
            });

            importCsv(HEADER + "a@x.com,A,B\nboom@x.com,C,D\nc@x.com,E,F\n");

            assertResult(UploadStatus.completed, 3, 2, 1, 0);
            assertThat(list.getRecipientCount()).isEqualTo(2);
        }

        /** Between our lookup and our insert, a parallel import inserts the same address. */
        @Test
        void addressCreatedConcurrentlyByAnotherImportIsReusedNotFatal() {
            saveFailures.put("race@x.com", () -> {
                existingRecipient("race@x.com", RecipientStatus.active);
                throw new DataIntegrityViolationException("duplicate key value violates unique constraint");
            });

            importCsv(HEADER + "race@x.com,A,B\nnext@x.com,C,D\n");

            assertResult(UploadStatus.completed, 2, 2, 0, 0);
            assertThat(memberships).contains(LIST_ID + ":" + recipientsByEmail.get("race@x.com").getId());
        }
    }

    // ── Duplicates & exclusions ─────────────────────────────────────────────

    @Nested
    @DisplayName("Duplicates and exclusions")
    class DuplicatesAndExclusions {

        @Test
        void duplicateWithinTheSameFileIsCountedOnce() {
            importCsv(HEADER + "a@x.com,Ann,Lee\nA@X.COM,Ann,Lee\n a@x.com ,Ann,Lee\n");

            assertResult(UploadStatus.completed, 3, 1, 0, 2);
            assertThat(list.getRecipientCount()).isEqualTo(1);
        }

        @Test
        void suppressedAddressesAreSkipped() {
            suppressed.add("blocked@x.com");

            importCsv(HEADER + "Blocked@x.com,A,B\nok@x.com,C,D\n");

            assertResult(UploadStatus.completed, 2, 1, 1, 0);
            assertThat(recipientsByEmail).doesNotContainKey("blocked@x.com");
        }

        @ParameterizedTest
        @ValueSource(strings = {"unsubscribed", "bounced"})
        void existingUnsubscribedOrBouncedRecipientsAreNotReAdded(String status) {
            existingRecipient("gone@x.com", RecipientStatus.valueOf(status));

            importCsv(HEADER + "gone@x.com,A,B\n");

            assertResult(UploadStatus.completed, 1, 0, 1, 0);
            assertThat(memberships).isEmpty();
        }

        @Test
        void existingActiveRecipientIsAddedToTheListWithoutOverwritingTheirName() {
            Recipient existing = existingRecipient("known@x.com", RecipientStatus.active);
            existing.setFirstName("Original");

            importCsv(HEADER + "known@x.com,Changed,Name\n");

            assertResult(UploadStatus.completed, 1, 1, 0, 0);
            assertThat(memberships).containsExactly(LIST_ID + ":" + existing.getId());
            assertThat(existing.getFirstName()).isEqualTo("Original");
        }

        @Test
        void recipientAlreadyOnTheListIsADuplicate() {
            Recipient existing = existingRecipient("member@x.com", RecipientStatus.active);
            memberships.add(LIST_ID + ":" + existing.getId());

            importCsv(HEADER + "member@x.com,A,B\n");

            assertResult(UploadStatus.completed, 1, 0, 0, 1);
            assertThat(list.getRecipientCount()).as("recomputed from the one existing membership").isEqualTo(1);
        }

        @Test
        void reImportingTheSameFileOnlyProducesDuplicates() {
            String csv = HEADER + "a@x.com,A,B\nb@x.com,C,D\n";
            importCsv(csv);
            importCsv(csv);

            assertResult(UploadStatus.completed, 2, 0, 0, 2);
            assertThat(list.getRecipientCount()).isEqualTo(2);
        }
    }

    // ── Excel ───────────────────────────────────────────────────────────────

    @Nested
    @DisplayName("Excel")
    class Excel {

        /** The second row's first name is a numeric cell. */
        @Test
        void xlsxImportsRowsAndTreatsNumbersAsText() throws IOException {
            byte[] file = xlsx(sheet -> {
                row(sheet, 0, "Email", "First_Name", "Last_Name");
                row(sheet, 1, "a@x.com", "Ann", "Lee");
                Row r = sheet.createRow(2);
                r.createCell(0).setCellValue("b@x.com");
                r.createCell(1).setCellValue(123);
                r.createCell(2).setCellValue("Ray");
            });

            service.processImport(UPLOAD_ID, file, "List.XLSX", LIST_ID);

            assertResult(UploadStatus.completed, 2, 2, 0, 0);
            assertThat(recipientsByEmail.get("b@x.com").getFirstName()).isEqualTo("123");
        }

        @Test
        void legacyXlsAlsoWorks() throws IOException {
            Workbook wb = new HSSFWorkbook();
            Sheet sheet = wb.createSheet();
            row(sheet, 0, "email", "first_name", "last_name");
            row(sheet, 1, "a@x.com", "Ann", "Lee");

            service.processImport(UPLOAD_ID, bytes(wb), "old.xls", LIST_ID);

            assertResult(UploadStatus.completed, 1, 1, 0, 0);
        }

        /** Row 2 is never created; row 3 exists but has an empty email cell. */
        @Test
        void physicallyMissingRowsAreIgnoredButEmptyCellsAreSkipped() throws IOException {
            byte[] file = xlsx(sheet -> {
                row(sheet, 0, "email", "first_name", "last_name");
                row(sheet, 1, "a@x.com", "Ann", "Lee");
                row(sheet, 3, "", "No", "Email");
                row(sheet, 4, "b@x.com", "Bob", "Ray");
            });

            service.processImport(UPLOAD_ID, file, "list.xlsx", LIST_ID);

            assertResult(UploadStatus.completed, 3, 2, 1, 0);
        }

        @Test
        void workbookWithoutSheetsOrHeaderFails() throws IOException {
            service.processImport(UPLOAD_ID, bytes(new XSSFWorkbook()), "empty.xlsx", LIST_ID);
            assertThat(upload.getStatus()).isEqualTo(UploadStatus.failed);

            upload.setStatus(UploadStatus.processing);
            service.processImport(UPLOAD_ID, xlsx(sheet -> { }), "noheader.xlsx", LIST_ID);
            assertThat(upload.getStatus()).isEqualTo(UploadStatus.failed);
        }

        @Test
        void excelBytesUploadedWithCsvNameFail() throws IOException {
            byte[] file = xlsx(sheet -> row(sheet, 0, "email", "first_name", "last_name"));

            service.processImport(UPLOAD_ID, file, "list.csv", LIST_ID);

            assertThat(upload.getStatus()).isEqualTo(UploadStatus.failed);
            assertThat(recipientsByEmail).isEmpty();
        }

        @Test
        void corruptExcelFails() {
            service.processImport(UPLOAD_ID, "not a zip".getBytes(StandardCharsets.UTF_8), "bad.xlsx", LIST_ID);

            assertThat(upload.getStatus()).isEqualTo(UploadStatus.failed);
        }

        @Test
        void unevaluatedFormulaCellIsSkippedNotImportedAsText() throws IOException {
            byte[] file = xlsx(sheet -> {
                row(sheet, 0, "email", "first_name", "last_name", "user");
                Row r = sheet.createRow(1);
                r.createCell(0).setCellFormula("CONCATENATE(D2,\"@x.com\")");
                r.createCell(1).setCellValue("Ann");
                r.createCell(2).setCellValue("Lee");
                r.createCell(3).setCellValue("ann");
            });

            service.processImport(UPLOAD_ID, file, "formula.xlsx", LIST_ID);

            assertResult(UploadStatus.completed, 1, 0, 1, 0);
            assertThat(recipientsByEmail).isEmpty();
        }

        /** Excel stores a formula's last result alongside it; POI does the same when it evaluates the formula. */
        @Test
        void formulaWithCachedResultImportsTheResult() throws IOException {
            byte[] file = xlsx(sheet -> {
                row(sheet, 0, "email", "first_name", "last_name", "user");
                Row r = sheet.createRow(1);
                r.createCell(0).setCellFormula("CONCATENATE(D2,\"@x.com\")");
                r.createCell(1).setCellValue("Ann");
                r.createCell(2).setCellValue("Lee");
                r.createCell(3).setCellValue("ann");
                sheet.getWorkbook().getCreationHelper().createFormulaEvaluator().evaluateFormulaCell(r.getCell(0));
            });

            service.processImport(UPLOAD_ID, file, "formula.xlsx", LIST_ID);

            assertThat(recipientsByEmail).containsOnlyKeys("ann@x.com");
        }

        @Test
        void legacyXlsFormulasAreEvaluated() throws IOException {
            Workbook wb = new HSSFWorkbook();
            Sheet sheet = wb.createSheet();
            row(sheet, 0, "email", "first_name", "last_name", "user");
            Row r = sheet.createRow(1);
            r.createCell(0).setCellFormula("CONCATENATE(D2,\"@x.com\")");
            r.createCell(1).setCellValue("Ann");
            r.createCell(2).setCellValue("Lee");
            r.createCell(3).setCellValue("ann");

            service.processImport(UPLOAD_ID, bytes(wb), "old.xls", LIST_ID);

            assertThat(recipientsByEmail).containsOnlyKeys("ann@x.com");
        }

        @Test
        void largeXlsxIsStreamedRowByRow() throws IOException {
            byte[] file = xlsx(sheet -> {
                row(sheet, 0, "email", "first_name", "last_name");
                for (int i = 1; i <= 5_000; i++) row(sheet, i, "user" + i + "@x.com", "F" + i, "L" + i);
            });

            service.processImport(UPLOAD_ID, file, "big.xlsx", LIST_ID);

            assertResult(UploadStatus.completed, 5_000, 5_000, 0, 0);
            assertThat(list.getRecipientCount()).isEqualTo(5_000);
        }
    }

    // ── Failures outside the row loop ───────────────────────────────────────

    @Nested
    @DisplayName("Failures outside the rows")
    class Failures {

        @Test
        void failureBeforeTheImportStartsMarksTheUploadFailed() {
            when(recipientListRepository.findById(LIST_ID))
                    .thenThrow(new IllegalStateException("EntityManagerFactory is closed"));

            importCsv(HEADER + "a@x.com,A,B\n");

            assertThat(upload.getStatus()).as("must not stay 'processing'").isEqualTo(UploadStatus.failed);
        }

        @Test
        void errorDuringTheImportMarksTheUploadFailedAndIsRethrown() {
            when(recipientListRepository.findById(LIST_ID)).thenThrow(new OutOfMemoryError("Java heap space"));

            assertThatThrownBy(() -> importCsv(HEADER + "a@x.com,A,B\n")).isInstanceOf(OutOfMemoryError.class);
            assertThat(upload.getStatus()).isEqualTo(UploadStatus.failed);
        }
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private void importCsv(String csv) {
        upload.setStatus(UploadStatus.processing);
        service.processImport(UPLOAD_ID, csv.getBytes(StandardCharsets.UTF_8), "list.csv", LIST_ID);
    }

    private void assertResult(UploadStatus status, int total, int imported, int skipped, int duplicates) {
        assertThat(upload.getStatus()).isEqualTo(status);
        assertThat(List.of(upload.getTotalRows(), upload.getImportedRows(), upload.getSkippedRows(), upload.getDuplicateRows()))
                .as("[total, imported, skipped, duplicates]")
                .containsExactly(total, imported, skipped, duplicates);
    }

    private Recipient existingRecipient(String email, RecipientStatus status) {
        Recipient r = new Recipient();
        r.setId(ids.incrementAndGet());
        r.setEmail(email);
        r.setStatus(status);
        recipientsByEmail.put(email, r);
        return r;
    }

    private static byte[] xlsx(Consumer<Sheet> fill) throws IOException {
        Workbook wb = new XSSFWorkbook();
        fill.accept(wb.createSheet("Recipients"));
        return bytes(wb);
    }

    private static byte[] bytes(Workbook wb) throws IOException {
        try (wb; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            wb.write(out);
            return out.toByteArray();
        }
    }

    private static void row(Sheet sheet, int index, String... values) {
        Row r = sheet.createRow(index);
        for (int i = 0; i < values.length; i++) {
            r.createCell(i).setCellValue(values[i]);
        }
    }
}
