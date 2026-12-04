package com.dbstudio.server;

import com.dbstudio.desktop.ProviderRegistry;
import com.dbstudio.desktop.persistence.ConnectionCatalogRepository;
import com.dbstudio.desktop.persistence.ConnectionProfileRepository;
import com.dbstudio.desktop.persistence.SettingsRepository;
import com.dbstudio.desktop.persistence.WorkspaceRepository;
import com.dbstudio.desktop.security.SecretStore;
import com.dbstudio.mcp.McpAccessPolicy;
import com.dbstudio.mcp.McpConfig;
import com.dbstudio.mcp.McpConfigService;
import com.dbstudio.mcp.McpDatabaseService;
import com.dbstudio.mcp.McpEditorBridge;
import com.dbstudio.mcp.McpJdbcPool;
import com.dbstudio.mcp.McpJsonRpcHandler;
import com.dbstudio.mcp.McpSessionRegistry;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.function.Consumer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class McpConfiguration {
    @Bean
    public McpConfigService mcpConfigService(SettingsRepository settings, SecretStore secrets, ObjectMapper mapper) {
        return new McpConfigService(settings, secrets, mapper);
    }

    @Bean
    public McpAccessPolicy mcpAccessPolicy(ConnectionCatalogRepository catalog,
                                           ConnectionProfileRepository profiles,
                                           ProviderRegistry providers,
                                           SecretStore secrets) {
        return new McpAccessPolicy(catalog, profiles, providers, secrets);
    }

    @Bean(destroyMethod = "close")
    public McpJdbcPool mcpJdbcPool(SecretStore secrets) {
        return new McpJdbcPool(secrets);
    }

    @Bean(destroyMethod = "close")
    public McpSessionRegistry mcpSessionRegistry() {
        return new McpSessionRegistry();
    }

    @Bean
    public WorkspaceMcpEditorBridge workspaceMcpEditorBridge(WorkspaceRegistry workspaces,
                                                             WorkspaceRepository repository) {
        return new WorkspaceMcpEditorBridge(workspaces, repository);
    }

    @Bean
    public McpDatabaseService mcpDatabaseService(McpConfigService configService,
                                                 McpAccessPolicy accessPolicy,
                                                 McpJdbcPool jdbcPool,
                                                 McpEditorBridge editorBridge) {
        return new McpDatabaseService(configService, accessPolicy, jdbcPool, editorBridge);
    }

    @Bean
    public McpJsonRpcHandler mcpJsonRpcHandler(McpDatabaseService databaseService,
                                               ObjectMapper mapper,
                                               final McpConfigService configService,
                                               final McpSessionRegistry sessionRegistry,
                                               final McpJdbcPool jdbcPool,
                                               @Value("${dbstudio.version:1.5.4}") String version) {
        final McpJsonRpcHandler handler = new McpJsonRpcHandler(databaseService, mapper, version);
        configService.addChangeListener(new Consumer<McpConfig>() {
            @Override public void accept(McpConfig updated) {
                if (!updated.enabled()) {
                    jdbcPool.invalidateAll();
                    sessionRegistry.invalidateAll("mcp_disabled");
                } else {
                    jdbcPool.invalidateSoft();
                    sessionRegistry.broadcastNotification(handler.listChangedNotificationsJson());
                    sessionRegistry.broadcastNotification(handler.resourcesChangedNotificationJson());
                }
            }
        });
        return handler;
    }
}
