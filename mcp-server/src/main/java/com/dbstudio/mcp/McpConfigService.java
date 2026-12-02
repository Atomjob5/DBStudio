package com.dbstudio.mcp;

import com.dbstudio.desktop.persistence.SettingsRepository;
import com.dbstudio.desktop.security.SecretStore;
import com.dbstudio.desktop.security.SecretStoreException;
import com.dbstudio.spi.ConnectionField;
import com.dbstudio.spi.DatabaseProvider;
import com.dbstudio.spi.FieldType;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * MCP 配置与访问令牌管理服务。
 *
 * <p>授权配置序列化保存在 {@link SettingsRepository} 的 {@code mcp.config} 键中，
 * Bearer 访问令牌单独存储在系统 {@link SecretStore} 的 {@code dbstudio/mcp/token} 条目中。</p>
 */
public final class McpConfigService {
    private static final Logger LOG = LoggerFactory.getLogger(McpConfigService.class);
    public static final String CONFIG_SETTING_KEY = "mcp.config";
    public static final String TOKEN_SECRET_REF = "dbstudio/mcp/token";
    private static final String TOKEN_PREFIX = "dbst_";

    private final SettingsRepository settings;
    private final SecretStore secrets;
    private final ObjectMapper mapper;
    private final SecureRandom random = new SecureRandom();
    private final List<Consumer<McpConfig>> listeners = new CopyOnWriteArrayList<Consumer<McpConfig>>();
    private final Object tokenLock = new Object();

    public McpConfigService(SettingsRepository settings, SecretStore secrets, ObjectMapper mapper) {
        this.settings = settings;
        this.secrets = secrets;
        this.mapper = mapper;
    }

    public McpConfig loadConfig() throws SQLException {
        Optional<String> raw = settings.get(CONFIG_SETTING_KEY);
        if (!raw.isPresent() || raw.get().trim().isEmpty()) {
            return McpConfig.defaults();
        }
        try {
            McpConfig parsed = mapper.readValue(raw.get(), McpConfig.class);
            return parsed == null ? McpConfig.defaults() : parsed.normalized();
        } catch (Exception exception) {
            LOG.warn("解析 MCP 配置失败，已回退默认关闭状态", exception);
            return McpConfig.defaults();
        }
    }

    public McpConfig saveConfig(McpConfig config) throws SQLException, SecretStoreException {
        McpConfig normalized = (config == null ? McpConfig.defaults() : config).normalized();
        if (normalized.enabled()) {
            ensureToken();
        }
        try {
            String json = mapper.writeValueAsString(normalized);
            settings.put(CONFIG_SETTING_KEY, json);
        } catch (SQLException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new IllegalStateException("序列化 MCP 配置失败", exception);
        }
        for (Consumer<McpConfig> listener : listeners) {
            try {
                listener.accept(normalized);
            } catch (RuntimeException failure) {
                LOG.warn("通知 MCP 配置变更监听器失败", failure);
            }
        }
        LOG.info("MCP配置已更新 enabled={} requireAuth={} systems={} environments={} profiles={}",
                normalized.enabled(), normalized.requireAuth(),
                normalized.scope().systemIds().size(),
                normalized.scope().environmentIds().size(),
                normalized.scope().profileIds().size());
        return normalized;
    }

    public void addChangeListener(Consumer<McpConfig> listener) {
        if (listener != null) listeners.add(listener);
    }

    public String ensureToken() throws SecretStoreException {
        synchronized (tokenLock) {
            Optional<char[]> existing = secrets.load(TOKEN_SECRET_REF);
            if (existing.isPresent()) {
                char[] chars = existing.get();
                try {
                    String trimmed = new String(chars).trim();
                    if (!trimmed.isEmpty()) return trimmed;
                } finally {
                    Arrays.fill(chars, '\0');
                }
            }
            return generateAndSaveToken();
        }
    }

    public String rotateToken() throws SecretStoreException {
        synchronized (tokenLock) {
            String token = generateAndSaveToken();
            LOG.info("MCP访问令牌已重置");
            return token;
        }
    }

    public boolean isTokenConfigured() throws SecretStoreException {
        Optional<char[]> existing = secrets.load(TOKEN_SECRET_REF);
        if (!existing.isPresent()) return false;
        char[] chars = existing.get();
        try {
            return new String(chars).trim().length() > 0;
        } finally {
            Arrays.fill(chars, '\0');
        }
    }

    public String maskedToken() throws SecretStoreException {
        Optional<char[]> existing = secrets.load(TOKEN_SECRET_REF);
        if (!existing.isPresent()) return "";
        char[] chars = existing.get();
        try {
            String token = new String(chars).trim();
            if (token.isEmpty()) return "";
            if (token.length() <= 10) return "••••" + token.substring(Math.max(0, token.length() - 2));
            return token.substring(0, 7) + "••••" + token.substring(token.length() - 4);
        } finally {
            Arrays.fill(chars, '\0');
        }
    }

    public boolean verifyToken(String candidate) throws SecretStoreException {
        if (candidate == null || candidate.trim().isEmpty()) return false;
        Optional<char[]> stored = secrets.load(TOKEN_SECRET_REF);
        if (!stored.isPresent()) return false;
        char[] chars = stored.get();
        byte[] expectedBytes = null;
        byte[] candidateBytes = null;
        try {
            expectedBytes = toUtf8Bytes(chars);
            candidateBytes = candidate.trim().getBytes(StandardCharsets.UTF_8);
            return expectedBytes.length > 0 && MessageDigest.isEqual(expectedBytes, candidateBytes);
        } finally {
            Arrays.fill(chars, '\0');
            if (expectedBytes != null) Arrays.fill(expectedBytes, (byte) 0);
            if (candidateBytes != null) Arrays.fill(candidateBytes, (byte) 0);
        }
    }

    public static boolean providerUsesPassword(DatabaseProvider provider) {
        if (provider == null) return true;
        for (ConnectionField field : provider.connectionFields()) {
            if (field.type() == FieldType.PASSWORD) return true;
        }
        return false;
    }

    private String generateAndSaveToken() throws SecretStoreException {
        byte[] randomBytes = new byte[32];
        random.nextBytes(randomBytes);
        String token = TOKEN_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes);
        Arrays.fill(randomBytes, (byte) 0);
        char[] tokenChars = token.toCharArray();
        try {
            secrets.save(TOKEN_SECRET_REF, tokenChars);
            return token;
        } finally {
            Arrays.fill(tokenChars, '\0');
        }
    }

    private static byte[] toUtf8Bytes(char[] chars) {
        CharBuffer charBuffer = CharBuffer.wrap(chars);
        ByteBuffer byteBuffer = StandardCharsets.UTF_8.encode(charBuffer);
        byte[] bytes = new byte[byteBuffer.remaining()];
        byteBuffer.get(bytes);
        if (byteBuffer.hasArray()) Arrays.fill(byteBuffer.array(), (byte) 0);
        return bytes;
    }
}
