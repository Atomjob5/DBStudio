package com.dbstudio.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.dbstudio.desktop.ProviderRegistry;
import com.dbstudio.desktop.persistence.AppDatabase;
import com.dbstudio.desktop.persistence.ConnectionCatalogRepository;
import com.dbstudio.desktop.persistence.ConnectionCatalogRepository.EnvironmentEntry;
import com.dbstudio.desktop.persistence.ConnectionCatalogRepository.SystemEntry;
import com.dbstudio.desktop.persistence.ConnectionProfileRepository;
import com.dbstudio.desktop.security.MemorySecretStore;
import com.dbstudio.spi.ConnectionProfile;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class McpAccessPolicyTest {

    @Test
    void enforcesSystemEnvironmentAndProfileAuthorizationAndPasswordStatus(@TempDir Path tempDir) throws Exception {
        try (AppDatabase database = new AppDatabase(tempDir)) {
            ConnectionCatalogRepository catalog = new ConnectionCatalogRepository(database);
            ConnectionProfileRepository profiles = new ConnectionProfileRepository(database,
                    new com.fasterxml.jackson.databind.ObjectMapper());
            MemorySecretStore secrets = new MemorySecretStore();
            ProviderRegistry providers = new ProviderRegistry();
            McpAccessPolicy policy = new McpAccessPolicy(catalog, profiles, providers, secrets);

            SystemEntry orderSys = catalog.createSystem("订单系统");
            EnvironmentEntry testEnv = catalog.createEnvironment(orderSys.id(), "测试环境");
            EnvironmentEntry prodEnv = catalog.createEnvironment(orderSys.id(), "生产环境");

            UUID sqliteId = UUID.randomUUID();
            Map<String, String> sqliteSettings = new LinkedHashMap<String, String>();
            sqliteSettings.put("filePath", tempDir.resolve("sample.db").toString());
            sqliteSettings.put("timeoutSeconds", "10");
            profiles.save(new ConnectionProfile(sqliteId, "sqlite", "测试SQLite", sqliteSettings, null),
                    false, testEnv.id());

            UUID mysqlNoPwdId = UUID.randomUUID();
            Map<String, String> mysqlSettings = new LinkedHashMap<String, String>();
            mysqlSettings.put("host", "127.0.0.1");
            mysqlSettings.put("port", "3306");
            mysqlSettings.put("database", "orders");
            mysqlSettings.put("username", "root");
            profiles.save(new ConnectionProfile(mysqlNoPwdId, "mysql", "生产MySQL", mysqlSettings, null),
                    false, prodEnv.id());

            // Default deny
            assertTrue(policy.resolveAllowedProfiles(McpConfig.defaults()).isEmpty());

            // Authorize only testEnv -> sqliteId allowed, mysqlNoPwdId denied
            McpConfig envScoped = new McpConfig(Boolean.TRUE, Boolean.TRUE,
                    new McpConfig.Scope(Collections.<String>emptyList(),
                            Collections.singletonList(testEnv.id()),
                            Collections.<String>emptyList()),
                    null, null);
            List<McpAccessPolicy.AuthorizedConnection> allowed = policy.resolveAllowedProfiles(envScoped);
            assertEquals(1, allowed.size());
            assertEquals(sqliteId, allowed.get(0).saved().profile().id());
            assertFalse(allowed.get(0).requiresPassword());
            assertTrue(allowed.get(0).hasSavedPassword());

            assertThrows(McpToolException.class,
                    () -> policy.requireAuthorized(envScoped, mysqlNoPwdId.toString()));

            // New profile added later under testEnv is automatically authorized
            UUID mysqlWithPwdId = UUID.randomUUID();
            ConnectionProfile mysqlWithPwd = new ConnectionProfile(mysqlWithPwdId, "mysql", "测试MySQL",
                    mysqlSettings, null);
            secrets.save(mysqlWithPwd.secretRef(), "s3cret".toCharArray());
            profiles.save(mysqlWithPwd, true, testEnv.id());
            assertEquals(2, policy.resolveAllowedProfiles(envScoped).size());

            // Moving mysqlWithPwd out of testEnv immediately revokes access
            profiles.moveToEnvironment(mysqlWithPwdId, prodEnv.id());
            assertEquals(1, policy.resolveAllowedProfiles(envScoped).size());
            assertFalse(policy.isProfileAuthorized(envScoped, mysqlWithPwdId.toString()));

            // System scope matches prodEnv profiles and detects missing password for mysqlNoPwdId
            McpConfig.Scope sysScope = new McpConfig.Scope(Collections.singletonList(orderSys.id()),
                    Collections.<String>emptyList(), Collections.<String>emptyList());
            List<McpAccessPolicy.AuthorizedConnection> missing = policy.findUnsavedPasswordProfiles(sysScope);
            assertEquals(1, missing.size());
            assertEquals(mysqlNoPwdId, missing.get(0).saved().profile().id());

            // Saving password satisfies missing password check
            secrets.save("dbstudio/" + mysqlNoPwdId, "prod-pass".toCharArray());
            profiles.save(new ConnectionProfile(mysqlNoPwdId, "mysql", "生产MySQL", mysqlSettings, null),
                    true, prodEnv.id());
            assertTrue(policy.findUnsavedPasswordProfiles(sysScope).isEmpty());

            // Soft deleting profile removes it from allowed list
            profiles.softDelete(mysqlWithPwdId);
            McpConfig sysConfig = new McpConfig(Boolean.TRUE, Boolean.TRUE, sysScope, null, null);
            List<McpAccessPolicy.AuthorizedConnection> remaining = policy.resolveAllowedProfiles(sysConfig);
            assertEquals(2, remaining.size());
            assertEquals(Arrays.asList(sqliteId, mysqlNoPwdId).size(), remaining.size());
        }
    }
}
