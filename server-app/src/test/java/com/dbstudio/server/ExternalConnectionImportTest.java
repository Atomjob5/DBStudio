package com.dbstudio.server;

import static org.junit.jupiter.api.Assertions.*;

import com.dbstudio.desktop.ProviderRegistry;
import com.dbstudio.desktop.persistence.AppDatabase;
import com.dbstudio.desktop.persistence.ConnectionCatalogRepository;
import com.dbstudio.desktop.persistence.ConnectionProfileRepository;
import com.dbstudio.desktop.security.MemorySecretStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;

class ExternalConnectionImportTest {
    @TempDir Path directory;
    private AppDatabase database;
    private ConnectionProfileRepository profiles;
    private ConnectionCatalogRepository catalog;
    private MemorySecretStore secrets;
    private ConnectionWorkbookService service;
    // Synthetic fixture: openssl AES-128-CBC, IV 000102...0f, DBeaver's default key.
    private static final String CREDENTIALS = "AAECAwQFBgcICQoLDA0ODzJXNgiLh5bz+vG47d41Ia5eu9wQ1brLAo6mdQjRpWmNBFPmXK/dp8ZLuBp6BeqIA1kzOLot1+aJeKl177pDE345MvR84qVVfCmDoBG5RnOSrk9jPPcG55GFvr3r2vXtAvVHQNp1R2RD+g5J4u0Vp6FmA0d03n/HC8ZSaaEhuVDL149LCq6URp+4iGDrnz14dg==";

    @BeforeEach void setUp() throws Exception {
        database = new AppDatabase(directory);
        profiles = new ConnectionProfileRepository(database, new ObjectMapper());
        catalog = new ConnectionCatalogRepository(database);
        secrets = new MemorySecretStore();
        service = new ConnectionWorkbookService(database, new ProviderRegistry(), profiles, catalog, secrets);
    }
    @AfterEach void tearDown() throws Exception { secrets.close(); database.close(); }

    @Test void decryptsPublishedNavicatVectorsIncludingLegacyPartialBlock() throws Exception {
        // Published vectors from HyperSine/how-does-navicat-encrypt-password README.
        assertEquals("This is a test", ConnectionImportCredentials.navicat("B75D320B6211468D63EB3B67C9E85933", false));
        assertEquals("This is a test", ConnectionImportCredentials.navicat("0EA71F51DD37BFB60CCBA219BE3A", true));
        assertThrows(Exception.class, () -> ConnectionImportCredentials.navicat("not-hex", false));
    }

    @Test void importsNavicatWithoutCreatingCatalogUntilCommitAndStoresRecoveredPasswordInKeychain() throws Exception {
        int systemCount = catalog.systems().size();
        Map<String, Object> row = one(ncx("1.4", "ConnType=\"MYSQL\" ConnectionName=\"订单库\" Host=\"db.internal\" Port=\"3307\" UserName=\"orders\" Password=\"B75D320B6211468D63EB3B67C9E85933\""));
        assertEquals("", row.get("systemName"));
        assertEquals("navicat", row.get("sourceFormat"));
        assertEquals("mysql", row.get("providerId"));
        assertEquals("This is a test", row.get("password"));
        assertEquals(true, row.get("rememberPassword"));
        assertEquals(false, row.get("createsSystem"));
        assertEquals(systemCount, catalog.systems().size());
        assertTrue(profiles.findAll().isEmpty());
        assertThrows(ApiException.class, () -> service.commit(Collections.singletonList(row)));
        classify(row);
        service.commit(Collections.singletonList(row));
        assertEquals("订单库", profiles.findAll().get(0).profile().name());
        assertEquals("db.internal", profiles.findAll().get(0).profile().setting("host"));
        assertEquals("This is a test", new String(secrets.load(profiles.findAll().get(0).profile().secretRef()).get()));
        assertFalse(profiles.findAll().get(0).profile().settings().containsKey("password"));
    }

