package com.dbstudio.server;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = {
        "dbstudio.open-browser=false", "dbstudio.local-access-token.enabled=false",
        "dbstudio.data-directory=${java.io.tmpdir}/dbstudio-shortcut-api-${random.uuid}"
})
@AutoConfigureMockMvc(addFilters = false)
class ShortcutSettingsApiTest {
    @Autowired MockMvc http;
    @Autowired ObjectMapper mapper;

    @Test
    void persistsTheCompleteActionMapAndValidatesUnboundActions() throws Exception {
        Map<String, Object> defaults = readBindings();
        assertEquals(35, defaults.size());
        assertTrue(defaults.containsKey("editor.toInClause"));
        assertNull(defaults.get("editor.toInClause"));

        // The UI always sends every action, including unassigned actions as null.
        Map<String, Object> bindings = new LinkedHashMap<String, Object>(defaults);
        bindings.put("file.newQuery", "F9");
        saveBindings(bindings, 200);
        assertEquals(bindings, readBindings());

        bindings.put("editor.toInClause", "Mod+Alt+I");
        saveBindings(bindings, 200);
        assertEquals(bindings, readBindings());

        bindings.put("editor.toInClause", null);
        bindings.put("query.executeCurrent", null);
        saveBindings(bindings, 200);
        assertEquals(bindings, readBindings());

        // Reading old settings also strips retired actions; it must retain explicit nulls.
        bindings.put("result.exportLoaded", "F12");
        saveBindings(bindings, 200);
        bindings.remove("result.exportLoaded");
        assertEquals(bindings, readBindings());
        saveBindings(defaults, 200);
        assertEquals(defaults, readBindings());

        for (Object unknownBinding : new Object[] { null, "F9" }) {
            Map<String, Object> invalid = new LinkedHashMap<String, Object>(defaults);
            invalid.put("unknown.action", unknownBinding);
            saveBindings(invalid, 400);
            assertEquals(defaults, readBindings());
        }
        for (String invalidBinding : new String[] { "F8", "Mod+C", "I" }) {
            Map<String, Object> invalid = new LinkedHashMap<String, Object>(defaults);
            invalid.put("editor.toInClause", invalidBinding);
            saveBindings(invalid, 400);
            assertEquals(defaults, readBindings());
        }
    }

    private Map<String, Object> readBindings() throws Exception {
        String body = http.perform(get("/api/v1/settings")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String value = mapper.readTree(body).get("keyboard.shortcuts").asText();
        return mapper.readValue(value, new TypeReference<LinkedHashMap<String, Object>>() {});
    }

    private void saveBindings(Map<String, Object> bindings, int expectedStatus) throws Exception {
        Map<String, String> request = new LinkedHashMap<String, String>();
        request.put("key", "keyboard.shortcuts");
        request.put("value", mapper.copy().setSerializationInclusion(com.fasterxml.jackson.annotation.JsonInclude.Include.ALWAYS)
                .writeValueAsString(bindings));
        org.springframework.test.web.servlet.ResultActions response = http.perform(put("/api/v1/settings")
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsBytes(request)))
                .andExpect(status().is(expectedStatus));
        if (expectedStatus == 400) response.andExpect(jsonPath("$.code").value("INVALID_SETTING"));
    }
}
