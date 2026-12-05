package com.mailengine.mailengine.service;

import com.mailengine.mailengine.config.ImportExecutorConfig;
import com.mailengine.mailengine.entity.*;
import com.mailengine.mailengine.entity.enums.RecipientStatus;
import com.mailengine.mailengine.entity.enums.UploadStatus;
import com.mailengine.mailengine.exception.BadRequestException;
import com.mailengine.mailengine.exception.ConflictException;
import com.mailengine.mailengine.exception.ResourceNotFoundException;
import com.mailengine.mailengine.repository.*;
import com.opencsv.CSVReader;
import com.opencsv.CSVReaderBuilder;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellReference;
import org.apache.poi.util.XMLHelper;
import org.apache.poi.xssf.eventusermodel.ReadOnlySharedStringsTable;
import org.apache.poi.xssf.eventusermodel.XSSFReader;
import org.apache.poi.xssf.eventusermodel.XSSFSheetXMLHandler;
import org.apache.poi.xssf.usermodel.XSSFComment;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.xml.sax.InputSource;
import org.xml.sax.XMLReader;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.regex.Pattern;

/**
 * Imports recipients from CSV / XLSX / XLS uploads into a recipient list.
 *
 * <p>Runs on the dedicated {@link ImportExecutorConfig#IMPORT_EXECUTOR} pool. Each row is handled
 * on its own: a bad or failing row is skipped and counted, and never aborts the rest of the file.
 * Whatever happens, the upload ends as 'completed' or 'failed' (never stuck in 'processing'), and
 * the list's recipient_count is recomputed from the memberships that actually exist.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class FileUploadService {

    /** Same limit as the recipients / names columns (VARCHAR(255)). */
    private static final int MAX_FIELD_LENGTH = 255;

    /**
     * Pragmatic address check: one '@', a local part of the characters RFC 5322 allows unquoted, and a
     * dotted domain ending in a 2+ letter TLD. Rejects things like "not-an-email", "foo@", "a b@x.com"
     * and unevaluated formula text.
     */
    private static final Pattern EMAIL = Pattern.compile(
            "^[A-Za-z0-9.!#$%&'*+/=?^_`{|}~-]+@[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?"
                    + "(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?)*\\.[A-Za-z]{2,}$");

    private static final List<String> REQUIRED_COLUMNS = List.of("email", "first_name", "last_name");

    /** Mapping values that mean "don't import this column". */
    private static final Set<String> IGNORE = Set.of("", "ignore", "skip", "none");

    /** Longest value shown per column in the upload preview. */
    private static final int PREVIEW_LENGTH = 100;

    private final FileUploadRepository fileUploadRepository;
    private final RecipientRepository recipientRepository;
    private final RecipientListRepository recipientListRepository;
    private final RecipientListMemberRepository recipientListMemberRepository;
    private final SuppressionListRepository suppressionListRepository;
    private final PendingUploadFileRepository pendingUploadFileRepository;
    private final DataFormatter dataFormatter = new DataFormatter();

    /** Mapped imports run on the same bounded pool as uploads (see {@link #applyMapping}). */
    @Autowired
    @Qualifier(ImportExecutorConfig.IMPORT_EXECUTOR)
    private AsyncTaskExecutor importExecutor;

    @Async(ImportExecutorConfig.IMPORT_EXECUTOR)
    public void processImport(Long fileUploadId, byte[] fileContent, String originalFilename, Long listId) {
        runImport(fileUploadId, fileContent, originalFilename, listId, null, null);
    }

    /**
     * Imports a file into the list. {@code fieldToColumn} (email/first_name/last_name -> file column) is given
     * when the user mapped the columns; without it the file's headers must be those names. A file whose headers
     * don't match is kept for {@link #applyMapping}. Returns the run, or null if it could not even start.
     *
     * <p>A failure the per-format handlers couldn't record themselves (one before the import started, or an
     * Error) marks the upload failed, so it doesn't stay 'processing'.
     */
    private ImportRun runImport(Long fileUploadId, byte[] fileContent, String originalFilename, Long listId,
                                Map<String, String> fieldToColumn, Map<String, String> requestedMapping) {
        try {
            ImportRun run = start(fileUploadId, listId);
            run.fieldToColumn = fieldToColumn;
            if (requestedMapping != null) run.upload.setColumnMapping(new LinkedHashMap<>(requestedMapping));
            String name = originalFilename == null ? "" : originalFilename.toLowerCase(Locale.ROOT);
            if (name.endsWith(".xlsx")) {
                doProcessXlsx(run, fileContent);
            } else if (name.endsWith(".xls")) {
                doProcessXls(run, fileContent);
            } else {
                doProcessCsv(run, fileContent);
            }
            if (run.needsMapping) keepForMapping(fileUploadId, originalFilename, fileContent);
            return run;
        } catch (RuntimeException | Error e) {
            log.error("Import of upload {} failed unexpectedly", fileUploadId, e);
            markFailed(fileUploadId);
            if (e instanceof Error error) throw error;
            return null;
        }
    }

    private void keepForMapping(Long fileUploadId, String fileName, byte[] content) {
        try {
            pendingUploadFileRepository.save(new PendingUploadFile(fileUploadId, fileName, content));
            log.info("Upload {} needs its columns mapped; file kept until then", fileUploadId);
        } catch (RuntimeException e) {
            log.error("Could not keep the file of upload {} for column mapping", fileUploadId, e);
        }
    }

    /**
     * Imports an upload whose headers didn't match, using the user's column mapping. Accepts
     * {@code {"E-mail": "email", ...}} (file column -> field) or {@code {"email": "E-mail", ...}} (field -> file
     * column); a column mapped to "" or "ignore" is left out. Runs on the import pool and waits for the result.
     * When the pool and its queue are full the upload is marked failed and the rejection is rethrown.
     */
    public ImportResult applyMapping(Long uploadId, Map<String, String> mapping) {
        FileUpload upload = fileUploadRepository.findById(uploadId)
                .orElseThrow(() -> new ResourceNotFoundException("Upload not found"));
        PendingUploadFile file = pendingUploadFileRepository.findById(uploadId).orElseThrow(() ->
                upload.getStatus() == UploadStatus.completed
                        ? new ConflictException("This upload has already been imported")
                        : new BadRequestException("This upload has no file waiting for column mapping. Upload the file again."));
        Set<String> columns = upload.getColumnPreview() == null ? Set.of() : upload.getColumnPreview().keySet();
        Map<String, String> fieldToColumn = toFieldToColumn(mapping, columns);
        Long listId = upload.getRecipientList().getId();

        if (fileUploadRepository.claim(uploadId, UploadStatus.failed, UploadStatus.processing) == 0) {
            throw new ConflictException("This upload is already being imported");
        }
        Future<ImportRun> result;
        try {
            result = importExecutor.submit(() ->
                    runImport(uploadId, file.getContent(), file.getFileName(), listId, fieldToColumn, mapping));
        } catch (RuntimeException busy) {
            fileUploadRepository.claim(uploadId, UploadStatus.processing, UploadStatus.failed);
            throw busy;
        }
        ImportRun run;
        try {
            run = result.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while importing upload " + uploadId, e);
        } catch (ExecutionException e) {
            throw new IllegalStateException("Import of upload " + uploadId + " failed", e.getCause());
        }
        if (run != null && run.upload.getStatus() == UploadStatus.completed) {
            pendingUploadFileRepository.deleteById(uploadId);
        }
        FileUpload done = fileUploadRepository.findById(uploadId).orElseThrow();
        return new ImportResult(done.getTotalRows(), done.getImportedRows(), done.getSkippedRows(), done.getDuplicateRows());
    }

    /** Turns the user's mapping into field -> normalized file column, or explains what's wrong with it. */
    private static Map<String, String> toFieldToColumn(Map<String, String> mapping, Set<String> columns) {
        Map<String, String> fieldToColumn = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : mapping.entrySet()) {
            String key = normalizeHeader(entry.getKey());
            String value = normalizeHeader(entry.getValue());
            String field;
            String column;
            if (columns.contains(key) && (REQUIRED_COLUMNS.contains(value) || IGNORE.contains(value))) {
                field = value;
                column = key;
            } else if (REQUIRED_COLUMNS.contains(key) && (columns.contains(value) || IGNORE.contains(value))) {
                field = key;
                column = value;
            } else {
                throw new BadRequestException(String.format(
                        "Cannot map '%s' to '%s'. Columns in the file: %s. Fields: %s",
                        entry.getKey(), entry.getValue(), String.join(", ", columns), String.join(", ", REQUIRED_COLUMNS)));
            }
            if (IGNORE.contains(field) || IGNORE.contains(column)) continue;
            if (fieldToColumn.putIfAbsent(field, column) != null) {
                throw new BadRequestException("More than one column is mapped to '" + field + "'");
            }
        }
        List<String> missing = REQUIRED_COLUMNS.stream()
                .filter(f -> !fieldToColumn.containsKey(f) && !columns.contains(f)).toList();
        if (!missing.isEmpty()) {
            throw new BadRequestException("Map a column to each of: " + String.join(", ", missing));
        }
        return fieldToColumn;
    }

    private static String normalizeHeader(String header) {
        return header == null ? "" : header.replace("\uFEFF", "").trim().toLowerCase(Locale.ROOT);
    }

    // ── Formats ─────────────────────────────────────────────────────────────

    /** A CSV file. Excel's "CSV UTF-8" starts with a byte-order mark, skipped so the first header reads "email". */
    private void doProcessCsv(ImportRun run, byte[] fileContent) {
        int offset = hasUtf8Bom(fileContent) ? 3 : 0;
        try (CSVReader reader = new CSVReaderBuilder(new InputStreamReader(
                new ByteArrayInputStream(fileContent, offset, fileContent.length - offset),
                StandardCharsets.UTF_8)).build()) {

            String[] headers = reader.readNext();
            if (headers == null) throw new IllegalArgumentException("CSV file is empty");
            run.setHeaders(Arrays.asList(headers), "CSV");

            String[] next;
            while ((next = reader.readNext()) != null) {
                String[] row = next;
                run.row(i -> i < row.length ? row[i] : null);
            }
            end(run);
        } catch (Exception e) {
            failed(run, e, "CSV");
        }
    }

    /**
     * Streams the first sheet with POI's SAX reader, so memory stays flat however many rows the
     * file has (the previous WorkbookFactory approach loaded the whole sheet and ran out of heap
     * at ~100-200k rows, far below the 10 MB upload limit). Formula cells yield their cached result.
     */
    private void doProcessXlsx(ImportRun run, byte[] fileContent) {
        try (OPCPackage pkg = OPCPackage.open(new ByteArrayInputStream(fileContent))) {
            XSSFReader reader = new XSSFReader(pkg);
            Iterator<InputStream> sheets = reader.getSheetsData();
            if (!sheets.hasNext()) throw new IllegalArgumentException("No sheets found in Excel file");

            SheetRowCollector collector = new SheetRowCollector(run);
            try (InputStream sheet = sheets.next()) {
                XMLReader parser = XMLHelper.newXMLReader();
                parser.setContentHandler(new XSSFSheetXMLHandler(
                        reader.getStylesTable(), new ReadOnlySharedStringsTable(pkg), collector, dataFormatter, false));
                parser.parse(new InputSource(sheet));
            }
            if (!collector.headerSeen) throw new IllegalArgumentException("Excel file has no header row");
            end(run);
        } catch (Exception e) {
            failed(run, e, "Excel");
        }
    }

    /** Legacy .xls (max 65,536 rows, so loading the workbook is fine). Formulas are evaluated. */
    private void doProcessXls(ImportRun run, byte[] fileContent) {
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(fileContent))) {
            if (wb.getNumberOfSheets() == 0) throw new IllegalArgumentException("No sheets found in Excel file");
            Sheet sheet = wb.getSheetAt(0);
            Row headerRow = sheet.getRow(0);
            if (headerRow == null) throw new IllegalArgumentException("Excel file has no header row");
            FormulaEvaluator evaluator = wb.getCreationHelper().createFormulaEvaluator();

            List<String> headers = new ArrayList<>();
            for (int c = 0; c < headerRow.getLastCellNum(); c++) {
                Cell cell = headerRow.getCell(c);
                headers.add(cell == null ? "" : dataFormatter.formatCellValue(cell));
            }
            run.setHeaders(headers, "Excel");

            for (int i = 1; i <= sheet.getLastRowNum(); i++) {
                Row row = sheet.getRow(i);
                if (row == null) continue;
                run.row(col -> {
                    Cell cell = row.getCell(col);
                    return cell == null ? null : dataFormatter.formatCellValue(cell, evaluator);
                });
            }
            end(run);
        } catch (Exception e) {
            failed(run, e, "Excel");
        }
    }

    // ── Rows ────────────────────────────────────────────────────────────────

    /**
     * Imports one row, or counts it as skipped (no or invalid email, a name too long, a suppressed address) or as
     * a duplicate. If another import creates the same address between the lookup and the insert, theirs is used.
     */
    private void processRow(ImportRun run, String email, String firstName, String lastName) {
        ImportStats stats = run.stats;
        if (email == null || email.isBlank()) {
            stats.skipped++;
            return;
        }
        String normalizedEmail = email.trim().toLowerCase(Locale.ROOT);
        if (normalizedEmail.length() > MAX_FIELD_LENGTH || !EMAIL.matcher(normalizedEmail).matches()) {
            log.debug("Skipping invalid email '{}'", normalizedEmail);
            stats.skipped++;
            return;
        }
        if (tooLong(firstName) || tooLong(lastName)) {
            log.debug("Skipping {}: name longer than {} characters", normalizedEmail, MAX_FIELD_LENGTH);
            stats.skipped++;
            return;
        }
        if (suppressionListRepository.existsByEmail(normalizedEmail)) {
            stats.skipped++;
            return;
        }

        Optional<Recipient> existing = recipientRepository.findByEmail(normalizedEmail);
        if (existing.isPresent()) {
            addExisting(run, existing.get());
            return;
        }

        Recipient recipient = new Recipient();
        recipient.setEmail(normalizedEmail);
        recipient.setFirstName(firstName);
        recipient.setLastName(lastName);
        recipient.setStatus(RecipientStatus.active);
        try {
            recipientRepository.save(recipient);
        } catch (DataIntegrityViolationException race) {
            Recipient created = recipientRepository.findByEmail(normalizedEmail).orElseThrow(() -> race);
            addExisting(run, created);
            return;
        }
        addMembership(run, recipient);
    }

    private void addExisting(ImportRun run, Recipient existing) {
        if (existing.getStatus() == RecipientStatus.unsubscribed || existing.getStatus() == RecipientStatus.bounced) {
            run.stats.skipped++;
        } else if (recipientListMemberRepository.existsByRecipientListIdAndRecipientId(run.listId, existing.getId())) {
            run.stats.duplicates++;
        } else {
            addMembership(run, existing);
        }
    }

    /** Adds the recipient to the list; one already added concurrently (by another import, say) is a duplicate. */
    private void addMembership(ImportRun run, Recipient recipient) {
        RecipientListMemberId memberId = new RecipientListMemberId();
        memberId.setRecipientListId(run.listId);
        memberId.setRecipientId(recipient.getId());
        RecipientListMember member = new RecipientListMember();
        member.setId(memberId);
        member.setRecipientList(run.list);
        member.setRecipient(recipient);
        try {
            recipientListMemberRepository.save(member);
            run.stats.imported++;
        } catch (DataIntegrityViolationException alreadyMember) {
            run.stats.duplicates++;
        }
    }

    private static boolean tooLong(String value) {
        return value != null && value.length() > MAX_FIELD_LENGTH;
    }

    // ── Lifecycle ───────────────────────────────────────────────────────────

    private ImportRun start(Long fileUploadId, Long listId) {
        FileUpload upload = fileUploadRepository.findById(fileUploadId)
                .orElseThrow(() -> new IllegalStateException("Upload " + fileUploadId + " not found"));
        RecipientList list = recipientListRepository.findById(listId)
                .orElseThrow(() -> new IllegalStateException("Recipient list " + listId + " not found"));
        return new ImportRun(upload, list, listId);
    }

    private void complete(ImportRun run) {
        finish(run, UploadStatus.completed);
        log.info("Upload {} completed: total={}, imported={}, skipped={}, duplicates={}", run.upload.getId(),
                run.stats.totalRows, run.stats.imported, run.stats.skipped, run.stats.duplicates);
    }

    private void fail(ImportRun run) {
        finish(run, UploadStatus.failed);
    }

    /** End of the file: a file whose columns still need mapping is 'failed' until the user maps them. */
    private void end(ImportRun run) {
        if (run.needsMapping) fail(run);
        else complete(run);
    }

    /**
     * A reader stopped with an exception. {@link StopReading} isn't a failure: it ends reading after the first row
     * of a file that needs mapping, once the preview is filled.
     */
    private void failed(ImportRun run, Exception e, String fileType) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof StopReading) {
                end(run);
                return;
            }
        }
        log.error("{} import failed for upload {}", fileType, run.upload.getId(), e);
        fail(run);
    }

    /** Records the outcome. Rows imported before a failure stay imported, so the list's count is refreshed too. */
    private void finish(ImportRun run, UploadStatus status) {
        recipientListRepository.refreshRecipientCount(run.listId);
        FileUpload upload = run.upload;
        upload.setStatus(status);
        upload.setTotalRows(run.stats.totalRows);
        upload.setImportedRows(run.stats.imported);
        upload.setSkippedRows(run.stats.skipped);
        upload.setDuplicateRows(run.stats.duplicates);
        fileUploadRepository.save(upload);
    }

    /**
     * Last resort when an import died before or outside its own error handling. If even this fails (the app is
     * shutting down, say), ImportRecovery fixes the status on the next startup.
     */
    private void markFailed(Long fileUploadId) {
        try {
            fileUploadRepository.findById(fileUploadId).ifPresent(upload -> {
                if (upload.getStatus() == UploadStatus.processing) {
                    upload.setStatus(UploadStatus.failed);
                    fileUploadRepository.save(upload);
                }
            });
        } catch (RuntimeException e) {
            log.error("Could not mark upload {} as failed", fileUploadId, e);
        }
    }

    private static boolean hasUtf8Bom(byte[] content) {
        return content.length >= 3
                && content[0] == (byte) 0xEF && content[1] == (byte) 0xBB && content[2] == (byte) 0xBF;
    }

    // ── Per-import state ────────────────────────────────────────────────────

    private final class ImportRun {
        final FileUpload upload;
        final RecipientList list;
        final Long listId;
        final ImportStats stats = new ImportStats();
        /** email/first_name/last_name -> normalized file column, when the user mapped the columns. */
        Map<String, String> fieldToColumn;
        /** The headers don't contain email/first_name/last_name and no mapping was given. */
        boolean needsMapping;
        private Map<String, Integer> columns = Map.of();
        private List<String> headerNames = List.of();

        ImportRun(FileUpload upload, RecipientList list, Long listId) {
            this.upload = upload;
            this.list = list;
            this.listId = listId;
        }

        void setHeaders(List<String> headers, String fileType) {
            Map<String, Integer> index = new LinkedHashMap<>();
            Map<String, Object> preview = new LinkedHashMap<>();
            List<String> names = new ArrayList<>();
            for (int i = 0; i < headers.size(); i++) {
                String h = normalizeHeader(headers.get(i));
                index.putIfAbsent(h, i);
                preview.putIfAbsent(h, "");
                names.add(h);
            }
            upload.setColumnPreview(preview);
            headerNames = names;
            if (fieldToColumn != null) {
                for (Map.Entry<String, String> mapped : fieldToColumn.entrySet()) {
                    Integer column = index.get(mapped.getValue());
                    if (column == null) {
                        throw new BadRequestException("Column '" + mapped.getValue() + "' is not in the file");
                    }
                    index.put(mapped.getKey(), column);
                }
            }
            List<String> missing = REQUIRED_COLUMNS.stream().filter(r -> !index.containsKey(r)).toList();
            if (!missing.isEmpty()) {
                if (fieldToColumn != null) {
                    throw new BadRequestException("Map a column to each of: " + String.join(", ", missing));
                }
                log.info("{} upload {} is missing column(s) {}: waiting for a column mapping",
                        fileType, upload.getId(), missing);
                needsMapping = true;
            }
            columns = index;
        }

        /** Shows the first data row's values next to each header, for the column-mapping screen. */
        private void fillPreview(java.util.function.IntFunction<String> valueAt) {
            Map<String, Object> preview = new LinkedHashMap<>();
            for (int i = 0; i < headerNames.size(); i++) {
                String v = valueAt.apply(i);
                v = v == null ? "" : v.trim();
                preview.putIfAbsent(headerNames.get(i), v.length() > PREVIEW_LENGTH ? v.substring(0, PREVIEW_LENGTH) : v);
            }
            upload.setColumnPreview(preview);
        }

        /**
         * Handles one data row; a failure is logged and counted as skipped, never fatal. Nothing is imported from a
         * file whose columns need mapping: its first row fills the preview and reading stops.
         */
        void row(java.util.function.IntFunction<String> valueAt) {
            if (needsMapping) {
                fillPreview(valueAt);
                throw StopReading.INSTANCE;
            }
            stats.totalRows++;
            if (stats.totalRows == 1) fillPreview(valueAt);
            String email = value(valueAt, "email");
            try {
                processRow(this, email, value(valueAt, "first_name"), value(valueAt, "last_name"));
            } catch (RuntimeException e) {
                log.warn("Skipping row {} ({}) of upload {}: {}", stats.totalRows, email, upload.getId(), e.getMessage());
                stats.skipped++;
            }
        }

        private String value(java.util.function.IntFunction<String> valueAt, String column) {
            String v = valueAt.apply(columns.get(column));
            if (v == null) return null;
            v = v.trim();
            return v.isEmpty() ? null : v;
        }
    }

    /** Collects SAX cell events into rows; row 0 is the header. */
    private static final class SheetRowCollector implements XSSFSheetXMLHandler.SheetContentsHandler {
        private final ImportRun run;
        private final Map<Integer, String> cells = new HashMap<>();
        private int nextColumn;
        boolean headerSeen;

        SheetRowCollector(ImportRun run) {
            this.run = run;
        }

        @Override
        public void startRow(int rowNum) {
            cells.clear();
            nextColumn = 0;
        }

        @Override
        public void cell(String cellReference, String formattedValue, XSSFComment comment) {
            int col = cellReference == null ? nextColumn : new CellReference(cellReference).getCol();
            cells.put(col, formattedValue);
            nextColumn = col + 1;
        }

        @Override
        public void endRow(int rowNum) {
            if (rowNum == 0) {
                int width = cells.keySet().stream().mapToInt(Integer::intValue).max().orElse(-1) + 1;
                List<String> headers = new ArrayList<>();
                for (int c = 0; c < width; c++) headers.add(cells.get(c));
                run.setHeaders(headers, "Excel");
                headerSeen = true;
            } else if (!headerSeen) {
                throw new IllegalArgumentException("Excel file has no header row");
            } else {
                Map<Integer, String> snapshot = new HashMap<>(cells);
                run.row(snapshot::get);
            }
        }
    }

    /** Stops reading a file once its preview row is read, when its columns need mapping first. */
    private static final class StopReading extends RuntimeException {
        static final StopReading INSTANCE = new StopReading();

        private StopReading() {
            super("columns need mapping", null, false, false);
        }
    }

    private static class ImportStats {
        int totalRows, imported, skipped, duplicates;
    }

    public record ImportResult(Integer totalRows, Integer imported, Integer skipped, Integer duplicates) {}
}
