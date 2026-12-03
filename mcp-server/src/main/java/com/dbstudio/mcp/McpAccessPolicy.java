package com.dbstudio.mcp;

import com.dbstudio.desktop.ProviderRegistry;
import com.dbstudio.desktop.persistence.ConnectionCatalogRepository;
import com.dbstudio.desktop.persistence.ConnectionCatalogRepository.EnvironmentEntry;
import com.dbstudio.desktop.persistence.ConnectionCatalogRepository.SystemEntry;
import com.dbstudio.desktop.persistence.ConnectionProfileRepository;
import com.dbstudio.desktop.persistence.ConnectionProfileRepository.SavedProfile;
import com.dbstudio.desktop.security.SecretStore;
import com.dbstudio.desktop.security.SecretStoreException;
import com.dbstudio.spi.DatabaseProvider;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * MCP 三级目录授权策略评估器（系统 → 环境 → 链接）。
 *
 * <p>每次请求时动态结合最新目录和凭据状态判定权限；目录树中任一节点被软删除，
 * 或链接被移出授权范围时权限自动失效。</p>
 */
public final class McpAccessPolicy {
    private final ConnectionCatalogRepository catalog;
    private final ConnectionProfileRepository profiles;
    private final ProviderRegistry providers;
    private final SecretStore secrets;

    public McpAccessPolicy(ConnectionCatalogRepository catalog, ConnectionProfileRepository profiles,
                           ProviderRegistry providers, SecretStore secrets) {
        this.catalog = catalog;
        this.profiles = profiles;
        this.providers = providers;
        this.secrets = secrets;
    }

    public List<AuthorizedConnection> resolveAllowedProfiles(McpConfig config)
            throws SQLException, SecretStoreException {
        if (config == null || config.scope().isEmpty()) {
            return Collections.emptyList();
        }
        return resolveScopeMatches(config.scope());
    }

    public List<AuthorizedConnection> findUnsavedPasswordProfiles(McpConfig.Scope scope)
            throws SQLException, SecretStoreException {
        if (scope == null || scope.isEmpty()) return Collections.emptyList();
        List<AuthorizedConnection> matched = resolveScopeMatches(scope);
        List<AuthorizedConnection> missing = new ArrayList<AuthorizedConnection>();
        for (AuthorizedConnection connection : matched) {
            if (connection.requiresPassword() && !connection.hasSavedPassword()) {
                missing.add(connection);
            }
        }
        return Collections.unmodifiableList(missing);
    }

    public AuthorizedConnection requireAuthorized(McpConfig config, String rawConnectionId)
            throws SQLException {
        if (rawConnectionId == null || rawConnectionId.trim().isEmpty()) {
            throw new McpToolException("INVALID_ARGUMENTS", "connectionId 不能为空");
        }
        UUID profileId;
        try {
            profileId = UUID.fromString(rawConnectionId.trim());
        } catch (IllegalArgumentException exception) {
            throw new McpToolException("INVALID_ARGUMENTS", "connectionId 格式无效");
        }
        AuthorizedConnection match = findAuthorizedProfile(config, profileId);
        if (match != null) {
            return match;
        }
        throw new McpToolException("ACCESS_DENIED", "当前 MCP 配置未授权访问该数据库链接，或链接已不存在");
    }

    public boolean isProfileAuthorized(McpConfig config, String rawConnectionId)
            throws SQLException {
        if (rawConnectionId == null || rawConnectionId.trim().isEmpty()) return false;
        UUID profileId;
        try {
            profileId = UUID.fromString(rawConnectionId.trim());
        } catch (IllegalArgumentException exception) {
            return false;
        }
        return findAuthorizedProfile(config, profileId) != null;
    }

    private AuthorizedConnection findAuthorizedProfile(McpConfig config, UUID profileId) throws SQLException {
        if (config == null || config.scope().isEmpty()) {
            return null;
        }
        SavedProfile matched = null;
        for (SavedProfile saved : profiles.findAll()) {
            if (saved.profile().id().equals(profileId)) {
                matched = saved;
                break;
            }
        }
        if (matched == null) {
            return null;
        }

        McpConfig.Scope scope = config.scope();
        Set<String> allowedSystems = new HashSet<String>(scope.systemIds());
        Set<String> allowedEnvironments = new HashSet<String>(scope.environmentIds());
        Set<String> allowedProfiles = new HashSet<String>(scope.profileIds());

        EnvironmentEntry targetEnv = null;
        for (EnvironmentEntry environment : catalog.environments()) {
            if (environment.id().equals(matched.environmentId())) {
                targetEnv = environment;
                break;
            }
        }
        if (targetEnv == null) {
            return null;
        }
        SystemEntry targetSys = null;
        for (SystemEntry system : catalog.systems()) {
            if (system.id().equals(targetEnv.systemId())) {
                targetSys = system;
                break;
            }
        }
        if (targetSys == null) {
            return null;
        }

        boolean authorized = allowedProfiles.contains(profileId.toString())
                || allowedEnvironments.contains(targetEnv.id())
                || allowedSystems.contains(targetSys.id());
        if (!authorized) {
            return null;
        }

        DatabaseProvider provider = providerOrNull(matched.profile().providerId());
        if (provider == null) {
            return null;
        }
        boolean requiresPassword = McpConfigService.providerUsesPassword(provider);
        boolean hasSavedPassword = !requiresPassword || matched.rememberPassword();
        return new AuthorizedConnection(matched, targetSys, targetEnv, provider, requiresPassword, hasSavedPassword);
    }

