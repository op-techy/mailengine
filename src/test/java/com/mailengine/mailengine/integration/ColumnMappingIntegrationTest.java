package com.mailengine.mailengine.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/** Uploads whose headers aren't email/first_name/last_name are kept and imported once the user maps them. */
class ColumnMappingIntegrationTest extends PostgresIntegrationSupport {

    private static final String ODD_CSV = "E-mail,Given Name,Surname,Notes\n"
            + "map1@example.test,Mia,One,vip\n"
            + "map2@example.test,Max,Two,\n";

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;

    private long listId;

    @BeforeEach
    void newList() {
        jdbc.update("delete from recipients where email like 'map%@example.test'");
        listId = jdbc.queryForObject("insert into recipient_lists (name) values ('Mapping') returning id", Long.class);
    }

    @Test
    void oddHeadersWaitForAMappingThenImport() throws Exception {
        long upload = upload("people.csv", ODD_CSV.getBytes(StandardCharsets.UTF_8), "text/csv");

        JsonNode status = status(upload);
        assertThat(status.get("status").asText()).isEqualTo("failed");
        assertThat(status.get("needsMapping").asBoolean()).isTrue();
        assertThat(status.get("columns")).extracting(JsonNode::asText)
                .as("in file order").containsExactly("e-mail", "given name", "surname", "notes");
        assertThat(status.get("preview").get(0).get("e-mail").asText())
                .as("the mapping screen shows a sample value per column").isEqualTo("map1@example.test");
        assertThat(members()).isZero();

        MockHttpServletResponse mapped = map(upload, Map.of("E-mail", "email", "Given Name", "first_name",
                "Surname", "last_name", "Notes", "ignore"));

        assertThat(mapped.getStatus()).isEqualTo(200);
        assertThat(json.readTree(mapped.getContentAsString()).get("imported").asInt()).isEqualTo(2);
        assertThat(members()).isEqualTo(2);
        assertThat(jdbc.queryForObject("select first_name from recipients where email = 'map1@example.test'", String.class))
                .isEqualTo("Mia");
        JsonNode after = status(upload);
        assertThat(after.get("status").asText()).isEqualTo("completed");
        assertThat(after.get("needsMapping").asBoolean()).isFalse();
        assertThat(jdbc.queryForObject("select count(*) from pending_upload_files where upload_id = ?", Integer.class, upload))
                .as("the kept file is deleted once imported").isZero();

        assertThat(map(upload, Map.of("E-mail", "email", "Given Name", "first_name", "Surname", "last_name")).getStatus())
                .as("mapping an imported upload again").isEqualTo(409);
    }

    @Test
    void fieldToColumnDirectionWorksToo() throws Exception {
        long upload = upload("people.csv", ODD_CSV.getBytes(StandardCharsets.UTF_8), "text/csv");

        MockHttpServletResponse mapped = map(upload, Map.of("email", "E-mail", "first_name", "Given Name", "last_name", "Surname"));

        assertThat(mapped.getStatus()).isEqualTo(200);
        assertThat(members()).isEqualTo(2);
    }

    @Test
    void aBadMappingIsExplainedAndTheUploadCanStillBeMapped() throws Exception {
        long upload = upload("people.csv", ODD_CSV.getBytes(StandardCharsets.UTF_8), "text/csv");

        MockHttpServletResponse unknownColumn = map(upload, Map.of("Mail", "email", "Given Name", "first_name", "Surname", "last_name"));
        MockHttpServletResponse missingField = map(upload, Map.of("E-mail", "email", "Given Name", "first_name"));
        MockHttpServletResponse twice = map(upload, Map.of("E-mail", "email", "Notes", "email",
                "Given Name", "first_name", "Surname", "last_name"));

        assertThat(unknownColumn.getStatus()).isEqualTo(400);
        assertThat(unknownColumn.getContentAsString()).contains("Mail", "e-mail");
        assertThat(missingField.getStatus()).isEqualTo(400);
        assertThat(missingField.getContentAsString()).contains("last_name");
        assertThat(twice.getStatus()).isEqualTo(400);
        assertThat(members()).isZero();
        assertThat(map(upload, Map.of("E-mail", "email", "Given Name", "first_name", "Surname", "last_name")).getStatus())
                .isEqualTo(200);
        assertThat(members()).isEqualTo(2);
    }

    @Test
    void excelFilesCanBeMappedToo() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            var sheet = wb.createSheet();
            String[][] rows = {{"Email Address", "First", "Last"}, {"map3@example.test", "Ava", "Three"}};
            for (int r = 0; r < rows.length; r++) {
                var row = sheet.createRow(r);
                for (int c = 0; c < rows[r].length; c++) row.createCell(c).setCellValue(rows[r][c]);
            }
            wb.write(out);
        }
        long upload = upload("people.xlsx", out.toByteArray(),
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        assertThat(status(upload).get("needsMapping").asBoolean()).isTrue();

        MockHttpServletResponse mapped = map(upload, Map.of("Email Address", "email", "First", "first_name", "Last", "last_name"));

        assertThat(mapped.getStatus()).isEqualTo(200);
        assertThat(members()).isEqualTo(1);
    }

    @Test
    void uploadsWithTheExpectedHeadersDoNotNeedMapping() throws Exception {
        long upload = upload("ok.csv", "email,first_name,last_name\nmap4@example.test,Ola,Four\n"
                .getBytes(StandardCharsets.UTF_8), "text/csv");

        JsonNode status = status(upload);
        assertThat(status.get("status").asText()).isEqualTo("completed");
        assertThat(status.get("needsMapping").asBoolean()).isFalse();
        assertThat(status.get("preview").get(0).get("first_name").asText()).isEqualTo("Ola");
        assertThat(map(upload, Map.of("email", "email")).getStatus()).as("nothing to map").isEqualTo(409);
    }

    @Test
    void mappingAnUnknownUploadIs404() throws Exception {
        assertThat(map(999_999L, Map.of("E-mail", "email")).getStatus()).isEqualTo(404);
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    /** Uploads a file and waits for its import, which runs on the import pool, to finish. */
    private long upload(String name, byte[] content, String type) throws Exception {
        String body = mvc.perform(multipart("/api/recipient-lists/{id}/upload", listId)
                        .file(new MockMultipartFile("file", name, type, content)).with(authentication(ADMIN)))
                .andReturn().getResponse().getContentAsString();
        long id = json.readTree(body).get("uploadId").asLong();
        for (int i = 0; i < 100 && "processing".equals(status(id).get("status").asText()); i++) {
            Thread.sleep(100);
        }
        return id;
    }

    private JsonNode status(long uploadId) throws Exception {
        return json.readTree(mvc.perform(get("/api/uploads/{id}/status", uploadId).with(authentication(ADMIN)))
                .andReturn().getResponse().getContentAsString());
    }

    private MockHttpServletResponse map(long uploadId, Map<String, String> mapping) throws Exception {
        return mvc.perform(post("/api/uploads/{id}/map", uploadId).with(authentication(ADMIN))
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("mapping", mapping))))
                .andReturn().getResponse();
    }

    private int members() {
        return jdbc.queryForObject("select count(*) from recipient_list_members where recipient_list_id = ?",
                Integer.class, listId);
    }
}
