package com.dbstudio.server;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = {
        "dbstudio.open-browser=false", "dbstudio.local-access-token.enabled=false",
        "dbstudio.data-directory=${java.io.tmpdir}/dbstudio-import-api-${random.uuid}"
})
@AutoConfigureMockMvc(addFilters = false)
class ConnectionImportApiTest {
    @Autowired MockMvc http;
    @Autowired WorkspaceRegistry workspaces;
    @Autowired ObjectMapper mapper;
    @Autowired ConnectionWorkbookService imports;

    @Test @SuppressWarnings("unchecked")
    void acceptsOptionalMultipartCredentialsAndCommitsEditedExternalDrafts() throws Exception {
        String workspace = workspaces.createCatalog("connection-import").id();
        workspaces.open(workspace, UUID.randomUUID().toString(), false);
        String endpoint = "/api/v1/workspaces/" + workspace + "/connection-imports";
        MockMultipartFile file = new MockMultipartFile("file", "data-sources.json", "application/json",
                ("{\"connections\":{\"source\":{\"provider\":\"mysql\",\"driver\":\"mysql\",\"name\":\"接口测试库\","
                        + "\"configuration\":{\"host\":\"db.internal\",\"user\":\"reader\"}}}}").getBytes(StandardCharsets.UTF_8));
        String preview = http.perform(multipart(endpoint + "/preview").file(file))
                .andExpect(status().isOk()).andExpect(jsonPath("$.rows[0].sourceFormat").value("dbeaver"))
                .andExpect(jsonPath("$.rows[0].credentialStatus").value("missing"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        http.perform(multipart(endpoint + "/preview").file(file)
                        .file(new MockMultipartFile("credentialsFile", "credentials-config.json", "application/json", new byte[] {1, 2, 3})))
                .andExpect(status().isOk()).andExpect(jsonPath("$.rows[0].credentialStatus").value("failed"));
        Map<String, Object> parsed = mapper.readValue(preview, Map.class);
        List<Map<String, Object>> rows = (List<Map<String, Object>>) parsed.get("rows");
        Map<String, Object> row = rows.get(0);
        http.perform(post(endpoint).contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsBytes(Collections.singletonMap("rows", rows))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_CONNECTION_IMPORT"));
        row.put("systemName", "接口测试系统"); row.put("environmentName", "DEV");
        row.put("password", "synthetic-session-password"); row.put("rememberPassword", false);
        http.perform(post(endpoint).contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsBytes(Collections.singletonMap("rows", rows))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.createdProfiles").value(1));
        String catalog = http.perform(get("/api/v1/connections/catalog")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(catalog.contains("接口测试库"));
        assertFalse(catalog.contains("synthetic-session-password"));
        // Existing callers still send only the file part for Excel.
        http.perform(multipart(endpoint + "/preview").file(new MockMultipartFile("file", "template.xlsx",
                        ConnectionWorkbookService.CONTENT_TYPE, imports.template())))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("EMPTY_CONNECTION_IMPORT"));
    }
}