    @Test void supportsLegacyNcxAndBothOracleModes() throws Exception {
        Map<String, Object> sid = one(ncx("1.1", "ConnType=\"ORACLE\" ConnectionName=\"SID库\" Host=\"db\" UserName=\"u\" Database=\"ORCL\" OraServiceNameType=\"SID\" Password=\"0EA71F51DD37BFB60CCBA219BE3A\""));
        assertEquals("sid", settings(sid).get("connectionMode"));
        assertEquals("ORCL", settings(sid).get("service"));
        assertEquals("This is a test", sid.get("password"));
        Map<String, Object> serviceRow = one(ncx("1.4", "ConnType=\"ORACLE\" ConnectionName=\"服务库\" Host=\"db\" UserName=\"u\" Database=\"orclpdb\" OraServiceNameType=\"SERVICENAME\""));
        assertEquals("service", settings(serviceRow).get("connectionMode"));
        assertEquals("1521", settings(serviceRow).get("port"));
    }

    @Test void dbeaverMatchesOnlyDatabaseCredentialsBySourceIdAndRetainsFolder() throws Exception {
        Map<String, Object> row = rows(service.preview(dbeaver("mysql-source", "mysql", "\"host\":\"db\",\"database\":\"orders\""), credentials())).get(0);
        assertEquals("mysql-source", row.get("sourceId"));
        assertEquals("prod/订单", row.get("sourceFolder"));
        assertEquals("prod", row.get("sourceType"));
        assertEquals("", row.get("environmentName"));
        assertEquals("import_user", settings(row).get("username"));
        assertEquals("fixture-password", row.get("password"));
        assertEquals("recovered", row.get("credentialStatus"));
        assertNotEquals("mysql-source", row.get("profileId"));
        assertDoesNotThrow(() -> UUID.fromString((String) row.get("profileId")));
        assertFalse(row.toString().contains("ignored-ssh-password"));
        classify(row); service.commit(Collections.singletonList(row));
        assertTrue(profiles.findAll().get(0).rememberPassword());
    }

    @Test void handlesMissingWrongAndCorruptCredentialFilesWithoutLosingConnections() throws Exception {
        Map<String, Object> missing = one(dbeaver("missing-id", "mysql", "\"host\":\"db\""));
        assertEquals("missing", missing.get("credentialStatus"));
        assertEquals("", settings(missing).get("username"));
        Map<String, Object> mismatch = rows(service.preview(dbeaver("missing-id", "mysql", "\"host\":\"db\""), credentials())).get(0);
        assertEquals("missing", mismatch.get("credentialStatus"));
        Map<String, Object> corrupted = rows(service.preview(dbeaver("mysql-source", "mysql", "\"host\":\"db\""), file("credentials-config.json", "protected-by-master-password"))).get(0);
        assertEquals("failed", corrupted.get("credentialStatus"));
        assertEquals("", corrupted.get("password"));
        assertFalse(corrupted.toString().contains("protected-by-master-password"));
        classify(corrupted); settings(corrupted).put("username", "manual-user");
        corrupted.put("password", "manual-password"); corrupted.put("rememberPassword", true);
        service.commit(Collections.singletonList(corrupted));
        assertEquals("manual-user", profiles.findAll().get(0).profile().setting("username"));
    }

    @Test void parsesSimpleJdbcUrlsWithUrlTakingPrecedenceAndBlocksComplexUrls() throws Exception {
        Map<String, Object> mysql = one(dbeaver("a", "mysql", "\"host\":\"ignored\",\"user\":\"u\",\"url\":\"jdbc:mysql://real-host:3307/db\""));
        assertEquals("real-host", settings(mysql).get("host"));
        assertEquals("3307", settings(mysql).get("port"));
        assertEquals("db", settings(mysql).get("database"));
        Map<String, Object> sid = one(dbeaver("a", "oracle", "\"user\":\"u\",\"url\":\"jdbc:oracle:thin:@db:1521:ORCL\""));
        assertEquals("sid", settings(sid).get("connectionMode"));
        Map<String, Object> serviceRow = one(dbeaver("a", "oracle", "\"user\":\"u\",\"url\":\"jdbc:oracle:thin:@//db:1521/orclpdb\""));
        assertEquals("service", settings(serviceRow).get("connectionMode"));
        Map<String, Object> oceanbase = one(dbeaver("ob", "oceanbase-oracle", "\"user\":\"reader@tenant\",\"url\":\"jdbc:oceanbase:oracle://ob-host:2881/orders\""));
        assertEquals("ob-host", settings(oceanbase).get("host"));
        assertEquals("orders", settings(oceanbase).get("database"));
        Map<String, Object> complex = one(dbeaver("a", "mysql", "\"host\":\"db\",\"user\":\"u\",\"url\":\"jdbc:mysql://db:3306/orders?useSSL=true\""));
        assertTrue(complex.get("errors").toString().contains("URL"));
        classify(complex); complex.put("errors", Collections.emptyList());
        assertThrows(ApiException.class, () -> service.commit(Collections.singletonList(complex)));
    }