    public Map<String, PasswordStatus> passwordStatusByProfileId() throws SQLException, SecretStoreException {
        Map<String, PasswordStatus> result = new LinkedHashMap<String, PasswordStatus>();
        for (SavedProfile saved : profiles.findAll()) {
            DatabaseProvider provider = providerOrNull(saved.profile().providerId());
            if (provider == null) continue;
            boolean requiresPassword = McpConfigService.providerUsesPassword(provider);
            boolean hasSaved = !requiresPassword || hasSecret(saved);
            result.put(saved.profile().id().toString(), new PasswordStatus(requiresPassword, hasSaved));
        }
        return Collections.unmodifiableMap(result);
    }

    public ScopeSummary summarize(McpConfig config) throws SQLException, SecretStoreException {
        List<AuthorizedConnection> allowed = resolveAllowedProfiles(config);
        Set<String> envIds = new LinkedHashSet<String>();
        Set<String> systemIds = new LinkedHashSet<String>();
        for (AuthorizedConnection connection : allowed) {
            envIds.add(connection.environment().id());
            systemIds.add(connection.system().id());
        }
        return new ScopeSummary(allowed.size(), envIds.size(), systemIds.size());
    }

    private List<AuthorizedConnection> resolveScopeMatches(McpConfig.Scope scope)
            throws SQLException, SecretStoreException {
        Set<String> allowedSystems = new HashSet<String>(scope.systemIds());
        Set<String> allowedEnvironments = new HashSet<String>(scope.environmentIds());
        Set<String> allowedProfiles = new HashSet<String>(scope.profileIds());

        Map<String, SystemEntry> systemsById = new HashMap<String, SystemEntry>();
        for (SystemEntry system : catalog.systems()) {
            systemsById.put(system.id(), system);
        }
        Map<String, EnvironmentEntry> environmentsById = new HashMap<String, EnvironmentEntry>();
        for (EnvironmentEntry environment : catalog.environments()) {
            environmentsById.put(environment.id(), environment);
        }

        List<AuthorizedConnection> result = new ArrayList<AuthorizedConnection>();
        for (SavedProfile saved : profiles.findAll()) {
            EnvironmentEntry environment = environmentsById.get(saved.environmentId());
            if (environment == null) continue;
            SystemEntry system = systemsById.get(environment.systemId());
            if (system == null) continue;

            String profileId = saved.profile().id().toString();
            boolean authorized = allowedProfiles.contains(profileId)
                    || allowedEnvironments.contains(environment.id())
                    || allowedSystems.contains(system.id());
            if (!authorized) continue;

            DatabaseProvider provider = providerOrNull(saved.profile().providerId());
            if (provider == null) continue;

            boolean requiresPassword = McpConfigService.providerUsesPassword(provider);
            boolean hasSavedPassword = !requiresPassword || hasSecret(saved);
            result.add(new AuthorizedConnection(saved, system, environment, provider,
                    requiresPassword, hasSavedPassword));
        }
        return Collections.unmodifiableList(result);
    }

    private DatabaseProvider providerOrNull(String providerId) {
        try {
            return providers.require(providerId);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private boolean hasSecret(SavedProfile saved) throws SecretStoreException {
        if (!saved.rememberPassword()) return false;
        Optional<char[]> loaded = secrets.load(saved.profile().secretRef());
        if (!loaded.isPresent()) return false;
        char[] chars = loaded.get();
        try {
            return chars.length > 0;
        } finally {
            Arrays.fill(chars, '\0');
        }
    }

    public static final class PasswordStatus {
        private final boolean requiresPassword;
        private final boolean hasSavedPassword;

        public PasswordStatus(boolean requiresPassword, boolean hasSavedPassword) {
            this.requiresPassword = requiresPassword;
            this.hasSavedPassword = hasSavedPassword;
        }

        public boolean requiresPassword() { return requiresPassword; }
        public boolean hasSavedPassword() { return hasSavedPassword; }
    }

    public static final class ScopeSummary {
        private final int connectionCount;
        private final int environmentCount;
        private final int systemCount;

        public ScopeSummary(int connectionCount, int environmentCount, int systemCount) {
            this.connectionCount = connectionCount;
            this.environmentCount = environmentCount;
            this.systemCount = systemCount;
        }

        public int connectionCount() { return connectionCount; }
        public int environmentCount() { return environmentCount; }
        public int systemCount() { return systemCount; }
    }

    public static final class AuthorizedConnection {
        private final SavedProfile saved;
        private final SystemEntry system;
        private final EnvironmentEntry environment;
        private final DatabaseProvider provider;
        private final boolean requiresPassword;
        private final boolean hasSavedPassword;

        public AuthorizedConnection(SavedProfile saved, SystemEntry system, EnvironmentEntry environment,
                                    DatabaseProvider provider, boolean requiresPassword, boolean hasSavedPassword) {
            this.saved = saved;
            this.system = system;
            this.environment = environment;
            this.provider = provider;
            this.requiresPassword = requiresPassword;
            this.hasSavedPassword = hasSavedPassword;
        }

        public SavedProfile saved() { return saved; }
        public SystemEntry system() { return system; }
        public EnvironmentEntry environment() { return environment; }
        public DatabaseProvider provider() { return provider; }
        public boolean requiresPassword() { return requiresPassword; }
        public boolean hasSavedPassword() { return hasSavedPassword; }
    }
}
