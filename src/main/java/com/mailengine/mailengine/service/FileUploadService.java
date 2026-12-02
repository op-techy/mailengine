package com.mailengine.mailengine.service;

import com.mailengine.mailengine.config.ImportExecutorConfig;
import com.mailengine.mailengine.entity.*;
import com.mailengine.mailengine.entity.enums.RecipientStatus;
import com.mailengine.mailengine.entity.enums.UploadStatus;
import com.mailengine.mailengine.exception.BadRequestException;
import com.mailengine.mailengine.repository.*;
import com.opencsv.CSVReader;
import com.opencsv.CSVReaderBuilder;
import jakarta.transaction.Transactional;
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

    private final FileUploadRepository fileUploadRepository;
    private final RecipientRepository recipientRepository;
    private final RecipientListRepository recipientListRepository;
    private final RecipientListMemberRepository recipientListMemberRepository;
    private final SuppressionListRepository suppressionListRepository;
    private final DataFormatter dataFormatter = new DataFormatter();

    @Async(ImportExecutorConfig.IMPORT_EXECUTOR)
    public void processImport(Long fileUploadId, byte[] fileContent, String originalFilename, Long listId) {
        try {
            String name = originalFilename == null ? "" : originalFilename.toLowerCase(Locale.ROOT);
            if (name.endsWith(".xlsx")) {
                doProcessXlsx(fileUploadId, fileContent, listId);
            } else if (name.endsWith(".xls")) {
                doProcessXls(fileUploadId, fileContent, listId);
            } else {
                doProcessCsv(fileUploadId, fileContent, listId);
            }
        } catch (RuntimeException | Error e) {
            // Anything the per-format handlers couldn't record themselves (e.g. a failure before the
            // import started, or an Error): make sure the upload doesn't stay 'processing'.
            log.error("Import of upload {} failed unexpectedly", fileUploadId, e);
            markFailed(fileUploadId);
            if (e instanceof Error error) throw error;
        }
    }

    @Transactional
    public ImportResult applyMapping(Long uploadId, Map<String, String> mapping) {
        FileUpload upload = fileUploadRepository.findById(uploadId)
                .orElseThrow(() -> new BadRequestException("Upload not found"));
        upload.setColumnMapping(new java.util.HashMap<>(mapping));
        fileUploadRepository.save(upload);
        return new ImportResult(
                upload.getTotalRows(), upload.getImportedRows(),
                upload.getSkippedRows(), upload.getDuplicateRows());
    }

    // ── Formats ─────────────────────────────────────────────────────────────

    private void doProcessCsv(Long fileUploadId, byte[] fileContent, Long listId) {
        ImportRun run = start(fileUploadId, listId);
        // Excel's "CSV UTF-8" starts with a byte-order mark; skip it so the first header reads "email"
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
            complete(run);
        } catch (Exception e) {
            log.error("CSV import failed for upload {}", fileUploadId, e);
            fail(run);
        }
    }

    /**
     * Streams the first sheet with POI's SAX reader, so memory stays flat however many rows the
     * file has (the previous WorkbookFactory approach loaded the whole sheet and ran out of heap
     * at ~100-200k rows, far below the 10 MB upload limit). Formula cells yield their cached result.
     */
    private void doProcessXlsx(Long fileUploadId, byte[] fileContent, Long listId) {
        ImportRun run = start(fileUploadId, listId);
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
            complete(run);
        } catch (Exception e) {
            log.error("Excel import failed for upload {}", fileUploadId, e);
            fail(run);
        }
    }

    /** Legacy .xls (max 65,536 rows, so loading the workbook is fine). Formulas are evaluated. */
    private void doProcessXls(Long fileUploadId, byte[] fileContent, Long listId) {
        ImportRun run = start(fileUploadId, listId);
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
            complete(run);
        } catch (Exception e) {
            log.error("Excel import failed for upload {}", fileUploadId, e);
            fail(run);
        }
    }

    // ── Rows ────────────────────────────────────────────────────────────────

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
            // Another import created this address between our lookup and insert: use theirs.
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
            // Same address added to this list concurrently (another import, or twice in parallel)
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

    private void finish(ImportRun run, UploadStatus status) {
        // Rows imported before a failure stay imported, so the count must reflect them either way
        recipientListRepository.refreshRecipientCount(run.listId);
        FileUpload upload = run.upload;
        upload.setStatus(status);
        upload.setTotalRows(run.stats.totalRows);
        upload.setImportedRows(run.stats.imported);
        upload.setSkippedRows(run.stats.skipped);
        upload.setDuplicateRows(run.stats.duplicates);
        fileUploadRepository.save(upload);
    }

    /** Last resort when an import died before or outside its own error handling. */
    private void markFailed(Long fileUploadId) {
        try {
            fileUploadRepository.findById(fileUploadId).ifPresent(upload -> {
                if (upload.getStatus() == UploadStatus.processing) {
                    upload.setStatus(UploadStatus.failed);
                    fileUploadRepository.save(upload);
                }
            });
        } catch (RuntimeException e) {
            // e.g. the app is shutting down; ImportRecovery fixes the status on the next startup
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
        private Map<String, Integer> columns = Map.of();

        ImportRun(FileUpload upload, RecipientList list, Long listId) {
            this.upload = upload;
            this.list = list;
            this.listId = listId;
        }

        void setHeaders(List<String> headers, String fileType) {
            Map<String, Integer> index = new LinkedHashMap<>();
            Map<String, Object> preview = new LinkedHashMap<>();
            for (int i = 0; i < headers.size(); i++) {
                String h = headers.get(i) == null ? "" : headers.get(i).replace("﻿", "").trim().toLowerCase(Locale.ROOT);
                index.putIfAbsent(h, i);
                preview.put(h, "");
            }
            upload.setColumnPreview(preview);
            for (String required : REQUIRED_COLUMNS) {
                if (!index.containsKey(required)) {
                    throw new BadRequestException(String.format(
                            "%s file is missing required column: '%s'. Expected columns: email, first_name, last_name",
                            fileType, required));
                }
            }
            columns = index;
        }

        /** Handles one data row; a failure is logged and counted as skipped, never fatal. */
        void row(java.util.function.IntFunction<String> valueAt) {
            stats.totalRows++;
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

    private static class ImportStats {
        int totalRows, imported, skipped, duplicates;
    }

    public record ImportResult(Integer totalRows, Integer imported, Integer skipped, Integer duplicates) {}
}