    @Test void mapsDbeaverOracleProviderPropertiesAndInlineNativeCredentials() throws Exception {
        Map<String, Object> row = one(dbeaver("a", "oracle", "\"host\":\"db\",\"database\":\"ORCL\","
                + "\"provider-properties\":{\"@dbeaver-connection-type@\":\"BASIC\",\"@dbeaver-sid-service@\":\"SID\",\"@dbeaver-driver-type@\":\"THIN\"},"
                + "\"credentials\":{\"user\":\"oracle_user\",\"password\":\"inline-password\"}"));
        assertEquals("sid", settings(row).get("connectionMode"));
        assertEquals("ORCL", settings(row).get("service"));
        assertEquals("oracle_user", settings(row).get("username"));
        assertEquals("inline-password", row.get("password"));
        classify(row); service.commit(Collections.singletonList(row));
        assertEquals("oracle", profiles.findAll().get(0).profile().providerId());
    }

    @Test void retainsUnsupportedTypesAndBlocksNetworkSettingsAfterReclassification() throws Exception {
        Map<String, Object> postgres = one(dbeaver("p", "postgresql", "\"host\":\"db\",\"user\":\"u\""));
        assertEquals("postgresql", postgres.get("providerId"));
        assertTrue(postgres.get("errors").toString().contains("数据库类型不存在"));
        for (String flag : new String[] {"SSH", "SSL", "HTTP", "OraOSAuthen"}) {
            Map<String, Object> blocked = one(ncx("1.4", "ConnType=\"MYSQL\" ConnectionName=\"库\" Host=\"db\" UserName=\"u\" " + flag + "=\"true\""));
            classify(blocked); blocked.put("errors", Collections.emptyList());
            assertThrows(ApiException.class, () -> service.commit(Collections.singletonList(blocked)));
        }
        for (String extra : new String[] {"\"handlers\":{\"ssh_tunnel\":{\"enabled\":true}}", "\"properties\":{\"useSSL\":\"true\"}", "\"auth-model\":\"kerberos\"", "\"network-profile\":\"corporate\""}) {
            Map<String, Object> blocked = one(dbeaver("a", "mysql", "\"host\":\"db\",\"user\":\"u\"," + extra));
            classify(blocked);
            assertThrows(ApiException.class, () -> service.commit(Collections.singletonList(blocked)));
        }
        assertTrue(profiles.findAll().isEmpty());
    }

    @Test void keepsUnknownAndBrokenNcxPasswordsEditable() throws Exception {
        Map<String, Object> unknown = one(ncx("9.0", "ConnType=\"MYSQL\" Host=\"db\" UserName=\"u\" Password=\"deadbeef\""));
        assertEquals("unsupported", unknown.get("credentialStatus"));
        Map<String, Object> broken = one(ncx("1.4", "ConnType=\"MYSQL\" Host=\"db\" UserName=\"u\" Password=\"not-a-cipher\""));
        assertEquals("failed", broken.get("credentialStatus"));
        assertEquals("", broken.get("password"));
        assertFalse(broken.toString().contains("not-a-cipher"));
    }

    @Test void rejectsMalformedFilesXxeOversizeAndExcessRowsWithoutWritingAnything() throws Exception {
        int systemCount = catalog.systems().size();
        for (MockMultipartFile file : new MockMultipartFile[] {
                file("connections.ncx", "<!DOCTYPE Connections [<!ENTITY xxe SYSTEM 'file:///etc/passwd'>]><Connections><Connection ConnectionName='&xxe;'/></Connections>"),
                file("connections.ncx", "<Connections><Connection Password='secret-fragment'"),
                file("data-sources.json", "{\"connections\":{\"secret-fragment\":"),
                file("data-sources.json", "{\"unrelated\":{}}"), file("connections.zip", "zip") }) {
            ApiException error = assertThrows(ApiException.class, () -> service.preview(file));
            assertFalse(error.toString().contains("secret-fragment")); assertNull(error.getCause());
        }
        StringBuilder oversized = new StringBuilder("<Connections Ver=\"1.4\">");
        for (int i = 0; i < 5001; i++) oversized.append("<Connection/>");
        oversized.append("</Connections>");
        assertEquals("CONNECTION_IMPORT_TOO_LARGE", assertThrows(ApiException.class, () -> service.preview(file("connections.ncx", oversized.toString()))).getCode());
        MockMultipartFile huge = new MockMultipartFile("credentialsFile", "credentials-config.json", "application/json", new byte[10 * 1024 * 1024]);
        assertThrows(ApiException.class, () -> service.preview(dbeaver("a", "mysql", "\"host\":\"db\""), huge));
        assertThrows(ApiException.class, () -> service.preview(ncx("1.4", "Host=\"db\""), credentials()));
        assertEquals(systemCount, catalog.systems().size()); assertTrue(profiles.findAll().isEmpty());
    }

    @Test void enforcesStaleDetectionForExternalImportsAndDoesNotPersistUnrememberedPasswords() throws Exception {
        Map<String, Object> first = one(dbeaver("a", "mysql", "\"host\":\"db\",\"user\":\"u\""));
        classify(first); first.put("password", "session-only"); first.put("rememberPassword", false);
        service.commit(Collections.singletonList(first));
        assertFalse(profiles.findAll().get(0).rememberPassword());
        assertFalse(secrets.load(profiles.findAll().get(0).profile().secretRef()).isPresent());
        Map<String, Object> stale = one(dbeaver("b", "mysql", "\"host\":\"db\",\"user\":\"u\""));
        classify(stale);
        assertEquals("CONNECTION_IMPORT_STALE", assertThrows(ApiException.class, () -> service.commit(Collections.singletonList(stale))).getCode());
        assertEquals(1, profiles.findAll().size());
    }

    private MockMultipartFile ncx(String version, String attributes) { return file("connections.ncx", "<Connections Ver=\"" + version + "\"><Connection " + attributes + "/></Connections>"); }
    private MockMultipartFile dbeaver(String id, String provider, String config) {
        return file("data-sources.json", "{\"connections\":{\"" + id + "\":{\"provider\":\"" + provider + "\",\"driver\":\"" + provider + "\",\"name\":\"订单库\",\"folder\":\"prod/订单\",\"configuration\":{\"type\":\"prod\"," + config + "}}}}");
    }
    private MockMultipartFile credentials() { return new MockMultipartFile("credentialsFile", "credentials-config.json", "application/json", Base64.getDecoder().decode(CREDENTIALS)); }
    private MockMultipartFile file(String name, String contents) { return new MockMultipartFile("file", name, "application/octet-stream", contents.getBytes(StandardCharsets.UTF_8)); }
    private Map<String, Object> one(MockMultipartFile file) throws Exception { return rows(service.preview(file)).get(0); }
    @SuppressWarnings("unchecked") private List<Map<String, Object>> rows(Map<String, Object> preview) { return (List<Map<String, Object>>) preview.get("rows"); }
    @SuppressWarnings("unchecked") private Map<String, String> settings(Map<String, Object> row) { return (Map<String, String>) row.get("settings"); }
    private void classify(Map<String, Object> row) { row.put("systemName", "订单系统"); row.put("environmentName", "DEV"); }
}
