package com.dbstudio.server;

import com.dbstudio.desktop.DatabaseContext;
import com.dbstudio.desktop.ProviderRegistry;
import com.dbstudio.desktop.completion.CompletionSnapshotService;
import com.dbstudio.desktop.completion.CompletionSnapshotService.ColumnSnapshot;
import com.dbstudio.desktop.completion.CompletionSnapshotService.NamespaceSnapshot;
import com.dbstudio.desktop.completion.CompletionSnapshotService.ObjectSnapshot;
import com.dbstudio.desktop.completion.CompletionSnapshotService.Snapshot;
import com.dbstudio.desktop.csv.CsvService;
import com.dbstudio.desktop.logging.SqlLogSupport;
import com.dbstudio.desktop.persistence.ConnectionProfileRepository;
import com.dbstudio.desktop.persistence.ConnectionProfileRepository.SavedProfile;
import com.dbstudio.desktop.persistence.ConnectionCatalogRepository;
import com.dbstudio.desktop.persistence.ConnectionCatalogRepository.EnvironmentEntry;
import com.dbstudio.desktop.persistence.ConnectionCatalogRepository.SystemEntry;
import com.dbstudio.desktop.persistence.QueryHistoryRepository;
import com.dbstudio.desktop.persistence.QueryHistoryRepository.QueryHistoryEntry;
import com.dbstudio.desktop.persistence.SettingsRepository;
import com.dbstudio.desktop.persistence.WorkspaceRepository;
import com.dbstudio.desktop.query.QueryExecution;
import com.dbstudio.desktop.query.HistorySqlSupport;
import com.dbstudio.desktop.query.QueryResultListener;
import com.dbstudio.desktop.query.QueryRunner;
import com.dbstudio.desktop.query.QueryRunner.PageResult;
import com.dbstudio.desktop.query.QueryRunner.QueryExecutionException;
import com.dbstudio.desktop.query.ResultColumn;
import com.dbstudio.desktop.query.ResultMutationTarget;
import com.dbstudio.desktop.query.StatementResult;
import com.dbstudio.desktop.security.SecretStore;
import com.dbstudio.desktop.web.EditorSessionRegistry.EditorSession;
import com.dbstudio.desktop.web.RpcException;
import com.dbstudio.mcp.McpJdbcPool;
import com.dbstudio.mcp.McpJsonRpcHandler;
import com.dbstudio.mcp.McpSessionRegistry;
import com.dbstudio.spi.ColumnInfo;
import com.dbstudio.spi.CompletionColumnComments;
import com.dbstudio.spi.CompletionMetadataListener;
import com.dbstudio.spi.CompletionSynonymInfo;
import com.dbstudio.spi.ConnectionField;
import com.dbstudio.spi.ConnectionFieldOption;
import com.dbstudio.spi.ConnectionProfile;
import com.dbstudio.spi.ConnectionTestResult;
import com.dbstudio.spi.DatabaseCapability;
import com.dbstudio.spi.DatabaseNamespace;
import com.dbstudio.spi.DatabaseObject;
import com.dbstudio.spi.DatabaseObjectType;
import com.dbstudio.spi.DatabaseProvider;
import com.dbstudio.spi.DatabaseSession;
import com.dbstudio.spi.FieldType;
import com.dbstudio.spi.MetadataPage;
import com.dbstudio.spi.ObjectIndexColumnInfo;
import com.dbstudio.spi.ObjectIndexInfo;
import com.dbstudio.spi.ObjectPartitionInfo;
import com.dbstudio.spi.SqlDmlRiskAnalyzer;
import com.dbstudio.spi.SqlDiagnostic;
import com.dbstudio.spi.SqlStatement;
import com.dbstudio.spi.StatementType;
import java.io.BufferedOutputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.IOException;
import java.io.Writer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicInteger;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * DBStudio 本地 HTTP API。
 *
 * <p>控制器只负责鉴权后的参数校验、Workspace 编排和事件映射，数据库会话的创建、事务和
 * 结果流式读取由核心服务完成。日志记录请求的业务维度和 SQL 指纹，不输出密码、令牌或完整 SQL。</p>
 */
@RestController
@RequestMapping("/api/v1")
public final class DbStudioApiController {
    private static final Logger LOG = LoggerFactory.getLogger(DbStudioApiController.class);
    private static final String DEFAULT_EXECUTION_WARNING_MINUTES = "[1,5]";
    private static final int MAX_STARTED_SOURCE_STATEMENTS = 200;
    private final Object memoryReclaimSettingsLock = new Object();
    private static final List<String> SETTING_KEYS = Arrays.asList(
            "performance.autoMemoryReclaimEnabled", "performance.memoryReclaimThresholdRows",
            "ui.theme", "result.maxRows", "result.autoRefreshIntervalSeconds", "result.streamBatchRows", "result.clobMaxCharacters", "result.columnLayoutScope",
            "result.copyHeaderOnDoubleClick", "result.copySeparator", "result.seniorModeFontSize",
            "result.jumpToLastOnFiveClicks", "result.headerSortingEnabled", "result.headerFilteringEnabled", "result.showColumnRemarksInHeader",
            "result.zebraStripesEnabled", "result.compareHighlightMode", "result.compareScope",
            "result.compareCaseSensitive", "result.columnJumpPanelPinned",
            "result.scrollOptimizationBufferScreens",
            "result.edit.maxLobBytes",
            "statusBar.showSelectedColumnRemarks",
            "connection.maxActiveSessions", "connection.autoCommit", "connection.idleTimeoutMinutes",
            "connection.transactionDisconnectRollbackMinutes",
            "editor.completionCandidateLimit", "editor.completionPreciseMatchingEnabled",
            "editor.completionSnippets", "editor.minimapEnabled", "editor.wordWrapEnabled", "editor.rainbowBracketsEnabled",
            "editor.sqlDiagnosticsEnabled", "editor.dangerousStatementWarningEnabled", "editor.continueOnError", "editor.objectInspectorOpacity",
            "editor.executionWarningMinutes",
            "appearance.colorSchemes",
            "keyboard.shortcuts",
            "layout.leftWidth", "layout.editorHeight", "layout.fileRecentHeight", "files.sortField", "files.sortDirection");
    private static final Set<String> COMPLETION_SNIPPET_FIELDS = new LinkedHashSet<String>(Arrays.asList(
            "id", "trigger", "remarks", "sql"));
    private static final Set<String> SHORTCUT_ACTION_IDS = new LinkedHashSet<String>(Arrays.asList(
            "file.newQuery", "file.openSql", "file.saveSql", "query.explain",
            "query.executeCurrent", "query.executeCurrentNewTab", "query.executeAll", "query.cancel",
            "transaction.commit", "transaction.rollback", "data.import", "history.open",
            "settings.open", "ui.toggleTheme", "app.exit",
            "workspace.objects", "workspace.connections", "workspace.refreshObjects",
            "editor.toggleMinimap", "editor.toggleWordWrap", "editor.format", "editor.compact",
            "editor.uppercase", "editor.lowercase", "editor.toInClause", "editor.toggleLineComment", "editor.toggleBlockComment",
            "editor.complete",
            "result.toggleEditMode", "result.toggleSingleRecord", "result.toggleRecordComparison", "result.restoreLayout",
            "result.copySelection",
            "result.loadNext", "result.loadAll"));
    private static final Set<String> LEGACY_SHORTCUT_ACTION_IDS = new LinkedHashSet<String>(Arrays.asList(
            "result.exportLoaded", "result.exportFull"));
    private static final Set<String> RESERVED_SHORTCUTS = new LinkedHashSet<String>(Arrays.asList(
            "Mod+C", "Mod+V", "Mod+X", "Mod+Z", "Mod+Shift+Z", "Mod+Y", "Mod+A", "Mod+F"));
    private static final Set<String> SHORTCUT_NAMED_KEYS = new LinkedHashSet<String>(Arrays.asList(
            "Enter", "Tab", "Space", "ArrowUp", "ArrowDown", "ArrowLeft", "ArrowRight",
            "Home", "End", "PageUp", "PageDown", "Delete", "Backspace",
            "Minus", "Equal", "BracketLeft", "BracketRight", "Backslash", "Semicolon",
            "Quote", "Comma", "Period", "Slash", "Backquote"));
    private static final String DEFAULT_SHORTCUTS =
            "{\"file.newQuery\":null,\"file.openSql\":null,\"file.saveSql\":null,"
            + "\"query.executeCurrent\":\"F8\",\"query.executeCurrentNewTab\":null,\"query.executeAll\":\"F7\",\"query.explain\":null,\"query.cancel\":\"Shift+Escape\","
            + "\"transaction.commit\":null,\"transaction.rollback\":null,\"data.import\":null,"
            + "\"history.open\":null,\"settings.open\":null,\"ui.toggleTheme\":null,\"app.exit\":null,"
            + "\"workspace.objects\":null,\"workspace.connections\":null,\"workspace.refreshObjects\":null,"
            + "\"editor.toggleMinimap\":null,\"editor.toggleWordWrap\":null,"
            + "\"editor.format\":null,\"editor.compact\":null,\"editor.uppercase\":null,"
            + "\"editor.lowercase\":null,\"editor.toInClause\":null,\"editor.toggleLineComment\":null,\"editor.toggleBlockComment\":null,"
            + "\"editor.complete\":null,"
            + "\"result.toggleEditMode\":null,\"result.toggleSingleRecord\":null,"
            + "\"result.toggleRecordComparison\":null,"
            + "\"result.restoreLayout\":null,"
            + "\"result.copySelection\":null,"
            + "\"result.loadNext\":null,\"result.loadAll\":null}";
    private static final String DEFAULT_COLOR_SCHEMES =
            "{\"version\":4,\"uiFontFamily\":\"system-ui\",\"light\":{\"presetId\":\"dbstudio-light\",\"editor\":{"
            + "\"fontFamily\":\"sf-mono\",\"fontSize\":13,\"lineHeight\":21,\"background\":\"#FFFFFF\",\"foreground\":\"#1D1D1F\","
            + "\"keyword\":{\"color\":\"#9B2393\",\"bold\":true,\"italic\":false},\"identifier\":{\"color\":\"#1D1D1F\",\"bold\":false,\"italic\":false},"
            + "\"string\":{\"color\":\"#C41A16\",\"bold\":false,\"italic\":false},\"number\":{\"color\":\"#1C00CF\",\"bold\":false,\"italic\":false},"
            + "\"comment\":{\"color\":\"#6C7986\",\"bold\":false,\"italic\":true},\"quotedIdentifier\":{\"color\":\"#0F68A0\",\"bold\":false,\"italic\":false},"
            + "\"lineNumber\":\"#A1A1A6\",\"activeLineNumber\":\"#6E6E73\",\"cursor\":\"#0071E3\",\"selection\":\"#B8D9F8\",\"lineHighlight\":\"#F5F5F7\"},"
            + "\"result\":{"
            + "\"loadingAnimation\":\"dbstudio\",\"fontFamily\":\"system-ui\",\"fontSize\":12,\"background\":\"#FFFFFF\",\"stripeBackground\":\"#F7F7F9\",\"headerBackground\":\"#F5F5F7\","
            + "\"cell\":{\"color\":\"#1D1D1F\",\"bold\":false,\"italic\":false},\"header\":{\"color\":\"#6E6E73\",\"bold\":true,\"italic\":false},"
            + "\"nullValue\":{\"color\":\"#AF52DE\",\"bold\":false,\"italic\":true},\"binaryValue\":{\"color\":\"#B25000\",\"bold\":false,\"italic\":false},"
            + "\"rowNumber\":{\"color\":\"#86868B\",\"bold\":false,\"italic\":false},\"selectionBackground\":\"#DCECFB\",\"selectionBorder\":\"#0071E3\",\"compareHighlightBackground\":\"#FFF0B3\"}},"
            + "\"dark\":{\"presetId\":\"dbstudio-dark\",\"editor\":{"
            + "\"fontFamily\":\"sf-mono\",\"fontSize\":13,\"lineHeight\":21,\"background\":\"#111113\",\"foreground\":\"#F5F5F7\","
            + "\"keyword\":{\"color\":\"#FC5FA3\",\"bold\":true,\"italic\":false},\"identifier\":{\"color\":\"#F5F5F7\",\"bold\":false,\"italic\":false},"
            + "\"string\":{\"color\":\"#FC6A5D\",\"bold\":false,\"italic\":false},\"number\":{\"color\":\"#D0BF69\",\"bold\":false,\"italic\":false},"
            + "\"comment\":{\"color\":\"#7F8C98\",\"bold\":false,\"italic\":true},\"quotedIdentifier\":{\"color\":\"#5DD8FF\",\"bold\":false,\"italic\":false},"
            + "\"lineNumber\":\"#636366\",\"activeLineNumber\":\"#A1A1A6\",\"cursor\":\"#2997FF\",\"selection\":\"#264F78\",\"lineHighlight\":\"#19191C\"},"
            + "\"result\":{"
            + "\"loadingAnimation\":\"dbstudio\",\"fontFamily\":\"system-ui\",\"fontSize\":12,\"background\":\"#151517\",\"stripeBackground\":\"#1B1B1E\",\"headerBackground\":\"#1C1C1E\","
            + "\"cell\":{\"color\":\"#F5F5F7\",\"bold\":false,\"italic\":false},\"header\":{\"color\":\"#A1A1A6\",\"bold\":true,\"italic\":false},"
            + "\"nullValue\":{\"color\":\"#BF5AF2\",\"bold\":false,\"italic\":true},\"binaryValue\":{\"color\":\"#FF9F0A\",\"bold\":false,\"italic\":false},"
            + "\"rowNumber\":{\"color\":\"#7D7D83\",\"bold\":false,\"italic\":false},\"selectionBackground\":\"#264F78\",\"selectionBorder\":\"#2997FF\",\"compareHighlightBackground\":\"#554515\"}}}";

    private final ProviderRegistry providers;
    private final ConnectionProfileRepository profiles;
    private final ConnectionCatalogRepository catalog;
    private final QueryHistoryRepository history;
    private final SettingsRepository settings;
    private final SecretStore secrets;
    private final CsvService csv;
    private final ResultExportService resultExports;
    private final WorkspaceRegistry workspaces;
    private final ConfigurableApplicationContext application;
    private final WorkspaceRepository workspaceRepository;
    private final ApplicationRunLifecycle runLifecycle;
    private final ObjectMapper objectMapper;
    private final ConnectionWorkbookService connectionWorkbooks;
    private final ConnectionProfileCloneService connectionClones;
    private final McpJdbcPool mcpJdbcPool;
    private final McpSessionRegistry mcpSessionRegistry;
    private final McpJsonRpcHandler mcpJsonRpcHandler;
    private final CompletionSnapshotService completionSnapshots = new CompletionSnapshotService();

    public DbStudioApiController(ProviderRegistry providers, ConnectionProfileRepository profiles,
                                 ConnectionCatalogRepository catalog,
                                 QueryHistoryRepository history, SettingsRepository settings,
                                 SecretStore secrets, CsvService csv, ResultExportService resultExports,
                                 WorkspaceRegistry workspaces,
                                 ConfigurableApplicationContext application,
                                 WorkspaceRepository workspaceRepository, ApplicationRunLifecycle runLifecycle,
                                 ObjectMapper objectMapper, ConnectionWorkbookService connectionWorkbooks,
                                 ConnectionProfileCloneService connectionClones,
                                 McpJdbcPool mcpJdbcPool,
                                 McpSessionRegistry mcpSessionRegistry,
                                 McpJsonRpcHandler mcpJsonRpcHandler) {
        this.providers = providers; this.profiles = profiles; this.catalog = catalog; this.history = history;
        this.settings = settings; this.secrets = secrets; this.csv = csv; this.resultExports = resultExports;
        this.workspaces = workspaces; this.application = application;
        this.workspaceRepository = workspaceRepository; this.runLifecycle = runLifecycle;
        this.objectMapper = objectMapper;
        this.connectionWorkbooks = connectionWorkbooks;
        this.connectionClones = connectionClones;
        this.mcpJdbcPool = mcpJdbcPool;
        this.mcpSessionRegistry = mcpSessionRegistry;
        this.mcpJsonRpcHandler = mcpJsonRpcHandler;
        Thread legacyClassifier = new Thread(() -> {
            try { prepareHistory(); }
            catch (Exception error) { LOG.warn("后台补全旧查询历史分类失败 errorType={}", error.getClass().getSimpleName()); }
        }, "dbstudio-history-classifier");
        legacyClassifier.setDaemon(true);
        legacyClassifier.start();
    }

    @PutMapping("/workspaces/{workspaceId}")
    public Map<String, Object> createWorkspace(@PathVariable String workspaceId) {
        WorkspaceRegistry.WorkspaceRegistration registration = workspaces.create(workspaceId);
        return ApiPayloads.map("workspaceId", workspaceId, "created", registration.created());
    }

    @PostMapping("/workspaces/{workspaceId}/restore")
    public Map<String, Object> restoreWorkspace(@PathVariable String workspaceId,
                                                @RequestBody Map<String, Object> body) throws Exception {
        Workspace workspace = workspaces.require(workspaceId);
        Object rawEditors = body == null ? null : body.get("editors");
        if (!(rawEditors instanceof List)) throw new ApiException("INVALID_REQUEST", "editors 必须是数组");
        workspace.releaseAbandonedResults();
        List<Object> restored = new ArrayList<Object>();
        for (Object raw : (List<?>) rawEditors) {
            if (!(raw instanceof Map)) continue;
            @SuppressWarnings("unchecked") Map<String, Object> value = (Map<String, Object>) raw;
            String editorId = ApiPayloads.required(value, "editorId");
            EditorSession editor;
            try { editor = workspace.editors().create(UUID.fromString(editorId)); }
            catch (IllegalArgumentException exception) {
                throw new ApiException("INVALID_EDITOR_ID", "查询标签 ID 无效", exception);
            }
            String profileId = ApiPayloads.text(value, "profileId");
            if (profileId.trim().isEmpty()) {
                restored.add(ApiPayloads.map("editorId", editorId, "recoveryStatus", "restored",
                        "connectionState", "unbound"));
                continue;
            }
            try {
                SavedProfile binding = bindEditor(workspace, editor, profileId, Collections.<String, Object>emptyMap());
                restored.add(ApiPayloads.map("editorId", editorId, "recoveryStatus", "restored",
                        "connectionState", "suspended", "connection", profileMap(binding)));
            } catch (ApiException exception) {
                if ("PROFILE_NOT_FOUND".equals(exception.getCode())) {
                    restored.add(ApiPayloads.map("editorId", editorId, "recoveryStatus", "profileUnavailable",
                            "connectionState", "unbound", "message", SqlLogSupport.sanitizeMessage(exception.getMessage())));
                } else if ("PASSWORD_REQUIRED".equals(exception.getCode())
                        || "CONNECTION_FAILED".equals(exception.getCode())) {
                    restored.add(ApiPayloads.map("editorId", editorId, "recoveryStatus", "passwordRequired",
                            "connectionState", "credentials-required", "message",
                            SqlLogSupport.sanitizeMessage(exception.getMessage())));
                } else throw exception;
            }
        }
        return ApiPayloads.map("editors", restored);
    }

    @GetMapping("/bootstrap")
    public Map<String, Object> bootstrap(@RequestParam(required = false) String workspaceId) throws SQLException {
        List<Object> providerValues = new ArrayList<Object>();
        for (DatabaseProvider provider : providers.all()) providerValues.add(providerMap(provider));
        List<Object> profileValues = new ArrayList<Object>();
        for (SavedProfile saved : profiles.findAll()) profileValues.add(profileMap(saved));
        List<Object> systemValues = new ArrayList<Object>();
        for (SystemEntry system : catalog.systems()) systemValues.add(systemMap(system));
        List<Object> environmentValues = new ArrayList<Object>();
        for (EnvironmentEntry environment : catalog.environments()) environmentValues.add(environmentMap(environment));
        Map<String, String> settingValues = readSettings();
        return ApiPayloads.map("providers", providerValues, "profiles", profileValues,
                "systems", systemValues, "environments", environmentValues,
                "recentFiles", Collections.emptyList(), "settings", settingValues);
    }

    @GetMapping("/connections/catalog")
    public Map<String, Object> connectionCatalog() throws SQLException {
        List<Object> systems = new ArrayList<Object>();
        for (SystemEntry value : catalog.systems()) systems.add(systemMap(value));
        List<Object> environments = new ArrayList<Object>();
        for (EnvironmentEntry value : catalog.environments()) environments.add(environmentMap(value));
        List<Object> profileValues = new ArrayList<Object>();
        for (SavedProfile value : profiles.findAll()) profileValues.add(profileMap(value));
        return ApiPayloads.map("systems", systems, "environments", environments, "profiles", profileValues);
    }

    @GetMapping("/connections/import-template")
    public ResponseEntity<byte[]> connectionImportTemplate() {
        return xlsxResponse("dbstudio-connection-template.xlsx", connectionWorkbooks.template());
    }

    @PostMapping(value = "/workspaces/{workspaceId}/connection-imports/preview",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String, Object> previewConnectionImport(@PathVariable String workspaceId,
                                                       @RequestPart("file") MultipartFile file,
                                                       @RequestPart(value = "credentialsFile", required = false) MultipartFile credentialsFile) throws Exception {
        workspaces.require(workspaceId);
        return connectionWorkbooks.preview(file, credentialsFile);
    }

    @PostMapping("/workspaces/{workspaceId}/connection-imports")
    public Map<String, Object> importConnections(@PathVariable String workspaceId,
                                                 @RequestBody Map<String, Object> body) throws Exception {
        Workspace workspace = workspaces.require(workspaceId);
        Object rows = body == null ? null : body.get("rows");
        Map<String, Object> result = connectionWorkbooks.commit(rows);
        cacheImportedPasswords(workspace, rows, result);
        mcpJdbcPool.invalidateAll();
        connectionsChanged();
        return result;
    }

    @PostMapping("/workspaces/{workspaceId}/connection-exports")
    public ResponseEntity<byte[]> exportConnections(@PathVariable String workspaceId,
                                                     @RequestBody Map<String, Object> body) throws Exception {
        workspaces.require(workspaceId);
        String scope = ApiPayloads.text(body, "scope");
        List<String> profileIds = new ArrayList<String>();
        Object rawIds = body == null ? null : body.get("profileIds");
        if (rawIds instanceof List) {
            for (Object value : (List<?>) rawIds) profileIds.add(String.valueOf(value));
        }
        return xlsxResponse("dbstudio-connections.xlsx",
                connectionWorkbooks.exportWorkbook(scope, profileIds));
    }

    @PostMapping("/connection-systems")
    public Map<String, Object> createConnectionSystem(@RequestBody Map<String, Object> body) throws SQLException {
        SystemEntry created = catalog.createSystem(catalogName(body));
        connectionsChanged();
        return systemMap(created);
    }

    @PutMapping("/connection-systems/{id}")
    public Map<String, Object> renameConnectionSystem(@PathVariable String id,
                                                       @RequestBody Map<String, Object> body) throws SQLException {
        SystemEntry updated = catalog.renameSystem(id, catalogName(body));
        connectionsChanged();
        return systemMap(updated);
    }

    @DeleteMapping("/connection-systems/{id}")
    public Map<String, Object> deleteConnectionSystem(@PathVariable String id) throws SQLException {
        catalog.deleteSystem(id);
        mcpJdbcPool.invalidateAll();
        connectionsChanged();
        return ApiPayloads.map("deleted", true);
    }

    @PostMapping("/connection-environments")
    public Map<String, Object> createConnectionEnvironment(@RequestBody Map<String, Object> body) throws SQLException {
        EnvironmentEntry created = catalog.createEnvironment(
                ApiPayloads.required(body, "systemId"), catalogName(body));
        connectionsChanged();
        return environmentMap(created);
    }

    @PutMapping("/connection-environments/{id}")
    public Map<String, Object> renameConnectionEnvironment(@PathVariable String id,
                                                            @RequestBody Map<String, Object> body) throws SQLException {
        EnvironmentEntry updated = catalog.renameEnvironment(id, catalogName(body));
        connectionsChanged();
        return environmentMap(updated);
    }

    @DeleteMapping("/connection-environments/{id}")
    public Map<String, Object> deleteConnectionEnvironment(@PathVariable String id) throws SQLException {
        catalog.deleteEnvironment(id);
        mcpJdbcPool.invalidateAll();
        connectionsChanged();
        return ApiPayloads.map("deleted", true);
    }

    @PostMapping("/workspaces/{workspaceId}/connection-profiles")
    public Map<String, Object> createConnectionProfile(@PathVariable String workspaceId,
                                                        @RequestBody Map<String, Object> body) throws Exception {
        return saveConnectionProfile(workspaceId, null, body);
    }

    @PutMapping("/workspaces/{workspaceId}/connection-profiles/{profileId}")
    public Map<String, Object> updateConnectionProfile(@PathVariable String workspaceId,
                                                        @PathVariable String profileId,
                                                        @RequestBody Map<String, Object> body) throws Exception {
        return saveConnectionProfile(workspaceId, profileId, body);
    }

    @PostMapping("/workspaces/{workspaceId}/connection-profiles/{profileId}/clone")
    public Map<String, Object> cloneConnectionProfile(@PathVariable String workspaceId,
                                                       @PathVariable String profileId) throws Exception {
        workspaces.require(workspaceId);
        ConnectionProfileCloneService.CloneResult result =
                connectionClones.cloneProfile(profileId(profileId));
        connectionsChanged();
        return ApiPayloads.map("profile", profileMap(result.profile()),
                "passwordStatus", result.passwordStatus());
    }

    @PutMapping("/workspaces/{workspaceId}/connection-profiles/{profileId}/location")
    public Map<String, Object> moveConnectionProfile(@PathVariable String workspaceId,
                                                      @PathVariable String profileId,
                                                      @RequestBody Map<String, Object> body) throws Exception {
        workspaces.require(workspaceId);
        UUID id = profileId(profileId);
        SavedProfile current = profiles.find(id).orElseThrow(
                () -> new ApiException("PROFILE_NOT_FOUND", "数据库链接不存在或已删除"));
        String environmentId = ApiPayloads.required(body, "environmentId");
        if (!catalog.findEnvironment(environmentId).isPresent()) {
            throw new ApiException("ENVIRONMENT_NOT_FOUND", "连接环境不存在或已删除");
        }
        if (!environmentId.equals(current.environmentId())) {
            profiles.moveToEnvironment(id, environmentId);
            mcpJdbcPool.invalidateProfile(id);
            connectionsChanged();
        }
        SavedProfile moved = profiles.find(id).orElseThrow(
                () -> new ApiException("PROFILE_NOT_FOUND", "数据库链接不存在或已删除"));
        return profileMap(moved);
    }

    @DeleteMapping("/workspaces/{workspaceId}/connection-profiles/{profileId}")
    public Map<String, Object> deleteConnectionProfile(@PathVariable String workspaceId,
                                                        @PathVariable String profileId) throws Exception {
        UUID id = profileId(profileId);
        profiles.softDelete(id);
        mcpJdbcPool.invalidateProfile(id);
        connectionsChanged();
        return ApiPayloads.map("deleted", true);
    }

    @PostMapping("/connections/test")
    public Map<String, Object> testConnection(@RequestBody Map<String, Object> body) throws Exception {
        ConnectionProfile profile = profileFrom(body);
        char[] password = passwordFor(body, profile);
        try {
            ConnectionTestResult result = providers.require(profile.providerId()).connections().test(profile, password);
            return ApiPayloads.map("success", result.success(), "message", result.message(),
                    "serverVersion", result.serverVersion(), "latencyMs", result.latency().toMillis());
        } finally { Arrays.fill(password, '\0'); }
    }

    @PostMapping("/workspaces/{workspaceId}/metadata/children")
    public List<Map<String, Object>> metadataChildren(@PathVariable String workspaceId,
                                                       @RequestBody Map<String, Object> body) throws SQLException {
        Workspace workspace = workspaces.require(workspaceId);
        DatabaseContext context = databaseFor(workspace, body);
        synchronized (context.metadataSession()) {
            String kind = ApiPayloads.text(body, "kind");
            if (kind.isEmpty() || "root".equals(kind)) {
                context.resultColumnResolver().invalidate();
                List<Map<String, Object>> nodes = new ArrayList<Map<String, Object>>();
                for (DatabaseNamespace namespace : context.provider().metadata().listNamespaces(context.metadataSession())) {
                    String namespaceKind = namespace.kind().name().toLowerCase(java.util.Locale.ROOT);
                    nodes.add(node(namespaceKind, namespace.label(), false, namespace.catalog(), namespace.schema(),
                            null, null, namespace.kind() == com.dbstudio.spi.NamespaceKind.SCHEMA
                                    ? "Schema " + namespace.label() : "数据库 " + namespace.label()));
                }
                return nodes;
            }
            if ("catalog".equals(kind) || "schema".equals(kind)) {
                return metadataGroups(context.provider(), ApiPayloads.text(body, "catalog"),
                        ApiPayloads.text(body, "schema"));
            }
            if ("group".equals(kind)) {
                String catalog = ApiPayloads.text(body, "catalog");
                String schema = ApiPayloads.text(body, "schema");
                DatabaseObjectType type = objectType(ApiPayloads.required(body, "objectType"));
                List<Map<String, Object>> nodes = new ArrayList<Map<String, Object>>();
                for (DatabaseObject object : context.provider().metadata().listObjects(
                        context.metadataSession(), new DatabaseNamespace(catalog, schema,
                                schema.isEmpty() ? catalog : schema,
                                schema.isEmpty() ? com.dbstudio.spi.NamespaceKind.CATALOG
                                        : com.dbstudio.spi.NamespaceKind.SCHEMA, false), type)) {
                    boolean leaf = object.type() != DatabaseObjectType.TABLE && object.type() != DatabaseObjectType.VIEW;
                    nodes.add(node("object", object.name(), leaf, object.catalog(), object.schema(),
                            object.type().name(), object.name(), object.remarks()));
                }
                return nodes;
            }
            if ("object".equals(kind)) {
                String catalog = ApiPayloads.text(body, "catalog");
                String schema = ApiPayloads.text(body, "schema");
                String name = ApiPayloads.required(body, "name");
                List<Map<String, Object>> nodes = new ArrayList<Map<String, Object>>();
                for (ColumnInfo column : context.provider().metadata().listColumns(
                        context.metadataSession(), catalog, schema, name)) {
                    String detail = column.typeName() + (column.primaryKey() ? " · 主键" : "");
                    nodes.add(node("column", column.name(), true, catalog, schema, "COLUMN", column.name(), detail));
                }
                return nodes;
            }
            return Collections.emptyList();
        }
    }

    @PostMapping("/workspaces/{workspaceId}/metadata/definition")
    public Map<String, Object> metadataDefinition(@PathVariable String workspaceId,
                                                   @RequestBody Map<String, Object> body) throws SQLException {
        DatabaseContext context = databaseFor(workspaces.require(workspaceId), body);
        DatabaseObject object = objectFrom(body);
        synchronized (context.metadataSession()) {
            return ApiPayloads.map("definition",
                    context.provider().metadata().definition(context.metadataSession(), object));
        }
    }

    @PostMapping("/workspaces/{workspaceId}/metadata/object-section")
    public Map<String, Object> metadataObjectSection(@PathVariable String workspaceId,
                                                      @RequestBody Map<String, Object> body) throws SQLException {
        DatabaseContext context = databaseFor(workspaces.require(workspaceId), body);
        String catalog = ApiPayloads.text(body, "catalog");
        String schema = ApiPayloads.text(body, "schema");
        String name = ApiPayloads.required(body, "name");
        String section = ApiPayloads.required(body, "section");
        int pageSize = Math.max(1, Math.min(500, integer(body, "pageSize", 200)));
        synchronized (context.metadataSession()) {
            DatabaseObject object = context.provider().metadata().findObject(
                    context.metadataSession(), catalog, schema, name);
            if (object == null || (object.type() != DatabaseObjectType.TABLE && object.type() != DatabaseObjectType.VIEW)) {
                throw new ApiException("OBJECT_NOT_FOUND", "未找到表或视图 " + name);
            }
            List<Object> items = new ArrayList<Object>();
            String nextPageToken = ""; boolean supported = true; String warning = "";
            if ("columns".equals(section)) {
                for (ColumnInfo column : context.provider().metadata().listColumns(context.metadataSession(),
                        object.catalog(), object.schema(), object.name())) items.add(objectColumnMap(column));
            } else if ("insert-columns".equals(section)) {
                if (object.type() != DatabaseObjectType.TABLE) {
                    supported = false; warning = "视图无法确认隐式插入字段顺序，请补充字段列表";
                } else {
                    MetadataPage<ColumnInfo> page = context.provider().metadata().listImplicitInsertColumns(
                            context.metadataSession(), object.catalog(), object.schema(), object.name());
                    for (ColumnInfo column : page.items()) items.add(objectColumnMap(column));
                    supported = page.supported(); warning = page.warning();
                }
            } else if ("indexes".equals(section)) {
                if (object.type() == DatabaseObjectType.VIEW) supported = false;
                else for (ObjectIndexInfo index : context.provider().metadata().listIndexes(context.metadataSession(),
                        object.catalog(), object.schema(), object.name())) items.add(objectIndexMap(index));
            } else if ("partitions".equals(section) || "subpartitions".equals(section)) {
                if (object.type() == DatabaseObjectType.VIEW) supported = false;
                else {
                    MetadataPage<ObjectPartitionInfo> page = "subpartitions".equals(section)
                            ? context.provider().metadata().listSubpartitions(context.metadataSession(), object.catalog(),
                                    object.schema(), object.name(), ApiPayloads.required(body, "parentPartition"),
                                    ApiPayloads.text(body, "pageToken"), pageSize)
                            : context.provider().metadata().listPartitions(context.metadataSession(), object.catalog(),
                                    object.schema(), object.name(), ApiPayloads.text(body, "pageToken"), pageSize);
                    for (ObjectPartitionInfo partition : page.items()) items.add(objectPartitionMap(partition));
                    nextPageToken = page.nextPageToken(); supported = page.supported(); warning = page.warning();
                }
            } else throw new ApiException("INVALID_METADATA_SECTION", "不支持的对象结构标签");
            return ApiPayloads.map("object", objectDescriptorMap(object), "items", items,
                    "nextPageToken", nextPageToken, "supported", supported, "warning", warning);
        }
    }

    @PostMapping(value = "/workspaces/{workspaceId}/metadata/object-ddl-stream",
            produces = "application/x-ndjson")
    public ResponseEntity<StreamingResponseBody> metadataObjectDdlStream(
            @PathVariable String workspaceId, @RequestBody Map<String, Object> body) throws SQLException {
        final DatabaseContext context = databaseFor(workspaces.require(workspaceId), body);
        final DatabaseObject object;
        synchronized (context.metadataSession()) {
            object = context.provider().metadata().findObject(context.metadataSession(),
                    ApiPayloads.text(body, "catalog"), ApiPayloads.text(body, "schema"),
                    ApiPayloads.required(body, "name"));
        }
        if (object == null) throw new ApiException("OBJECT_NOT_FOUND", "未找到指定表或视图");
        StreamingResponseBody stream = output -> {
            NdjsonWriter ndjson = new NdjsonWriter(new OutputStreamWriter(output, StandardCharsets.UTF_8), objectMapper);
            DdlEventWriter ddl = new DdlEventWriter(ndjson);
            try {
                ndjson.line(ApiPayloads.map("type", "begin", "object", objectDescriptorMap(object)));
                synchronized (context.metadataSession()) {
                    context.provider().metadata().writeRebuildDdl(context.metadataSession(), object, ddl);
                }
                ddl.flush();
                ndjson.line(ApiPayloads.map("type", "complete", "characters", ddl.characters(),
                        "bytes", ddl.contentBytes()));
            } catch (Exception exception) {
                try { ndjson.line(ApiPayloads.map("type", "error", "code", "DDL_LOAD_FAILED",
                        "message", safeMessage(exception))); }
                catch (IOException disconnected) { LOG.debug("对象DDL流已关闭 object={}", object.name()); }
            }
        };
        return ResponseEntity.ok().contentType(MediaType.parseMediaType("application/x-ndjson")).body(stream);
    }

    @PostMapping("/workspaces/{workspaceId}/metadata/completion-namespaces")
    public Map<String, Object> completionNamespaces(@PathVariable String workspaceId,
                                                     @RequestBody Map<String, Object> body) throws Exception {
        Workspace workspace = workspaces.require(workspaceId);
        SavedProfile saved = completionProfile(workspace, body);
        char[] password = completionPassword(workspace, saved);
        try {
            DatabaseProvider provider = providers.require(saved.profile().providerId());
            try (DatabaseContext temporary = new DatabaseContext(provider, saved.profile(), password)) {
                List<Object> values = new ArrayList<Object>();
                for (DatabaseNamespace namespace : provider.metadata().listCompletionNamespaces(temporary.metadataSession())) {
                    values.add(completionNamespaceMap(namespace));
                }
                return ApiPayloads.map("providerId", provider.id(), "sourceProfileId", saved.profile().id().toString(),
                        "namespaces", values);
            } catch (SQLException exception) {
                throw new ApiException("METADATA_LOAD_FAILED",
                        "获取数据库Schema失败：" + safeMessage(exception), exception);
            }
        } finally { Arrays.fill(password, '\0'); }
    }

    @PostMapping("/workspaces/{workspaceId}/metadata/completion-snapshot")
    public Map<String, Object> completionSnapshot(@PathVariable String workspaceId,
                                                   @RequestBody Map<String, Object> body) throws Exception {
        final Workspace workspace = workspaces.require(workspaceId);
        final String loadId = ApiPayloads.required(body, "loadId");
        LOG.info("补全快照请求开始 workspace={} loadId={}", workspaceId, loadId);
        final SavedProfile saved = completionProfile(workspace, body);
        char[] password = completionPassword(workspace, saved);
        try {
            DatabaseProvider provider = providers.require(saved.profile().providerId());
            try (DatabaseContext temporary = new DatabaseContext(provider, saved.profile(), password)) {
                DatabaseSession session = temporary.metadataSession();
                final String sourceProfileId = saved.profile().id().toString();
                workspace.events().emit("metadata.completionProgress", ApiPayloads.map(
                        "loadId", loadId, "phase", "discovering", "completed", 0,
                        "total", 1, "message", "正在校验可见Schema…",
                        "sourceProfileId", sourceProfileId, "environmentId", saved.environmentId()));
                List<DatabaseNamespace> available = provider.metadata().listCompletionNamespaces(session);
                List<DatabaseNamespace> selected = selectedCompletionNamespaces(body, available);
                workspace.events().emit("metadata.completionProgress", ApiPayloads.map(
                        "loadId", loadId, "phase", "discovering", "completed", 1,
                        "total", 1, "message", "Schema范围已确认",
                        "sourceProfileId", sourceProfileId, "environmentId", saved.environmentId()));
                Snapshot snapshot;
                synchronized (session) {
                    snapshot = completionSnapshots.build(provider, session, sourceProfileId, selected,
                            new CompletionSnapshotService.ProgressListener() {
                                @Override public void progress(String phase, int completed, int total, String message) {
                                    workspace.events().emit("metadata.completionProgress", ApiPayloads.map(
                                            "loadId", loadId, "phase", phase, "completed", completed,
                                            "total", total, "message", message,
                                            "sourceProfileId", sourceProfileId,
                                            "environmentId", saved.environmentId()));
                                }
                            });
                }
                LOG.info("补全快照请求完成 workspace={} loadId={} namespaces={}", workspaceId, loadId,
                        snapshot.namespaces().size());
                return completionSnapshotMap(snapshot);
            } catch (SQLException exception) {
                LOG.warn("补全快照请求失败 workspace={} loadId={} reason={}", workspaceId, loadId,
                        safeMessage(exception), exception);
                throw new ApiException("METADATA_LOAD_FAILED",
                        "获取数据库补全信息失败：" + safeMessage(exception), exception);
            }
        } finally {
            Arrays.fill(password, '\0');
        }
    }

    @PostMapping(value = "/workspaces/{workspaceId}/metadata/completion-snapshot-stream",
            produces = "application/x-ndjson")
    public ResponseEntity<StreamingResponseBody> completionSnapshotStream(
            @PathVariable String workspaceId, @RequestBody final Map<String, Object> body) throws Exception {
        final Workspace workspace = workspaces.require(workspaceId);
        final String loadId = ApiPayloads.required(body, "loadId");
        final SavedProfile saved = completionProfile(workspace, body);
        final DatabaseProvider provider = providers.require(saved.profile().providerId());
        if (!provider.metadata().supportsStreamingCompletionMetadata()) {
            throw new ApiException("UNSUPPORTED_OPERATION", "当前数据库类型不支持流式补全元数据");
        }
        final char[] password = completionPassword(workspace, saved);
        StreamingResponseBody stream = output -> {
            NdjsonWriter writer = new NdjsonWriter(new OutputStreamWriter(output, StandardCharsets.UTF_8),
                    objectMapper);
            boolean began = false;
            try (DatabaseContext temporary = new DatabaseContext(provider, saved.profile(), password)) {
                DatabaseSession session = temporary.metadataSession();
                List<DatabaseNamespace> available = provider.metadata().listCompletionNamespaces(session);
                final List<DatabaseNamespace> selected = selectedCompletionNamespaces(body, available);
                final String generation = UUID.randomUUID().toString();
                final String sourceProfileId = saved.profile().id().toString();
                final String generatedAt = Instant.now().toString();
                final CompletionProgressEmitter progress = new CompletionProgressEmitter(
                        workspace, loadId, sourceProfileId, saved.environmentId());
                final List<String> selectedKeys = new ArrayList<String>(selected.size());
                final List<Object> namespaceValues = new ArrayList<Object>(selected.size());
                String defaultNamespaceKey = "";
                for (DatabaseNamespace namespace : selected) {
                    String key = CompletionSnapshotService.namespaceKey(namespace.catalog(), namespace.schema());
                    selectedKeys.add(key);
                    namespaceValues.add(ApiPayloads.map("key", key, "catalog", namespace.catalog(),
                            "schema", namespace.schema(), "label", namespace.label()));
                    if (defaultNamespaceKey.isEmpty() && namespace.current()) defaultNamespaceKey = key;
                }
                final String resolvedDefaultNamespaceKey = defaultNamespaceKey;
                writer.line(ApiPayloads.map("type", "begin", "generation", generation,
                        "metadata", ApiPayloads.map("formatVersion", 2, "providerId", provider.id(),
                                "sourceProfileId", sourceProfileId, "generatedAt", generatedAt,
                                "defaultNamespaceKey", resolvedDefaultNamespaceKey,
                                "selectedNamespaceKeys", selectedKeys, "namespaces", namespaceValues,
                                "coverage", ApiPayloads.map("objects", "partial", "columns", "partial",
                                        "synonyms", "partial"))));
                began = true;
                progress.emit("objects", 0, "正在读取表、视图和备注…");
                final long[] counts = new long[] { 0L, 0L };
                final String[] warning = new String[] { "" };
                final Set<String> warningPhases = new LinkedHashSet<String>();
                synchronized (session) {
                    provider.metadata().streamCompletionMetadata(session, selected,
                            new LinkedHashSet<DatabaseObjectType>(Arrays.asList(
                                    DatabaseObjectType.TABLE, DatabaseObjectType.VIEW)),
                            new CompletionMetadataListener() {
                                @Override public void objects(List<DatabaseObject> objects) throws SQLException {
                                    writerLine(writer, objectStreamRecord("objects", objects));
                                    counts[0] += objects.size();
                                    progress.emit("objects", counts[0], "表、视图已可用于补全");
                                }

                                @Override public void supplementalTables(List<DatabaseObject> objects)
                                        throws SQLException {
                                    writerLine(writer, objectStreamRecord("tables", objects));
                                    counts[0] += objects.size();
                                    progress.emit("tables", counts[0], "已补充遗漏表");
                                }

                                @Override public void columns(List<CompletionColumnComments> groups)
                                        throws SQLException {
                                    List<Object> values = new ArrayList<Object>(groups.size());
                                    long added = 0;
                                    for (CompletionColumnComments group : groups) {
                                        List<Object> columns = new ArrayList<Object>(group.columns().size());
                                        for (ColumnInfo column : group.columns()) {
                                            columns.add(Arrays.<Object>asList(column.name(), column.remarks()));
                                        }
                                        added += columns.size();
                                        values.add(ApiPayloads.map("namespaceKey",
                                                CompletionSnapshotService.namespaceKey(group.catalog(), group.schema()),
                                                "objectName", group.objectName(), "columns", columns));
                                    }
                                    writerLine(writer, ApiPayloads.map("type", "columns", "values", values));
                                    counts[1] += added;
                                    progress.emit("columns", counts[1], "正在同步字段备注…");
                                }

                                @Override public void synonyms(List<CompletionSynonymInfo> synonyms)
                                        throws SQLException {
                                    List<Object> values = new ArrayList<Object>(synonyms.size());
                                    for (CompletionSynonymInfo synonym : synonyms) {
                                        values.add(completionSynonymMap(synonym));
                                    }
                                    writerLine(writer, ApiPayloads.map("type", "synonyms", "values", values));
                                }

                                @Override public void warning(String phase, String message) throws SQLException {
                                    warningPhases.add(phase);
                                    warning[0] = message;
                                    writerLine(writer, ApiPayloads.map("type", "warning",
                                            "phase", phase, "message", message));
                                }
                            });
                }
                Map<String, Object> coverage = ApiPayloads.map(
                        "objects", warningPhases.contains("objects") || warningPhases.contains("tables")
                                ? "partial" : "complete",
                        // ALL_COL_COMMENTS has one row per visible column. The
                        // names are complete for semantic checks when the query
                        // succeeds; detailed types remain lazily loaded.
                        "columns", warningPhases.contains("columns") ? "partial" : "complete",
                        "synonyms", warningPhases.contains("synonyms") ? "partial" : "complete");
                Map<String, Object> summary = ApiPayloads.map("providerId", provider.id(),
                        "sourceProfileId", sourceProfileId, "generatedAt", generatedAt,
                        "selectedNamespaceKeys", selectedKeys, "objectCount", counts[0],
                        "columnCount", counts[1], "estimatedBytes", writer.bytes(), "coverage", coverage);
                if (!warning[0].isEmpty()) summary.put("warning", warning[0]);
                writer.line(ApiPayloads.map("type", "complete", "summary", summary));
                workspace.events().emit("metadata.completionProgress", ApiPayloads.map(
                        "loadId", loadId, "phase", "completed", "completed", counts[1],
                        "total", counts[1], "message", warning[0].isEmpty() ? "补全缓存已生成" : warning[0],
                        "sourceProfileId", sourceProfileId, "environmentId", saved.environmentId()));
            } catch (Exception exception) {
                LOG.warn("流式补全快照失败 workspace={} loadId={} reason={}",
                        workspaceId, loadId, safeMessage(exception), exception);
                if (began) {
                    try {
                        writer.line(ApiPayloads.map("type", "error", "phase", "stream",
                                "message", "获取数据库补全信息失败：" + safeMessage(exception)));
                    } catch (IOException ignored) { /* 客户端已断开。 */ }
                } else if (exception instanceof IOException) {
                    throw (IOException) exception;
                } else {
                    throw new IOException("获取数据库补全信息失败：" + safeMessage(exception), exception);
                }
            } finally {
                Arrays.fill(password, '\0');
            }
        };
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("application/x-ndjson"))
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header("X-Accel-Buffering", "no")
                .body(stream);
    }

    @PostMapping("/workspaces/{workspaceId}/metadata/completion-table-structure")
    public Map<String, Object> completionTableStructure(@PathVariable String workspaceId,
                                                        @RequestBody Map<String, Object> body) throws SQLException {
        DatabaseContext context = databaseFor(workspaces.require(workspaceId), body);
        String providerId = context.provider().id();
        if (!"oracle".equals(providerId) && !"oceanbase-oracle".equals(providerId)) {
            throw new ApiException("UNSUPPORTED_OPERATION", "当前数据库类型不需要延迟加载字段结构");
        }
        String schema = ApiPayloads.required(body, "schema");
        String table = ApiPayloads.required(body, "table");
        List<Object> columns = new ArrayList<Object>();
        DatabaseSession session = context.metadataSession();
        synchronized (session) {
            for (ColumnInfo column : context.provider().metadata().listCompletionColumns(
                    session, "", schema, table)) {
                columns.add(ApiPayloads.map("name", column.name(), "typeName", column.typeName(),
                        "ordinal", column.ordinal()));
            }
        }
        return ApiPayloads.map("schema", schema, "table", table, "columns", columns);
    }

    @PostMapping("/workspaces/{workspaceId}/metadata/query")
    public Map<String, Object> metadataQuery(@PathVariable String workspaceId,
                                              @RequestBody Map<String, Object> body) {
        DatabaseContext context = databaseFor(workspaces.require(workspaceId), body);
        DatabaseObject object = objectFrom(body);
        return ApiPayloads.map("sql", context.provider().dialect().previewQuery(object, 1000));
    }

    @PostMapping("/workspaces/{workspaceId}/editors")
    public Map<String, Object> createEditor(@PathVariable String workspaceId,
                                            @RequestBody(required = false) Map<String, Object> body) throws Exception {
        Workspace workspace = workspaces.require(workspaceId);
        EditorSession editor = workspace.editors().create();
        String requestedProfile = body == null ? "" : ApiPayloads.text(body, "profileId");
        if (!requestedProfile.isEmpty()) bindEditor(workspace, editor, requestedProfile, body);
        Map<String, Object> result = ApiPayloads.map("id", editor.id().toString(), "title", editor.title(),
                "connectionState", editor.bound() ? "ready" : "unbound");
        SavedProfile binding = workspace.binding(editor);
        if (binding != null) result.put("connection", profileMap(binding));
        LOG.info("创建编辑器 workspace={} editor={} bound={}", workspaceId, editor.id(), editor.bound());
        return result;
    }

    @PutMapping("/workspaces/{workspaceId}/editors/{editorId}/connection")
    public Map<String, Object> bindEditorConnection(@PathVariable String workspaceId,
                                                     @PathVariable String editorId,
                                                     @RequestBody Map<String, Object> body) throws Exception {
        Workspace workspace = workspaces.require(workspaceId);
        EditorSession editor = workspace.editors().require(editorId);
        resolveTransactionBeforeSwitch(workspace, editor, ApiPayloads.text(body, "transactionAction"));
        SavedProfile binding = bindEditor(workspace, editor, ApiPayloads.required(body, "profileId"), body);
        LOG.info("编辑器绑定数据库 workspace={} editor={} profile={}", workspaceId, editorId, binding.profile().id());
        return ApiPayloads.map("connection", profileMap(binding), "connectionState", "ready");
    }

    @DeleteMapping("/workspaces/{workspaceId}/editors/{editorId}/connection")
    public Map<String, Object> unbindEditorConnection(@PathVariable String workspaceId,
                                                       @PathVariable String editorId,
                                                       @RequestParam(defaultValue = "") String transactionAction) throws Exception {
        Workspace workspace = workspaces.require(workspaceId);
        EditorSession editor = workspace.editors().require(editorId);
        resolveTransactionBeforeSwitch(workspace, editor, transactionAction);
        workspace.unbind(editor);
        LOG.info("编辑器解绑数据库 workspace={} editor={}", workspaceId, editorId);
        return ApiPayloads.map("connectionState", "unbound");
    }

    @PostMapping("/workspaces/{workspaceId}/editors/{editorId}/close")
    public Map<String, Object> closeEditor(@PathVariable String workspaceId, @PathVariable String editorId,
                                           @RequestBody Map<String, Object> body) throws Exception {
        Workspace workspace = workspaces.require(workspaceId);
        EditorSession editor = workspace.editors().require(editorId);
        String action = ApiPayloads.text(body, "action");
        if ("check".equals(action)) {
            return ApiPayloads.map("requiresTransactionDecision", editor.transactionDirty());
        }
        if (editor.transactionDirty()) {
            if ("commit".equals(action)) workspace.commit(editor).get(30, TimeUnit.SECONDS);
            else if ("rollback".equals(action)) workspace.rollback(editor).get(30, TimeUnit.SECONDS);
            else throw new ApiException("TRANSACTION_DECISION_REQUIRED", "关闭前必须提交或回滚事务");
        }
        workspace.closeEditor(editorId);
        workspaceRepository.removeEditor(workspaceId, editorId);
        return ApiPayloads.map("closed", true, "requiresTransactionDecision", false);
    }

    @PostMapping("/workspaces/{workspaceId}/editors/{editorId}/explain")
    public Map<String, Object> explain(@PathVariable String workspaceId, @PathVariable String editorId,
                                      @RequestBody Map<String, Object> body) throws Exception {
        final Workspace workspace = workspaces.require(workspaceId);
        final EditorSession editor = workspace.editors().require(editorId);
        if (!workspace.events().connected()) throw new ApiException("EVENT_CHANNEL_REQUIRED", "事件通道尚未连接");
        ensureEditorContext(workspace, editor);
        final DatabaseContext context = workspace.requireEditorDatabase(editor);
        final com.dbstudio.spi.ExecutionPlanAdapter adapter = context.provider().executionPlans();
        if (!context.provider().capabilities().supports(com.dbstudio.spi.DatabaseCapability.EXPLAIN_PLAN)
                || adapter == null) throw new ApiException("EXPLAIN_UNSUPPORTED", "此数据库不支持执行计划");
        Map<String, Object> selection = new LinkedHashMap<String, Object>(body);
        selection.put("scope", "current");
        final List<SqlStatement> statements = selectStatements(context.provider(), selection);
        if (statements.size() != 1) throw new ApiException("EXPLAIN_SINGLE_STATEMENT", "请只选择一条 SQL 查看执行计划");
        final SqlStatement source = statements.get(0);
        final AtomicReference<UUID> reference = new AtomicReference<UUID>();
        QueryResultListener listener = new QueryResultListener() {
            @Override public void resultStarted(int index, String sql, StatementType type, List<String> columns) {
                workspace.events().emit("query.resultMeta", ApiPayloads.map("editorId", editorId,
                        "executionId", executionId(reference), "resultIndex", 0, "sql", sql,
                        "type", type.name(), "displayType", "execution-plan", "columns", Collections.emptyList(),
                        "rows", Collections.emptyList(), "updateCount", -1, "durationMs", 0,
                        "truncated", false, "complete", false,
                        "sourceStartOffset", source.startOffset(), "sourceEndOffset", source.endOffset()));
            }
            @Override public void rows(int index, List<List<String>> rows) { }
            @Override public void resultCompleted(int index, StatementResult result) {
                workspace.events().emit("query.resultComplete", ApiPayloads.map("editorId", editorId,
                        "executionId", executionId(reference), "resultIndex", 0, "displayType", "execution-plan",
                        "plan", result.executionPlan(), "durationMs", result.duration().toMillis(),
                        "errorMessage", result.errorMessage(), "complete", true));
            }
        };
        UUID id = workspace.execute(editor, statements, true, true, executionId -> {
            reference.set(executionId);
            workspace.events().emit("query.started", ApiPayloads.map("editorId", editorId,
                    "executionId", executionId.toString(), "displayType", "execution-plan", "resultPresentation", "append",
                    "statements", Collections.singletonList(ApiPayloads.map("sql", source.text(),
                            "startOffset", source.startOffset(), "endOffset", source.endOffset()))));
        }, listener, (executionId, execution, failure) ->
                finishExecution(workspace, context, editorId, executionId, execution, failure, null, null), adapter);
        return ApiPayloads.map("executionId", id.toString());
    }

    @PostMapping("/workspaces/{workspaceId}/editors/{editorId}/executions")
    public Map<String, Object> execute(@PathVariable final String workspaceId,
                                       @PathVariable final String editorId,
                                       @RequestBody Map<String, Object> body) throws Exception {
        final Workspace workspace = workspaces.require(workspaceId);
        final EditorSession editor = workspace.editors().require(editorId);
        if (!workspace.events().connected()) throw new ApiException(
                "EVENT_CHANNEL_REQUIRED", "事件通道尚未连接，请等待重连后再执行SQL");
        ensureEditorContext(workspace, editor);
        final DatabaseContext context = workspace.requireEditorDatabase(editor);
        final List<SqlStatement> statements = selectStatements(context.provider(), body);
        final boolean appendResult = "append".equals(ApiPayloads.text(body, "resultPresentation"));
        if (appendResult) requireTemporaryReadOnlySelect(statements);
        requireRiskReexecution(workspace, editor, context, statements);
        resolveLegacyResultChangesBeforeExecution(workspace, editor,
                ApiPayloads.text(body, "resultTransactionAction"));
        boolean stopOnError = ApiPayloads.bool(body, "stopOnError", true);
        LOG.info("SQL执行请求开始 workspace={} editor={} statements={} stopOnError={}",
                workspaceId, editorId, statements.size(), stopOnError);

        final String historySql = submittedHistorySql(body, statements);
        final Map<String, String> historyContext = historyContext(context, statements);
        final AtomicReference<UUID> executionReference = new AtomicReference<UUID>();
        final QueryResultListener listener = new QueryResultListener() {
            @Override public void resultStarted(int resultIndex, String sql, StatementType type, List<String> columns) {
                emitResultMetadata(workspace, editorId, executionReference.get(), resultIndex, sql, type, columns,
                        basicColumnDetails(columns), null, context.provider().dialect().id());
            }
            @Override public void resultMetadata(int resultIndex, String sql, StatementType type,
                                                 List<ResultColumn> columns, ResultMutationTarget mutationTarget) {
                emitDetailedResultMetadata(workspace, editorId, executionReference.get(), resultIndex, sql, type,
                        columns, mutationTarget, context.provider().dialect().id(), null);
            }
            @Override public void resultMetadata(int resultIndex, SqlStatement statement,
                                                 List<ResultColumn> columns, ResultMutationTarget mutationTarget) {
                emitDetailedResultMetadata(workspace, editorId, executionReference.get(), resultIndex,
                        statement.text(), statement.type(), columns, mutationTarget,
                        context.provider().dialect().id(), statement);
            }
            private void emitDetailedResultMetadata(Workspace targetWorkspace, String targetEditorId,
                                                    UUID targetExecutionId, int resultIndex, String sql,
                                                    StatementType type, List<ResultColumn> columns,
                                                    ResultMutationTarget mutationTarget, String dialectId,
                                                    SqlStatement source) {
                List<String> labels = new ArrayList<String>(columns.size());
                List<Map<String, Object>> details = new ArrayList<Map<String, Object>>(columns.size());
                for (ResultColumn column : columns) {
                    labels.add(column.label());
                    details.add(ApiPayloads.map("label", column.label(), "name", column.name(),
                            "remarks", column.remarks(), "catalog", column.catalog(), "schema", column.schema(),
                            "table", column.table(), "typeName", column.typeName(), "jdbcType", column.jdbcType(),
                            "precision", column.precision(), "scale", column.scale(), "quotedLabel", column.quotedLabel()));
                }
                emitResultMetadata(targetWorkspace, targetEditorId, targetExecutionId, resultIndex, sql, type, labels,
                        details, mutationTargetPayload(mutationTarget), dialectId, source);
            }
            @Override public void rows(int resultIndex, List<List<String>> rows) {
                workspace.events().emit("query.rows", ApiPayloads.map(
                        "editorId", editorId, "executionId", executionId(executionReference),
                        "resultIndex", resultIndex, "rows", rows));
            }
            @Override public void rows(int resultIndex, List<String> rowIds, List<List<String>> rows) {
                workspace.events().emit("query.rows", ApiPayloads.map(
                        "editorId", editorId, "executionId", executionId(executionReference),
                        "resultIndex", resultIndex, "rowIds", rowIds, "rows", rows));
            }
            @Override public void resultCompleted(int resultIndex, StatementResult result) {
                workspace.events().emit("query.resultComplete", ApiPayloads.map("editorId", editorId,
                        "executionId", executionId(executionReference), "resultIndex", resultIndex,
                        "updateCount", result.updateCount(),
                        "truncated", result.truncated(), "durationMs", result.duration().toMillis(),
                        "errorMessage", result.errorMessage(), "complete", true));
            }
        };

        final UUID executionId = workspace.execute(editor, statements, stopOnError, appendResult,
                id -> {
                    executionReference.set(id);
                    List<Map<String, Object>> startedStatements = statements.size() <= MAX_STARTED_SOURCE_STATEMENTS
                            ? statements.stream().map(statement -> ApiPayloads.map(
                                    "sql", statement.text(), "startOffset", statement.startOffset(),
                                    "endOffset", statement.endOffset())).collect(java.util.stream.Collectors.toList())
                            : Collections.<Map<String, Object>>emptyList();
                    workspace.events().emit("query.started", ApiPayloads.map(
                        "editorId", editorId, "executionId", id.toString(),
                            "resultPresentation", appendResult ? "append" : "replace",
                            "statementCount", statements.size(),
                            "statements", startedStatements));
                    if (!appendResult) {
                        editor.retireResultChanges();
                        workspace.removeLargeValueDrafts(editorId);
                    }
                }, listener,
                (id, execution, failure) -> finishExecution(workspace, context, editorId, id, execution, failure, historySql, historyContext));
        LOG.info("SQL执行任务已创建 workspace={} editor={} execution={}", workspaceId, editorId, executionId);
        return ApiPayloads.map("executionId", executionId.toString());
    }

    @DeleteMapping("/workspaces/{workspaceId}/editors/{editorId}/executions/{executionId}")
    public Map<String, Object> closeResultExecution(@PathVariable String workspaceId,
                                                     @PathVariable String editorId,
                                                     @PathVariable String executionId) {
        Workspace workspace = workspaces.require(workspaceId);
        EditorSession editor = workspace.editors().require(editorId);
        UUID id = resultExecution(editor, executionId);
        if (!editor.removeExecution(id)) {
            throw new ApiException("RESULT_BUSY", "正在执行的结果不能关闭");
        }
        workspace.removeLargeValueDrafts(editorId, id);
        return ApiPayloads.map("closed", true);
    }

    private void emitResultMetadata(Workspace workspace, String editorId, UUID executionId, int resultIndex, String sql,
                                    StatementType type, List<String> columns,
                                    List<Map<String, Object>> columnDetails, Map<String, Object> mutationTarget,
                                    String dialectId) {
        emitResultMetadata(workspace, editorId, executionId, resultIndex, sql, type, columns, columnDetails,
                mutationTarget, dialectId, null);
    }

    private void emitResultMetadata(Workspace workspace, String editorId, UUID executionId, int resultIndex, String sql,
                                    StatementType type, List<String> columns,
                                    List<Map<String, Object>> columnDetails, Map<String, Object> mutationTarget,
                                    String dialectId, SqlStatement source) {
        Map<String, Object> payload = new LinkedHashMap<String, Object>(ApiPayloads.map("editorId", editorId,
                "executionId", executionId == null ? null : executionId.toString(),
                "resultIndex", resultIndex, "sql", sql, "type", type.name(), "columns", columns,
                "columnDetails", columnDetails, "mutationTarget", mutationTarget, "editCapability", mutationTarget,
                "dialectId", dialectId,
                "rows", Collections.emptyList(), "updateCount", -1,
                "truncated", false, "durationMs", 0, "complete", false));
        if (source != null) {
            payload.put("sourceStartOffset", source.startOffset());
            payload.put("sourceEndOffset", source.endOffset());
        }
        workspace.events().emit("query.resultMeta", payload);
    }

    private static String executionId(AtomicReference<UUID> reference) {
        UUID value = reference.get();
        return value == null ? null : value.toString();
    }

    private List<Map<String, Object>> basicColumnDetails(List<String> columns) {
        List<Map<String, Object>> details = new ArrayList<Map<String, Object>>(columns.size());
        for (String column : columns) details.add(ApiPayloads.map(
                "label", column, "name", column, "remarks", "", "catalog", "", "schema", "",
                "table", "", "typeName", "", "jdbcType", java.sql.Types.VARCHAR,
                "quotedLabel", column));
        return details;
    }

    private Map<String, Object> mutationTargetPayload(ResultMutationTarget target) {
        if (target == null) return null;
        List<Map<String, Object>> columns = new ArrayList<Map<String, Object>>();
        for (ResultMutationTarget.Column column : target.columns()) {
            columns.add(ApiPayloads.map("resultIndex", column.resultIndex(), "name", column.name(),
                    "quotedName", column.quotedName(), "jdbcType", column.jdbcType(),
                    "typeName", column.typeName(), "typeFamily", column.typeFamily(),
                    "size", column.size(), "scale", column.scale(), "nullable", column.nullable(),
                    "defaultValue", column.defaultValue(), "defaultAvailable", column.defaultAvailable(),
                    "autoIncrement", column.autoIncrement(), "generated", column.generated(),
                    "editable", column.editable(), "readOnlyReason", column.readOnlyReason(),
                    "enumValues", column.enumValues()));
        }
        List<Map<String, Object>> keys = new ArrayList<Map<String, Object>>();
        for (ResultMutationTarget.Key key : target.uniqueKeys()) {
            keys.add(ApiPayloads.map("name", key.name(), "primary", key.primary(),
                    "resultColumnIndices", key.resultColumnIndices()));
        }
        return ApiPayloads.map("qualifiedName", target.qualifiedName(), "columns", columns,
                "uniqueKeys", keys, "editableForUpdate", target.editableForUpdate(),
                "mode", target.mode(), "reasonCode", target.reasonCode(), "reason", target.reason(),
                "lockMode", target.lockMode(), "updateSupported", target.updateSupported(),
                "insertSupported", target.insertSupported(), "deleteSupported", target.deleteSupported(),
                "emptyStringIsNull", target.emptyStringIsNull());
    }

    @DeleteMapping("/workspaces/{workspaceId}/executions/{executionId}")
    public Map<String, Object> cancel(@PathVariable String workspaceId,
                                      @PathVariable String executionId,
                                      @RequestParam(defaultValue = "false") boolean force) {
        Workspace workspace = workspaces.require(workspaceId);
        if (force) {
            Map<String, Object> result = workspace.forceAbortExecution(executionId);
            Object editorId = result.get("editorId");
            if (editorId != null && Boolean.TRUE.equals(result.get("transactionLost"))) {
                try { workspaceRepository.updateTransactionState(workspaceId, editorId.toString(), "lost"); }
                catch (SQLException exception) {
                    LOG.warn("持久化强制断开后的事务未知状态失败 workspace={} editor={}",
                            workspaceId, editorId, exception);
                }
            }
            return result;
        }
        return workspace.cancelExecution(executionId);
    }

    @GetMapping("/workspaces/{workspaceId}/jdbc-connections")
    public Map<String, Object> jdbcConnections(@PathVariable String workspaceId) {
        Workspace workspace = workspaces.require(workspaceId);
        return ApiPayloads.map("connections", workspace.jdbcConnections(), "generatedAt", System.currentTimeMillis());
    }

    @PostMapping("/workspaces/{workspaceId}/jdbc-connections/{connectionId}/probe")
    public Map<String, Object> probeJdbcConnection(@PathVariable String workspaceId,
                                                    @PathVariable String connectionId,
                                                    @RequestBody Map<String, Object> body) throws Exception {
        Workspace workspace = workspaces.require(workspaceId);
        Map<String, Object> connection = workspace.probeJdbcConnection(connectionId, longValue(body, "stateVersion"));
        LOG.info("JDBC连接探活 workspace={} connection={}", workspaceId, connectionId);
        return ApiPayloads.map("connection", connection);
    }

    @PostMapping("/workspaces/{workspaceId}/jdbc-connections/{connectionId}/abort")
    public Map<String, Object> abortJdbcConnection(@PathVariable String workspaceId,
                                                    @PathVariable String connectionId,
                                                    @RequestBody Map<String, Object> body) {
        Workspace workspace = workspaces.require(workspaceId);
        Map<String, Object> connection = workspace.abortJdbcConnection(connectionId, longValue(body, "stateVersion"));
        Object editorId = connection.get("editorId");
        if (editorId != null && Boolean.TRUE.equals(connection.get("transactionLost"))) {
            try { workspaceRepository.updateTransactionState(workspaceId, editorId.toString(), "lost"); }
            catch (SQLException exception) {
                LOG.warn("持久化强制断开后的事务未知状态失败 workspace={} editor={}",
                        workspaceId, editorId, exception);
            }
        }
        LOG.warn("用户从任务管理器强制断开JDBC连接 workspace={} connection={}", workspaceId, connectionId);
        return ApiPayloads.map("accepted", true, "connection", connection);
    }

    @GetMapping("/jdbc-connections")
    public Map<String, Object> jdbcConnectionSlots() {
        return workspaces.jdbcConnectionSlots();
    }

    @GetMapping("/jdbc-connections/{slotId}/executions")
    public Map<String, Object> jdbcSlotExecutions(@PathVariable String slotId) {
        return ApiPayloads.map("executions", workspaces.jdbcSlotExecutions(slotId));
    }

    @GetMapping("/jdbc-connections/{slotId}/executions/{executionId}")
    public Map<String, Object> jdbcSlotExecution(@PathVariable String slotId,
                                                 @PathVariable String executionId) {
        return ApiPayloads.map("execution", workspaces.jdbcSlotExecution(slotId, executionId));
    }

    @PostMapping("/jdbc-connections/{slotId}/probe")
    public Map<String, Object> probeJdbcSlot(@PathVariable String slotId,
                                             @RequestBody Map<String, Object> body) throws Exception {
        Map<String, Object> slot = workspaces.probeJdbcSlot(slotId, longValue(body, "stateVersion"));
        LOG.info("JDBC槽位探活 slot={}", slotId);
        return ApiPayloads.map("slot", slot);
    }

    @PostMapping("/jdbc-connections/{slotId}/abort")
    public Map<String, Object> abortJdbcSlot(@PathVariable String slotId,
                                             @RequestBody Map<String, Object> body) {
        Map<String, Object> slot = workspaces.abortJdbcSlot(slotId, longValue(body, "stateVersion"));
        Object workspaceId = slot.get("workspaceId");
        Object editorId = slot.get("editorId");
        if (workspaceId != null && editorId != null && Boolean.TRUE.equals(slot.get("transactionLost"))) {
            try { workspaceRepository.updateTransactionState(workspaceId.toString(), editorId.toString(), "lost"); }
            catch (SQLException exception) {
                LOG.warn("持久化槽位强制断开后的事务未知状态失败 workspace={} editor={}",
                        workspaceId, editorId, exception);
            }
        }
        LOG.warn("用户从任务管理器强制断开JDBC槽位 slot={}", slotId);
        return ApiPayloads.map("accepted", true, "slot", slot);
    }

    @DeleteMapping("/jdbc-connections/expired")
    public Map<String, Object> clearExpiredJdbcData() {
        Map<String, Object> result = workspaces.clearExpiredJdbcData();
        LOG.info("清理JDBC任务管理器过期数据 clearedExecutions={}", result.get("clearedExecutions"));
        return result;
    }

    @PostMapping("/workspaces/{workspaceId}/editors/{editorId}/results/{resultIndex}/page")
    public Map<String, Object> fetchResultPage(@PathVariable String workspaceId,
                                               @PathVariable String editorId,
                                               @PathVariable int resultIndex,
                                               @RequestBody Map<String, Object> body) throws Exception {
        Workspace workspace = workspaces.require(workspaceId);
        EditorSession editor = workspace.editors().require(editorId);
        if (!workspace.events().connected()) throw new ApiException(
                "EVENT_CHANNEL_REQUIRED", "事件通道尚未连接，请等待重连后再加载结果");
        ensureEditorContext(workspace, editor);
        if (editor.resultChangesDirty()) {
            throw new ApiException("RESULT_CHANGES_PENDING",
                    "请先提交或回滚结果修改后再继续加载数据");
        }
        int offset = integer(body, "offset", 0);
        int limit = integer(body, "limit", 1_000);
        if (offset < 0) throw new ApiException("INVALID_RESULT_OFFSET", "结果偏移量不能小于 0");
        if (limit < 1 || limit > 100_000) {
            throw new ApiException("INVALID_RESULT_LIMIT", "单次加载行数必须在 1 到 100000 之间");
        }
        String rawExecutionId = ApiPayloads.text(body, "executionId").trim();
        final UUID pageExecutionId;
        try {
            pageExecutionId = rawExecutionId.isEmpty() ? UUID.randomUUID() : UUID.fromString(rawExecutionId);
        } catch (IllegalArgumentException exception) {
            throw new ApiException("INVALID_EXECUTION_ID", "分页执行编号无效");
        }
        UUID resultExecutionId = resultExecution(editor, ApiPayloads.text(body, "resultExecutionId"));
        StatementResult source = result(editor, resultExecutionId, resultIndex);
        if (!source.hasRows() || source.type() != StatementType.QUERY) {
            throw new ApiException("RESULT_NOT_PAGEABLE", "只有只读查询结果支持继续加载数据");
        }
        if (offset != source.rows().size()) {
            throw new ApiException("STALE_RESULT_OFFSET", "结果数据已变化，请使用当前已加载行数继续获取");
        }
        PageResult page = workspace.fetchPage(editor, pageExecutionId, source.sql(), offset, limit,
                () -> workspace.events().emit("query.pageStarted", ApiPayloads.map(
                        "editorId", editorId, "executionId", pageExecutionId.toString(),
                        "resultExecutionId", resultExecutionId.toString(), "resultIndex", resultIndex,
                        "offset", offset))).get(120, TimeUnit.SECONDS);
        if (!page.cancelled()) editor.appendResultRows(resultExecutionId, resultIndex, page.rows(), page.rowIds(),
                page.rowLocators(), page.hasMore());
        LOG.info("结果分页完成 workspace={} editor={} execution={} resultIndex={} offset={} rows={} hasMore={} cancelled={}",
                workspaceId, editorId, pageExecutionId, resultIndex, offset, page.rows().size(),
                page.hasMore(), page.cancelled());
        return ApiPayloads.map("executionId", pageExecutionId.toString(), "resultExecutionId", resultExecutionId.toString(), "resultIndex", resultIndex,
                "offset", offset, "rows", page.rows(), "rowIds", page.rowIds(), "hasMore", page.hasMore(),
                "nextOffset", offset + page.rows().size(), "cancelled", page.cancelled());
    }

    @PostMapping("/workspaces/{workspaceId}/editors/{editorId}/results/{resultIndex}/load-all")
    public ResponseEntity<Map<String, Object>> loadAllResultRows(@PathVariable final String workspaceId,
                                                                   @PathVariable final String editorId,
                                                                   @PathVariable final int resultIndex,
                                                                   @RequestBody Map<String, Object> body) {
        final Workspace workspace = workspaces.require(workspaceId);
        final EditorSession editor = workspace.editors().require(editorId);
        if (!workspace.events().connected()) throw new ApiException(
                "EVENT_CHANNEL_REQUIRED", "事件通道尚未连接，请等待重连后再加载结果");
        ensureEditorContext(workspace, editor);
        if (editor.resultChangesDirty()) {
            throw new ApiException("RESULT_CHANGES_PENDING", "请先提交或回滚结果修改后再继续加载数据");
        }
        int offset = integer(body, "offset", 0);
        int batchRows = integer(body, "batchRows", workspace.editors().streamBatchRows());
        if (offset < 0) throw new ApiException("INVALID_RESULT_OFFSET", "结果偏移量不能小于 0");
        if (batchRows < 1 || batchRows > 100_000) {
            throw new ApiException("INVALID_RESULT_LIMIT", "流式批次行数必须在 1 到 100000 之间");
        }
        UUID resultExecutionId = resultExecution(editor, ApiPayloads.text(body, "resultExecutionId"));
        StatementResult source = result(editor, resultExecutionId, resultIndex);
        if (!source.hasRows() || source.type() != StatementType.QUERY) {
            throw new ApiException("RESULT_NOT_PAGEABLE", "只有只读查询结果支持继续加载数据");
        }
        if (offset != source.rows().size()) {
            throw new ApiException("STALE_RESULT_OFFSET", "结果数据已变化，请使用当前已加载行数继续获取");
        }
        final UUID loadExecutionId;
        try {
            String rawExecutionId = ApiPayloads.text(body, "executionId").trim();
            loadExecutionId = rawExecutionId.isEmpty() ? UUID.randomUUID() : UUID.fromString(rawExecutionId);
        } catch (IllegalArgumentException exception) {
            throw new ApiException("INVALID_EXECUTION_ID", "全量加载编号无效");
        }
        final AtomicInteger nextOffset = new AtomicInteger(offset);
        try {
            workspace.streamResultRows(editor, loadExecutionId, source.sql(), offset, batchRows,
                    () -> workspace.events().emit("query.pageStarted", ApiPayloads.map(
                            "editorId", editorId, "executionId", loadExecutionId.toString(),
                            "resultExecutionId", resultExecutionId.toString(), "resultIndex", resultIndex,
                            "offset", offset)),
                    (rows, rowIds, rowLocators) -> {
                        int batchOffset = nextOffset.getAndAdd(rows.size());
                        editor.appendResultRows(resultExecutionId, resultIndex, rows, rowIds, rowLocators, true);
                        workspace.events().emit("query.pageRows", ApiPayloads.map(
                                "editorId", editorId, "executionId", loadExecutionId.toString(),
                                "resultExecutionId", resultExecutionId.toString(), "resultIndex", resultIndex,
                                "offset", batchOffset, "rows", rows, "rowIds", rowIds));
                    }, (stream, failure) -> {
                        boolean cancelled = stream != null && stream.cancelled();
                        boolean failed = failure != null;
                        boolean hasMore = cancelled || failed;
                        editor.completeResultRows(resultExecutionId, resultIndex, hasMore);
                        Map<String, Object> terminal = ApiPayloads.map(
                                "editorId", editorId, "executionId", loadExecutionId.toString(),
                                "resultExecutionId", resultExecutionId.toString(), "resultIndex", resultIndex,
                                "offset", offset, "nextOffset", nextOffset.get(),
                                "rowsRead", stream == null ? 0 : stream.rowsRead(),
                                "complete", !hasMore, "cancelled", cancelled,
                                "errorMessage", failure == null ? null : safeMessage(failure));
                        workspace.events().emit("query.pageComplete", terminal);
                    });
        } catch (RuntimeException exception) {
            throw exception;
        }
        return ResponseEntity.accepted().body(ApiPayloads.map(
                "executionId", loadExecutionId.toString(), "resultExecutionId", resultExecutionId.toString(),
                "resultIndex", resultIndex, "offset", offset));
    }

    @PostMapping("/workspaces/{workspaceId}/editors/{editorId}/results/{resultIndex}/changes")
    public Map<String, Object> applyResultChanges(@PathVariable String workspaceId,
                                                   @PathVariable String editorId,
                                                   @PathVariable int resultIndex,
                                                   @RequestBody Map<String, Object> body) throws Exception {
        Workspace workspace = workspaces.require(workspaceId);
        EditorSession editor = workspace.editors().require(editorId);
        ensureEditorContext(workspace, editor);
        UUID executionId;
        try { executionId = UUID.fromString(ApiPayloads.required(body, "executionId")); }
        catch (IllegalArgumentException exception) {
            throw new ApiException("INVALID_EXECUTION_ID", "结果执行编号无效");
        }
        StatementResult source = result(editor, executionId, resultIndex);
        ResultMutationTarget target = source.mutationTarget();
        if (target == null || !target.editableForUpdate()) {
            throw new ApiException("RESULT_NOT_EDITABLE", target == null || target.reason().isEmpty()
                    ? "只有单表 FOR UPDATE 查询结果支持直接修改" : target.reason());
        }
        if (body.get("operations") instanceof List) {
            return applyResultOperations(workspace, editor, executionId, resultIndex, source, target, body);
        }
        List<QueryRunner.RowChange> requested = resultRowChanges(body.get("rows"));
        List<QueryRunner.RowChange> applied;
        try {
            applied = workspace.applyResultChanges(
                    editor, executionId, target, source.rows(), requested).get(30, TimeUnit.SECONDS);
        } catch (ExecutionException exception) {
            Throwable cause = exception.getCause();
            if (cause instanceof QueryExecutionException) {
                throw new ApiException("RESULT_CHANGE_REJECTED", cause.getMessage(), cause);
            }
            throw exception;
        }
        editor.recordResultChanges(executionId, resultIndex, applied);
        List<Map<String, Object>> rows = new ArrayList<Map<String, Object>>(applied.size());
        for (QueryRunner.RowChange row : applied) {
            List<Map<String, Object>> cells = new ArrayList<Map<String, Object>>(row.cells().size());
            for (QueryRunner.CellChange cell : row.cells()) {
                cells.add(ApiPayloads.map("columnIndex", cell.columnIndex(), "value", cell.value()));
            }
            rows.add(ApiPayloads.map("rowIndex", row.rowIndex(), "cells", cells));
        }
        workspace.events().emit("transaction.status", ApiPayloads.map(
                "editorId", editorId, "dirty", true, "state", "active",
                "resultChangesDirty", editor.resultChangesDirty(), "message", "结果修改已确认，等待提交事务"));
        return ApiPayloads.map("rows", rows, "transactionDirty", true,
                "resultChangesDirty", editor.resultChangesDirty());
    }

    @PostMapping("/workspaces/{workspaceId}/editors/{editorId}/results/{resultIndex}/changes/preview")
    public Map<String, Object> previewResultChanges(@PathVariable String workspaceId,
                                                     @PathVariable String editorId,
                                                     @PathVariable int resultIndex,
                                                     @RequestBody Map<String, Object> body) {
        Workspace workspace = workspaces.require(workspaceId);
        EditorSession editor = workspace.editors().require(editorId);
        UUID executionId;
        try { executionId = UUID.fromString(ApiPayloads.required(body, "executionId")); }
        catch (IllegalArgumentException exception) {
            throw new ApiException("INVALID_EXECUTION_ID", "结果执行编号无效");
        }
        StatementResult source = result(editor, executionId, resultIndex);
        ResultMutationTarget target = source.mutationTarget();
        if (target == null || !target.editableForUpdate()) {
            throw new ApiException("RESULT_NOT_EDITABLE", target == null ? "当前结果不可编辑" : target.reason());
        }
        List<QueryRunner.ResultOperation> operations = resultOperations(body.get("operations"), source);
        List<Map<String, Object>> previews = new ArrayList<Map<String, Object>>();
        for (QueryRunner.MutationPreview preview : QueryRunner.previewResultOperations(
                target, source.rows(), source.rowLocators(), operations)) {
            previews.add(ApiPayloads.map("operationId", preview.operationId(), "sql", preview.sql(),
                    "binds", preview.binds()));
        }
        return ApiPayloads.map("previews", previews);
    }

    @PostMapping(value = "/workspaces/{workspaceId}/editors/{editorId}/results/{resultIndex}/large-values",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String, Object> uploadResultLargeValue(@PathVariable String workspaceId,
                                                       @PathVariable String editorId,
                                                       @PathVariable int resultIndex,
                                                       @RequestParam String executionId,
                                                       @RequestParam int columnIndex,
                                                       @RequestPart("file") MultipartFile file) throws Exception {
        Workspace workspace = workspaces.require(workspaceId);
        EditorSession editor = workspace.editors().require(editorId);
        UUID execution = resultExecution(editor, executionId);
        StatementResult source = result(editor, execution, resultIndex);
        ResultMutationTarget.Column column = editableLargeValueColumn(source, columnIndex);
        long maximum = resultEditMaxLobBytes();
        if (file.getSize() > maximum) throw new ApiException(
                "RESULT_LOB_TOO_LARGE", "大字段草稿超过允许的最大大小");
        String token;
        try (java.io.InputStream input = file.getInputStream()) {
            token = workspace.storeLargeValueDraft(editorId, execution, resultIndex, columnIndex,
                    input, maximum);
        }
        return ApiPayloads.map("token", token, "size", workspace.largeValueDraftSize(token),
                "typeFamily", column.typeFamily());
    }

    @PostMapping("/workspaces/{workspaceId}/editors/{editorId}/results/{resultIndex}/large-value-clones")
    public Map<String, Object> cloneResultLargeValues(@PathVariable String workspaceId,
                                                       @PathVariable String editorId,
                                                       @PathVariable int resultIndex,
                                                       @RequestBody Map<String, Object> body) throws Exception {
        Workspace workspace = workspaces.require(workspaceId);
        EditorSession editor = workspace.editors().require(editorId);
        UUID execution = resultExecution(editor, ApiPayloads.required(body, "executionId"));
        StatementResult result = result(editor, execution, resultIndex);
        Object rawSources = body.get("sources");
        if (!(rawSources instanceof List)) {
            throw new ApiException("INVALID_RESULT_LOB_CLONE", "sources 必须是数组");
        }
        long maximum = resultEditMaxLobBytes();
        Set<String> cloneCells = new LinkedHashSet<String>();
        List<String> createdTokens = new ArrayList<String>();
        List<Map<String, Object>> values = new ArrayList<Map<String, Object>>();
        try {
            for (Object rawSource : (List<?>) rawSources) {
                if (!(rawSource instanceof Map)) {
                    throw new ApiException("INVALID_RESULT_LOB_CLONE", "大字段克隆来源格式无效");
                }
                @SuppressWarnings("unchecked") Map<String, Object> item = (Map<String, Object>) rawSource;
                String cloneId = ApiPayloads.required(item, "cloneId").trim();
                int columnIndex = integer(item, "columnIndex", -1);
                ResultMutationTarget.Column column = editableLargeValueColumn(result, columnIndex);
                if (cloneId.isEmpty() || !cloneCells.add(cloneId + ":" + columnIndex)) {
                    throw new ApiException("INVALID_RESULT_LOB_CLONE", "大字段克隆目标重复或无效");
                }
                Object rawOrigin = item.get("source");
                if (!(rawOrigin instanceof Map)) {
                    throw new ApiException("INVALID_RESULT_LOB_CLONE", "大字段克隆来源缺失");
                }
                @SuppressWarnings("unchecked") Map<String, Object> origin = (Map<String, Object>) rawOrigin;
                String kind = ApiPayloads.required(origin, "kind").trim().toLowerCase(Locale.ROOT);
                final String token;
                if ("row".equals(kind)) {
                    String rowId = ApiPayloads.required(origin, "rowId").trim();
                    int rowIndex = result.rowIds().indexOf(rowId);
                    if (rowIndex < 0 || rowIndex >= result.rows().size()) {
                        throw new ApiException("STALE_RESULT", "查询结果行已经过期，请重新执行");
                    }
                    token = workspace.storeLargeValueDraft(editorId, execution, resultIndex, columnIndex,
                            output -> workspace.streamResultValue(editor, execution, result.mutationTarget(),
                                    result.rows().get(rowIndex), result.rowLocators().get(rowIndex),
                                    columnIndex, output, maximum).get(120, TimeUnit.SECONDS), maximum);
                } else if ("draft".equals(kind)) {
                    token = workspace.cloneLargeValueDraft(ApiPayloads.required(origin, "token").trim(),
                            editorId, execution, resultIndex, columnIndex, maximum);
                } else {
                    throw new ApiException("INVALID_RESULT_LOB_CLONE", "不支持的大字段克隆来源");
                }
                createdTokens.add(token);
                values.add(ApiPayloads.map("cloneId", cloneId, "columnIndex", columnIndex,
                        "token", token, "size", workspace.largeValueDraftSize(token),
                        "typeFamily", column.typeFamily()));
            }
        } catch (Exception exception) {
            for (String token : createdTokens) workspace.removeLargeValueDraft(token);
            throw exception;
        }
        return ApiPayloads.map("values", values);
    }

    @GetMapping("/workspaces/{workspaceId}/editors/{editorId}/results/{resultIndex}/large-values/{rowId}/{columnIndex}")
    public ResponseEntity<StreamingResponseBody> downloadResultLargeValue(@PathVariable String workspaceId,
                                                                           @PathVariable String editorId,
                                                                           @PathVariable int resultIndex,
                                                                           @PathVariable String rowId,
                                                                           @PathVariable int columnIndex,
                                                                           @RequestParam String executionId) {
        Workspace workspace = workspaces.require(workspaceId);
        EditorSession editor = workspace.editors().require(editorId);
        UUID execution = resultExecution(editor, executionId);
        StatementResult source = result(editor, execution, resultIndex);
        ResultMutationTarget.Column column = editableLargeValueColumn(source, columnIndex);
        int rowIndex = source.rowIds().indexOf(rowId);
        if (rowIndex < 0) throw new ApiException("STALE_RESULT", "查询结果行已经过期，请重新执行");
        MediaType contentType = "clob".equals(column.typeFamily())
                ? new MediaType("text", "plain", StandardCharsets.UTF_8) : MediaType.APPLICATION_OCTET_STREAM;
        StreamingResponseBody body = output -> {
            try {
                workspace.streamResultValue(editor, execution, source.mutationTarget(), source.rows().get(rowIndex),
                        source.rowLocators().get(rowIndex), columnIndex, output, resultEditMaxLobBytes())
                        .get(120, TimeUnit.SECONDS);
            } catch (Exception exception) {
                throw new IOException("读取大字段失败", exception);
            }
        };
        return ResponseEntity.ok().contentType(contentType)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"result-value-"
                        + (rowIndex + 1) + "-" + columnIndex + "\"")
                .body(body);
    }

    @DeleteMapping("/workspaces/{workspaceId}/editors/{editorId}/results/{resultIndex}/large-value-drafts/{token}")
    public Map<String, Object> deleteResultLargeValueDraft(@PathVariable String workspaceId,
                                                            @PathVariable String editorId,
                                                            @PathVariable int resultIndex,
                                                            @PathVariable String token,
                                                            @RequestParam String executionId,
                                                            @RequestParam int columnIndex) {
        Workspace workspace = workspaces.require(workspaceId);
        EditorSession editor = workspace.editors().require(editorId);
        UUID execution = resultExecution(editor, executionId);
        workspace.requireLargeValueDraft(token, editorId, execution, resultIndex, columnIndex);
        workspace.removeLargeValueDraft(token);
        return ApiPayloads.map("deleted", true);
    }

    private Map<String, Object> applyResultOperations(Workspace workspace, EditorSession editor,
                                                       UUID executionId, int resultIndex,
                                                       StatementResult source, ResultMutationTarget target,
                                                       Map<String, Object> body) throws Exception {
        List<QueryRunner.ResultOperation> requested = resultOperations(body.get("operations"), source);
        List<String> largeValueTokens = new ArrayList<String>();
        requested = resolveLargeValueDrafts(workspace, editor, executionId, resultIndex,
                requested, largeValueTokens);
        QueryRunner.MutationBatchResult applied;
        try {
            applied = workspace.applyResultOperations(editor, executionId, target, source.rows(), source.rowLocators(), requested)
                    .get(120, TimeUnit.SECONDS);
        } catch (ExecutionException exception) {
            Throwable cause = exception.getCause();
            if (cause instanceof QueryExecutionException) {
                QueryExecutionException rejected = (QueryExecutionException) cause;
                throw new ApiException("RESULT_CHANGE_REJECTED", rejected.getMessage(),
                        ApiPayloads.map("operationId", rejected.operationId(),
                                "columnIndex", rejected.columnIndex()), rejected);
            }
            throw exception;
        }
        List<EditorSession.ResultPatch> recorded = editor.recordResultOperations(executionId, resultIndex, applied);
        for (String token : largeValueTokens) workspace.removeLargeValueDraft(token);
        List<Map<String, Object>> patches = new ArrayList<Map<String, Object>>(recorded.size());
        for (EditorSession.ResultPatch patch : recorded) {
            patches.add(ApiPayloads.map("operationId", patch.operationId(), "kind", patch.kind(),
                    "rowIndex", patch.rowIndex(), "rowId", patch.rowId(), "row", patch.row()));
        }
        workspace.events().emit("transaction.status", ApiPayloads.map(
                "editorId", editor.id().toString(), "dirty", true, "state", "active",
                "resultChangesDirty", editor.resultChangesDirty(), "message", "结果更改已应用，等待提交事务"));
        return ApiPayloads.map("appliedOperationIds", operationIds(applied),
                "hiddenOperationIds", hiddenOperationIds(applied), "rowPatches", patches,
                "transactionDirty", true, "resultChangesDirty", editor.resultChangesDirty());
    }

    @PostMapping("/workspaces/{workspaceId}/editors/{editorId}/transaction/{action}")
    public Map<String, Object> transaction(@PathVariable String workspaceId, @PathVariable String editorId,
                                            @PathVariable String action) throws Exception {
        Workspace workspace = workspaces.require(workspaceId);
        EditorSession editor = workspace.editors().require(editorId);
        ensureEditorContext(workspace, editor);
        if ("commit".equals(action)) workspace.commit(editor).get(30, TimeUnit.SECONDS);
        else if ("rollback".equals(action)) workspace.rollback(editor).get(30, TimeUnit.SECONDS);
        else throw new ApiException("INVALID_TRANSACTION_ACTION", "事务操作无效");
        String message = "commit".equals(action) ? "事务已提交" : "事务已回滚";
        workspace.events().emit("transaction.status", ApiPayloads.map(
                "editorId", editorId, "dirty", false, "state", "none",
                "resultChangesDirty", false, "message", message));
        workspaceRepository.updateTransactionState(workspaceId, editorId, "none");
        LOG.info("事务操作完成 workspace={} editor={} action={}", workspaceId, editorId, action);
        List<Map<String, Object>> resultSnapshots = new ArrayList<Map<String, Object>>();
        if ("rollback".equals(action)) {
            for (Map.Entry<UUID, QueryExecution> execution : editor.retainedExecutions().entrySet()) {
                List<StatementResult> results = execution.getValue().results();
                for (int index = 0; index < results.size(); index++) {
                    StatementResult snapshot = results.get(index);
                    if (snapshot.hasRows()) resultSnapshots.add(ApiPayloads.map(
                            "executionId", execution.getKey().toString(), "resultIndex", index,
                            "rows", snapshot.rows(), "rowIds", snapshot.rowIds()));
                }
            }
        }
        return ApiPayloads.map("dirty", false, "resultChangesDirty", false, "message", message,
                "resultSnapshots", resultSnapshots);
    }

    @PostMapping("/workspaces/{workspaceId}/sql/format")
    public Map<String, Object> format(@PathVariable String workspaceId,
                                      @RequestBody Map<String, Object> body) {
        DatabaseProvider provider = databaseFor(workspaces.require(workspaceId), body).provider();
        try {
            return ApiPayloads.map("text", provider.dialect().format(ApiPayloads.text(body, "text")));
        } catch (IllegalArgumentException exception) {
            throw new ApiException("SQL_FORMAT_UNSAFE", "无法安全格式化当前 SQL，请检查字符串、注释或转义方式", exception);
        }
    }

    @PostMapping("/workspaces/{workspaceId}/sql/compact")
    public Map<String, Object> compact(@PathVariable String workspaceId,
                                      @RequestBody Map<String, Object> body) {
        DatabaseProvider provider = databaseFor(workspaces.require(workspaceId), body).provider();
        return ApiPayloads.map("text", provider.dialect().compact(ApiPayloads.text(body, "text")));
    }

    @PostMapping("/workspaces/{workspaceId}/sql/diagnostics")
    public Map<String, Object> diagnostics(@PathVariable String workspaceId,
                                            @RequestBody Map<String, Object> body) {
        Workspace workspace = workspaces.require(workspaceId);
        String editorId = ApiPayloads.required(body, "editorId");
        EditorSession editor;
        try { editor = workspace.editors().require(editorId); }
        catch (RpcException exception) {
            throw new ApiException(exception.code(), exception.getMessage(), exception.details(), exception);
        }
        editor.touch();
        Object rawVersion = body.get("modelVersion");
        if (!(rawVersion instanceof Number)) {
            throw new ApiException("INVALID_REQUEST", "modelVersion 必须是正整数");
        }
        int modelVersion = ((Number) rawVersion).intValue();
        if (modelVersion < 1 || ((Number) rawVersion).doubleValue() != modelVersion) {
            throw new ApiException("INVALID_REQUEST", "modelVersion 必须是正整数");
        }
        String text = ApiPayloads.text(body, "text");
        SavedProfile binding = workspace.binding(editor);
        if (binding == null) {
            LOG.debug("SQL诊断完成 provider=unbound characters={} version={} diagnostics=0",
                    text.length(), modelVersion);
            return ApiPayloads.map("modelVersion", modelVersion, "providerId", "",
                    "diagnostics", Collections.emptyList());
        }

        DatabaseProvider provider = providers.require(binding.profile().providerId());
        List<SqlDiagnostic> values = new ArrayList<SqlDiagnostic>(provider.dialect().syntaxDiagnostics(text));
        for (SqlStatement statement : provider.dialect().split(text)) {
            if (!provider.dialect().requiresWhereClauseConfirmation(statement)) continue;
            int localOffset = SqlDmlRiskAnalyzer.riskyDmlKeywordOffset(statement.text());
            if (localOffset < 0) localOffset = 0;
            int start = Math.min(statement.endOffset(), statement.startOffset() + localOffset);
            int end = Math.min(statement.endOffset(), start + 6);
            values.add(new SqlDiagnostic("SQL_DML_WITHOUT_WHERE", SqlDiagnostic.CATEGORY_RISK,
                    SqlDiagnostic.SEVERITY_WARNING,
                    "当前 UPDATE/DELETE 未包含顶层 WHERE，可能影响大量数据", start, end));
        }
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        for (SqlDiagnostic diagnostic : values) result.add(sqlDiagnosticMap(diagnostic));
        LOG.debug("SQL诊断完成 provider={} characters={} version={} diagnostics={}",
                provider.id(), text.length(), modelVersion, result.size());
        return ApiPayloads.map("modelVersion", modelVersion, "providerId", provider.id(), "diagnostics", result);
    }

    @GetMapping("/workspaces/{workspaceId}/sql/completions")
    public List<Map<String, Object>> completions(@PathVariable String workspaceId,
                                                 @RequestParam(defaultValue = "") String prefix,
                                                 @RequestParam(defaultValue = "") String editorId) {
        Workspace workspace = workspaces.require(workspaceId);
        if (editorId.isEmpty()) throw new ApiException("EDITOR_REQUIRED", "SQL补全需要编辑标签上下文");
        DatabaseProvider provider = workspace.requireEditorDatabase(workspace.editors().require(editorId)).provider();
        String upper = prefix.toUpperCase(java.util.Locale.ROOT);
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        for (String keyword : provider.dialect().keywords()) {
            if (upper.isEmpty() || keyword.startsWith(upper)) result.add(ApiPayloads.map(
                    "label", keyword, "insertText", keyword, "detail", "MySQL 关键字", "kind", "keyword"));
        }
        return result;
    }

    @GetMapping("/history")
    public List<Map<String, Object>> queryHistory(@RequestParam(defaultValue = "200") int limit) throws SQLException {
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        for (QueryHistoryEntry entry : history.recent(Math.min(1000, Math.max(1, limit)))) {
            result.add(ApiPayloads.map("sql", entry.sql(), "catalog", entry.catalog(),
                    "executedAt", entry.executedAt().toString(), "durationMs", entry.durationMs(),
                    "status", entry.status(), "rowCount", entry.rowCount(),
                    "errorMessage", entry.errorMessage()));
        }
        return result;
    }

    private void prepareHistory() throws SQLException {
        history.classifyLegacy(providerId -> providers.require(providerId == null ? "mysql" : providerId).dialect());
    }

    @GetMapping("/history/search")
    public Map<String, Object> searchHistory(@RequestParam(defaultValue = "") String keyword,
            @RequestParam(defaultValue = "ALL") String category,
            @RequestParam(defaultValue = "ALL") String status,
            @RequestParam(defaultValue = "") String from, @RequestParam(defaultValue = "") String to,
            @RequestParam(defaultValue = "") String systemId, @RequestParam(defaultValue = "") String environmentId,
            @RequestParam(defaultValue = "") String profileId,
            @RequestParam(defaultValue = "executedAt") String sortBy,
            @RequestParam(defaultValue = "desc") String sortDir,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "50") int pageSize) throws SQLException {
        if (!Arrays.asList("ALL", "QUERY", "DATA_CHANGE", "STRUCTURE_CHANGE", "FAILED").contains(category)
                || !Arrays.asList("ALL", "SUCCESS", "FAILED", "CANCELLED").contains(status)
                || !Arrays.asList("executedAt", "durationMs").contains(sortBy)
                || !Arrays.asList("asc", "desc").contains(sortDir)
                || page < 1 || pageSize < 1 || pageSize > 100) {
            throw new ApiException("INVALID_HISTORY_FILTER", "查询历史筛选条件无效");
        }
        Instant start = historyInstant(from), end = historyInstant(to);
        if (start != null && end != null && !start.isBefore(end)) {
            throw new ApiException("INVALID_HISTORY_FILTER", "结束时间必须晚于开始时间");
        }
        prepareHistory();
        return history.search(keyword, category, status, start, end, systemId, environmentId, profileId, sortBy, sortDir, page, pageSize);
    }

    @GetMapping("/history/filters")
    public List<Map<String, Object>> historyFilters() throws SQLException { return history.filters(); }

    @GetMapping("/history/{id}")
    public Map<String, Object> historyDetail(@PathVariable long id) throws SQLException {
        prepareHistory();
        Map<String, Object> entry = history.detail(id);
        if (entry == null) throw new ApiException("HISTORY_NOT_FOUND", "历史记录已过期或不存在，请刷新列表");
        return entry;
    }

    @DeleteMapping("/history/{id}")
    public Map<String, Object> deleteHistory(@PathVariable long id) throws SQLException {
        boolean deleted = history.delete(id);
        return ApiPayloads.map("deleted", deleted);
    }

    @DeleteMapping("/history")
    public Map<String, Object> clearHistory() throws SQLException {
        int deletedCount = history.clear();
        return ApiPayloads.map("deletedCount", deletedCount);
    }

    private static Instant historyInstant(String value) {
        try { return value == null || value.isEmpty() ? null : Instant.parse(value); }
        catch (java.time.DateTimeException error) { throw new ApiException("INVALID_HISTORY_FILTER", "查询历史时间范围无效"); }
    }

    @GetMapping("/settings")
    public Map<String, String> getSettings() throws SQLException { return readSettings(); }

    @PutMapping("/settings")
    public Map<String, Object> updateSettings(@RequestBody Map<String, Object> body) throws SQLException {
        String key = ApiPayloads.required(body, "key");
        String value = ApiPayloads.text(body, "value");
        if (!SETTING_KEYS.contains(key)) throw new ApiException("INVALID_SETTING", "不支持的设置项");
        if ("files.sortField".equals(key) && !Arrays.asList("name", "modifiedAt", "createdAt", "type").contains(value))
            throw new ApiException("INVALID_SETTING", "文件排序字段无效");
        if ("files.sortDirection".equals(key) && !Arrays.asList("asc", "desc").contains(value))
            throw new ApiException("INVALID_SETTING", "文件排序方向无效");
        if ("layout.fileRecentHeight".equals(key)) {
            try {
                double height=Double.parseDouble(value);
                if (!Double.isFinite(height) || height<0 || height>10000) throw new NumberFormatException();
            } catch (NumberFormatException invalid) { throw new ApiException("INVALID_SETTING", "最近打开高度无效"); }
        }
        if ("performance.autoMemoryReclaimEnabled".equals(key) && !Arrays.asList("true", "false").contains(value))
            throw new ApiException("INVALID_SETTING", "自动内存回收开关无效");
        if ("performance.memoryReclaimThresholdRows".equals(key)) {
            try {
                int rows = Integer.parseInt(value);
                if (rows < 1 || rows > 10_000_000) throw new NumberFormatException();
            } catch (NumberFormatException invalid) {
                throw new ApiException("INVALID_SETTING", "内存回收阈值必须在 1 到 10000000 行之间");
            }
        }
        if ("ui.theme".equals(key) && !Arrays.asList("system", "light", "dark").contains(value)) {
            throw new ApiException("INVALID_SETTING", "主题设置无效");
        }
        if ("result.maxRows".equals(key)) {
            try {
                int maxRows = Integer.parseInt(value);
                if (maxRows < 1 || maxRows > 100_000) throw new NumberFormatException();
                workspaces.setMaxRows(maxRows);
            } catch (NumberFormatException exception) {
                throw new ApiException("INVALID_SETTING", "结果行数必须在 1 到 100000 之间");
            }
        }
        if ("result.autoRefreshIntervalSeconds".equals(key)) {
            try {
                int seconds = Integer.parseInt(value);
                if (seconds < 1 || seconds > 3_600) throw new NumberFormatException();
            } catch (NumberFormatException exception) {
                throw new ApiException("INVALID_SETTING", "定时刷新周期必须在 1 到 3600 秒之间");
            }
        }
        if ("result.streamBatchRows".equals(key)) {
            try {
                int streamBatchRows = Integer.parseInt(value);
                if (streamBatchRows < 1 || streamBatchRows > 1_000) throw new NumberFormatException();
                workspaces.setStreamBatchRows(streamBatchRows);
            } catch (NumberFormatException exception) {
                throw new ApiException("INVALID_SETTING", "流式推送行数必须在 1 到 1000 之间");
            }
        }
        if ("result.seniorModeFontSize".equals(key) && !isValidSeniorModeFontSize(value)) {
            throw new ApiException("INVALID_SETTING", "老年模式默认字号必须是 20 到 36 之间的偶数");
        }
        if ("result.clobMaxCharacters".equals(key)) {
            try {
                int characters = Integer.parseInt(value);
                if (characters < QueryRunner.MIN_CLOB_MAX_CHARACTERS
                        || characters > QueryRunner.MAX_CLOB_MAX_CHARACTERS) {
                    throw new NumberFormatException();
                }
                workspaces.setClobMaxCharacters(characters);
            } catch (NumberFormatException exception) {
                throw new ApiException("INVALID_SETTING", "CLOB 长度必须在 1 到 1000000 字符之间");
            }
        }
        if ("result.columnLayoutScope".equals(key) && !Arrays.asList("result", "editor").contains(value)) {
            throw new ApiException("INVALID_SETTING", "列布局范围设置无效");
        }
        if ("result.copyHeaderOnDoubleClick".equals(key) && !Arrays.asList("true", "false").contains(value)) {
            throw new ApiException("INVALID_SETTING", "双击复制列名设置无效");
        }
        if (("result.jumpToLastOnFiveClicks".equals(key) || "result.headerSortingEnabled".equals(key) || "result.headerFilteringEnabled".equals(key)
                || "result.showColumnRemarksInHeader".equals(key)
                || "result.zebraStripesEnabled".equals(key) || "result.compareCaseSensitive".equals(key)
                || "result.columnJumpPanelPinned".equals(key)
                || "statusBar.showSelectedColumnRemarks".equals(key))
                && !Arrays.asList("true", "false").contains(value)) {
            throw new ApiException("INVALID_SETTING", "开关设置无效");
        }
        if ("result.compareHighlightMode".equals(key)
                && !Arrays.asList("identical", "different").contains(value)) {
            throw new ApiException("INVALID_SETTING", "记录比较高亮方式设置无效");
        }
        if ("result.compareScope".equals(key) && !Arrays.asList("column", "record").contains(value)) {
            throw new ApiException("INVALID_SETTING", "记录比较范围设置无效");
        }
        if ("result.scrollOptimizationBufferScreens".equals(key)) {
            try {
                double screens = Double.parseDouble(value);
                if (!Double.isFinite(screens) || screens < 0.5 || screens > 3
                        || Math.abs(screens * 2 - Math.rint(screens * 2)) > 0.000_001) {
                    throw new NumberFormatException();
                }
            } catch (NumberFormatException exception) {
                throw new ApiException("INVALID_SETTING", "预渲染缓冲必须在 0.5 到 3 屏之间，并以 0.5 屏递增");
            }
        }
        if ("editor.objectInspectorOpacity".equals(key)) {
            try {
                int opacity = Integer.parseInt(value);
                if (opacity < 1 || opacity > 100) throw new NumberFormatException();
            } catch (NumberFormatException exception) {
                throw new ApiException("INVALID_SETTING", "对象结构窗口透明度必须在 1 到 100 之间");
            }
        }
        if ("result.edit.maxLobBytes".equals(key)) {
            try {
                long bytes = Long.parseLong(value);
                if (bytes < 1_048_576L || bytes > 1_073_741_824L) throw new NumberFormatException();
            } catch (NumberFormatException exception) {
                throw new ApiException("INVALID_SETTING", "结果大字段上限必须在 1 MiB 到 1 GiB 之间");
            }
        }
        if ("result.copySeparator".equals(key)
                && !Arrays.asList("comma", "tab", "semicolon", "pipe").contains(value)) {
            throw new ApiException("INVALID_SETTING", "复制分隔符设置无效");
        }
        if ("connection.maxActiveSessions".equals(key)) {
            try {
                int maximum = Integer.parseInt(value);
                if (maximum < 1 || maximum > 100) throw new NumberFormatException();
                workspaces.setMaxActiveSessions(maximum);
            } catch (NumberFormatException exception) {
                throw new ApiException("INVALID_SETTING", "最大活动链接数必须在 1 到 100 之间");
            }
        }
        if ("connection.autoCommit".equals(key)) {
            if (!Arrays.asList("true", "false").contains(value)) {
                throw new ApiException("INVALID_SETTING", "自动提交事务设置无效");
            }
            workspaces.setAutoCommit(Boolean.parseBoolean(value));
        }
        if ("connection.idleTimeoutMinutes".equals(key)) {
            try {
                int minutes = Integer.parseInt(value);
                if (minutes < 1 || minutes > 1_440) throw new NumberFormatException();
                workspaces.setIdleTimeoutMinutes(minutes);
            } catch (NumberFormatException exception) {
                throw new ApiException("INVALID_SETTING", "空闲链接回收时间必须在 1 到 1440 分钟之间");
            }
        }
        if ("connection.transactionDisconnectRollbackMinutes".equals(key)) {
            try {
                int minutes = Integer.parseInt(value);
                if (minutes < 1 || minutes > 1_440) throw new NumberFormatException();
                workspaces.setTransactionRollbackMinutes(minutes);
            } catch (NumberFormatException exception) {
                throw new ApiException("INVALID_SETTING", "事务断连回滚时间必须在 1 到 1440 分钟之间");
            }
        }
        if ("editor.completionCandidateLimit".equals(key)) {
            try {
                int limit = Integer.parseInt(value);
                if (limit < 10 || limit > 1_000) throw new NumberFormatException();
            } catch (NumberFormatException exception) {
                throw new ApiException("INVALID_SETTING", "补全候选词数量必须在 10 到 1000 之间");
            }
        }
        if ("editor.completionPreciseMatchingEnabled".equals(key)
                && !Arrays.asList("true", "false").contains(value)) {
            throw new ApiException("INVALID_SETTING", "精准匹配设置无效");
        }
        if (("editor.minimapEnabled".equals(key) || "editor.wordWrapEnabled".equals(key)
                || "editor.rainbowBracketsEnabled".equals(key)
                || "editor.sqlDiagnosticsEnabled".equals(key)
                || "editor.dangerousStatementWarningEnabled".equals(key)
                || "editor.continueOnError".equals(key))
                && !Arrays.asList("true", "false").contains(value)) {
            throw new ApiException("INVALID_SETTING", "编辑器开关设置无效");
        }
        if ("editor.completionSnippets".equals(key)) validateCompletionSnippets(value);
        if ("editor.executionWarningMinutes".equals(key)) value = validateExecutionWarningMinutes(value);
        if ("appearance.colorSchemes".equals(key)) validateColorSchemeSettings(value);
        if ("keyboard.shortcuts".equals(key)) value = validateShortcutSettings(value);
        if (key.startsWith("performance.")) {
            synchronized (memoryReclaimSettingsLock) {
                settings.put(key, value);
                Map<String, String> saved = readSettings();
                workspaces.updateMemoryReclaimSettings("true".equals(saved.get("performance.autoMemoryReclaimEnabled")),
                        Integer.parseInt(saved.get("performance.memoryReclaimThresholdRows")));
            }
        } else settings.put(key, value);
        if ("editor.dangerousStatementWarningEnabled".equals(key)) workspaces.clearRiskConfirmations();
        return ApiPayloads.map("key", key, "value", value);
    }

    @SuppressWarnings("unchecked")
    private String validateExecutionWarningMinutes(String value) {
        if (value == null || value.length() > 8 * 1024) {
            throw new ApiException("INVALID_SETTING", "SQL执行超时预警设置内容过长");
        }
        final List<Object> minutes;
        try {
            Object parsed = objectMapper.readValue(value, Object.class);
            if (!(parsed instanceof List)) throw new IllegalArgumentException();
            minutes = (List<Object>) parsed;
        } catch (Exception exception) {
            throw new ApiException("INVALID_SETTING", "SQL执行超时预警设置必须是整数数组");
        }
        if (minutes.size() > 20) throw new ApiException("INVALID_SETTING", "SQL执行超时预警最多配置20个时间");
        Set<Integer> normalized = new java.util.TreeSet<Integer>();
        for (Object item : minutes) {
            if (!(item instanceof Number)) throw new ApiException("INVALID_SETTING", "SQL执行超时预警时间必须是整数");
            Number number = (Number) item;
            double numeric = number.doubleValue();
            if (!Double.isFinite(numeric) || numeric != Math.rint(numeric)
                    || numeric < 1 || numeric > 1_440) {
                throw new ApiException("INVALID_SETTING", "SQL执行超时预警时间必须在1到1440分钟之间");
            }
            normalized.add(Integer.valueOf((int) numeric));
        }
        try {
            return objectMapper.writeValueAsString(normalized);
        } catch (Exception exception) {
            throw new ApiException("INVALID_SETTING", "SQL执行超时预警设置无法保存");
        }
    }

    @SuppressWarnings("unchecked")
    private void validateCompletionSnippets(String value) {
        if (value == null || value.length() > 256 * 1024) {
            throw new ApiException("INVALID_SETTING", "SQL片段设置内容过长");
        }
        final List<Object> snippets;
        try {
            Object parsed = objectMapper.readValue(value, Object.class);
            if (!(parsed instanceof List)) throw new IllegalArgumentException();
            snippets = (List<Object>) parsed;
        } catch (Exception exception) {
            throw new ApiException("INVALID_SETTING", "SQL片段设置格式无效");
        }
        if (snippets.size() > 100) throw new ApiException("INVALID_SETTING", "SQL片段数量不能超过100条");
        Set<String> ids = new LinkedHashSet<String>();
        Set<String> triggers = new LinkedHashSet<String>();
        for (Object item : snippets) {
            if (!(item instanceof Map)) throw new ApiException("INVALID_SETTING", "SQL片段结构无效");
            Map<String, Object> snippet = (Map<String, Object>) item;
            if (!COMPLETION_SNIPPET_FIELDS.equals(snippet.keySet())) {
                throw new ApiException("INVALID_SETTING", "SQL片段包含未知字段");
            }
            Object idValue = snippet.get("id");
            Object triggerValue = snippet.get("trigger");
            Object remarksValue = snippet.get("remarks");
            Object sqlValue = snippet.get("sql");
            if (!(idValue instanceof String) || !(triggerValue instanceof String)
                    || !(remarksValue instanceof String) || !(sqlValue instanceof String)) {
                throw new ApiException("INVALID_SETTING", "SQL片段字段类型无效");
            }
            String id = (String) idValue;
            try {
                UUID.fromString(id);
            } catch (IllegalArgumentException exception) {
                throw new ApiException("INVALID_SETTING", "SQL片段ID无效");
            }
            if (!ids.add(id)) throw new ApiException("INVALID_SETTING", "SQL片段ID不能重复");
            String trigger = ((String) triggerValue).trim();
            int triggerLength = trigger.codePointCount(0, trigger.length());
            if (triggerLength < 1 || triggerLength > 64 || !trigger.matches("[\\p{L}\\p{N}_$]+")) {
                throw new ApiException("INVALID_SETTING", "SQL片段提示词无效");
            }
            String normalizedTrigger = trigger.toLowerCase(Locale.ROOT);
            if (!triggers.add(normalizedTrigger)) {
                throw new ApiException("INVALID_SETTING", "SQL片段提示词不能重复");
            }
            String remarks = (String) remarksValue;
            if (remarks.codePointCount(0, remarks.length()) > 200) {
                throw new ApiException("INVALID_SETTING", "SQL片段备注不能超过200个字符");
            }
            String sql = (String) sqlValue;
            if (sql.trim().isEmpty() || sql.length() > 64 * 1024) {
                throw new ApiException("INVALID_SETTING", "SQL片段内容不能为空且不能超过64 KiB");
            }
            validateCompletionSnippetVariables(sql);
        }
    }

    @SuppressWarnings("unchecked")
    private void validateColorSchemeSettings(String value) {
        if (value == null || value.length() > 64 * 1024) {
            throw new ApiException("INVALID_SETTING", "配色方案设置内容过长");
        }
        final Map<String, Object> root;
        try {
            root = objectMapper.readValue(value, Map.class);
        } catch (Exception exception) {
            throw new ApiException("INVALID_SETTING", "配色方案设置必须是有效 JSON");
        }
        requireInteger(root, "version", 1, 4, "配色方案版本");
        int version = ((Number) root.get("version")).intValue();
        if (version >= 4) {
            requireKeys(root, setOf("version", "uiFontFamily", "light", "dark"), "配色方案");
            requireFont(root, "uiFontFamily", "界面");
        } else {
            requireKeys(root, setOf("version", "light", "dark"), "配色方案");
        }
        validateColorSchemeMode(requiredMap(root, "light", "亮色方案"), "亮色方案", version);
        validateColorSchemeMode(requiredMap(root, "dark", "深色方案"), "深色方案", version);
    }

    private void validateColorSchemeMode(Map<String, Object> mode, String label, int version) {
        requireKeys(mode, setOf("presetId", "editor", "result"), label);
        requireText(mode, "presetId", label + "预设标识", 64);
        validateEditorColorScheme(requiredMap(mode, "editor", label + "编辑器"), label + "编辑器");
        validateResultColorScheme(requiredMap(mode, "result", label + "结果集"), label + "结果集", version);
    }

    private void validateEditorColorScheme(Map<String, Object> editor, String label) {
        requireKeys(editor, setOf("fontFamily", "fontSize", "lineHeight", "background", "foreground",
                "keyword", "identifier", "string", "number", "comment", "quotedIdentifier", "lineNumber",
                "activeLineNumber", "cursor", "selection", "lineHighlight"), label);
        requireFont(editor, "fontFamily", label);
        requireInteger(editor, "fontSize", 10, 24, label + "字号");
        requireInteger(editor, "lineHeight", 14, 36, label + "行高");
        for (String key : Arrays.asList("background", "foreground", "lineNumber", "activeLineNumber", "cursor",
                "selection", "lineHighlight")) requireColor(editor, key, label);
        for (String key : Arrays.asList("keyword", "identifier", "string", "number", "comment", "quotedIdentifier")) {
            validateTextStyle(requiredMap(editor, key, label + key), label + key);
        }
    }

    private void validateResultColorScheme(Map<String, Object> result, String label, int version) {
        Set<String> keys;
        if (version == 1) {
            keys = setOf("fontFamily", "fontSize", "background", "headerBackground", "cell", "header",
                    "nullValue", "binaryValue", "rowNumber", "selectionBackground", "selectionBorder");
        } else if (version == 2) {
            keys = setOf("fontFamily", "fontSize", "background", "stripeBackground", "headerBackground", "cell", "header",
                    "nullValue", "binaryValue", "rowNumber", "selectionBackground", "selectionBorder",
                    "compareHighlightBackground");
        } else {
            keys = setOf("loadingAnimation", "fontFamily", "fontSize", "background", "stripeBackground",
                    "headerBackground", "cell", "header", "nullValue", "binaryValue", "rowNumber",
                    "selectionBackground", "selectionBorder", "compareHighlightBackground");
        }
        requireKeys(result, keys, label);
        requireFont(result, "fontFamily", label);
        requireInteger(result, "fontSize", 10, 24, label + "字号");
        for (String key : Arrays.asList("background", "headerBackground", "selectionBackground", "selectionBorder")) {
            requireColor(result, key, label);
        }
        if (version >= 2) {
            requireColor(result, "stripeBackground", label);
            requireColor(result, "compareHighlightBackground", label);
        }
        if (version >= 3) {
            Object loadingAnimation = result.get("loadingAnimation");
            if (!(loadingAnimation instanceof String)
                    || !Arrays.asList("dbstudio", "wave-physics", "sql-timeline").contains(loadingAnimation)) {
                throw new ApiException("INVALID_SETTING", label + "Loading动画无效");
            }
        }
        for (String key : Arrays.asList("cell", "header", "nullValue", "binaryValue", "rowNumber")) {
            validateTextStyle(requiredMap(result, key, label + key), label + key);
        }
    }

    private void validateTextStyle(Map<String, Object> style, String label) {
        requireKeys(style, setOf("color", "bold", "italic"), label);
        requireColor(style, "color", label);
        requireBoolean(style, "bold", label);
        requireBoolean(style, "italic", label);
    }

    private static Set<String> setOf(String... values) {
        return new LinkedHashSet<String>(Arrays.asList(values));
    }

    private static void requireKeys(Map<String, Object> map, Set<String> expected, String label) {
        if (map == null || !map.keySet().equals(expected)) {
            throw new ApiException("INVALID_SETTING", label + "字段不完整或包含未知字段");
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> requiredMap(Map<String, Object> map, String key, String label) {
        Object value = map.get(key);
        if (!(value instanceof Map)) throw new ApiException("INVALID_SETTING", label + "格式无效");
        return (Map<String, Object>) value;
    }

    private static void requireText(Map<String, Object> map, String key, String label, int maxLength) {
        Object value = map.get(key);
        if (!(value instanceof String) || ((String) value).isEmpty() || ((String) value).length() > maxLength) {
            throw new ApiException("INVALID_SETTING", label + "无效");
        }
    }

    private static void requireFont(Map<String, Object> map, String key, String label) {
        Object value = map.get(key);
        if (!(value instanceof String) || !Arrays.asList(
                "system-ui", "microsoft-yahei", "pingfang-sc", "noto-sans-sc", "segoe-ui", "inter",
                "system-mono", "sf-mono", "menlo", "monaco", "cascadia-mono", "consolas", "jetbrains-mono", "fira-code"
        ).contains(value)) {
            throw new ApiException("INVALID_SETTING", label + "字体无效");
        }
    }

    private static void requireColor(Map<String, Object> map, String key, String label) {
        Object value = map.get(key);
        if (!(value instanceof String) || !((String) value).matches("#[0-9A-Fa-f]{6}")) {
            throw new ApiException("INVALID_SETTING", label + "颜色无效");
        }
    }

    private static void requireBoolean(Map<String, Object> map, String key, String label) {
        if (!(map.get(key) instanceof Boolean)) throw new ApiException("INVALID_SETTING", label + "开关无效");
    }

    private static void requireInteger(Map<String, Object> map, String key, int minimum, int maximum, String label) {
        Object value = map.get(key);
        if (!(value instanceof Number)) throw new ApiException("INVALID_SETTING", label + "无效");
        double number = ((Number) value).doubleValue();
        if (!Double.isFinite(number) || number != Math.rint(number) || number < minimum || number > maximum) {
            throw new ApiException("INVALID_SETTING", label + "超出范围");
        }
    }

    private void validateCompletionSnippetVariables(String sql) {
        for (int index = 0; index < sql.length(); index++) {
            if (sql.charAt(index) != '$' || index + 1 >= sql.length() || sql.charAt(index + 1) != '{') {
                continue;
            }
            int variableStart = index;
            int nameStart = index + 2;
            int closingBrace = sql.indexOf('}', nameStart);
            if (closingBrace < 0) {
                throw completionSnippetVariableError(sql, variableStart, "变量缺少结束符 }");
            }
            int nestedVariable = sql.indexOf("${", nameStart);
            if (nestedVariable >= 0 && nestedVariable < closingBrace) {
                throw completionSnippetVariableError(sql, nestedVariable, "变量不能嵌套");
            }
            if (nameStart == closingBrace) {
                throw completionSnippetVariableError(sql, nameStart, "变量名不能为空");
            }
            int characterIndex = 0;
            for (int offset = nameStart; offset < closingBrace;) {
                int codePoint = sql.codePointAt(offset);
                boolean valid = characterIndex == 0
                        ? codePoint == '_' || Character.isLetter(codePoint)
                        : codePoint == '_' || Character.isLetter(codePoint) || Character.isDigit(codePoint);
                if (!valid) {
                    throw completionSnippetVariableError(sql, offset, characterIndex == 0
                            ? "变量名必须以字母或下划线开头"
                            : "变量名只能包含字母、数字和下划线");
                }
                offset += Character.charCount(codePoint);
                characterIndex++;
            }
            index = closingBrace;
        }
    }

    private ApiException completionSnippetVariableError(String sql, int offset, String message) {
        int characterPosition = sql.codePointCount(0, offset) + 1;
        return new ApiException("INVALID_SETTING",
                "SQL片段变量语法无效（第" + characterPosition + "个字符）：" + message);
    }

    @SuppressWarnings("unchecked")
    private String validateShortcutSettings(String value) {
        if (value == null || value.length() > 8_192) {
            throw new ApiException("INVALID_SETTING", "快捷键设置内容过长");
        }
        final Map<String, Object> bindings;
        try {
            Object parsed = objectMapper.readValue(value, Object.class);
            if (!(parsed instanceof Map)) throw new IllegalArgumentException();
            bindings = (Map<String, Object>) parsed;
        } catch (Exception exception) {
            throw new ApiException("INVALID_SETTING", "快捷键设置格式无效");
        }
        Set<String> used = new LinkedHashSet<String>();
        Map<String, Object> sanitized = new LinkedHashMap<String, Object>();
        for (Map.Entry<String, Object> entry : bindings.entrySet()) {
            // Older clients may still persist the removed export actions; drop them during migration.
            if (LEGACY_SHORTCUT_ACTION_IDS.contains(entry.getKey())) continue;
            if (!SHORTCUT_ACTION_IDS.contains(entry.getKey())) {
                throw new ApiException("INVALID_SETTING", "快捷键操作无效");
            }
            if (entry.getValue() == null) continue;
            if (!(entry.getValue() instanceof String)) {
                throw new ApiException("INVALID_SETTING", "快捷键绑定必须是字符串或 null");
            }
            String binding = (String) entry.getValue();
            if (!isValidShortcutBinding(binding) || RESERVED_SHORTCUTS.contains(binding)) {
                throw new ApiException("INVALID_SETTING", "快捷键组合无效或已被系统保留");
            }
            if (!used.add(binding)) {
                throw new ApiException("INVALID_SETTING", "一个快捷键只能绑定一个操作");
            }
            sanitized.put(entry.getKey(), binding);
        }
        for (Map.Entry<String, Object> entry : bindings.entrySet()) {
            if (SHORTCUT_ACTION_IDS.contains(entry.getKey()) && entry.getValue() == null) {
                sanitized.put(entry.getKey(), null);
            }
        }
        try {
            return serializeShortcutBindings(sanitized);
        } catch (Exception exception) {
            throw new ApiException("INVALID_SETTING", "快捷键设置格式无效", exception);
        }
    }

    private String serializeShortcutBindings(Map<String, Object> bindings) throws com.fasterxml.jackson.core.JsonProcessingException {
        // null explicitly disables a shortcut, including an action with a non-null default.
        // The application's NON_NULL response policy must not discard this persisted state.
        return objectMapper.copy().setSerializationInclusion(com.fasterxml.jackson.annotation.JsonInclude.Include.ALWAYS)
                .writeValueAsString(bindings);
    }

    private static boolean isValidShortcutBinding(String binding) {
        if (binding == null || binding.isEmpty() || binding.length() > 64) return false;
        String[] parts = binding.split("\\+", -1);
        if (parts.length == 0) return false;
        int modifierOrder = -1;
        Set<String> modifiers = new LinkedHashSet<String>();
        for (int index = 0; index < parts.length - 1; index++) {
            String modifier = parts[index];
            int currentOrder = "Mod".equals(modifier) ? 0 : "Alt".equals(modifier) ? 1
                    : "Shift".equals(modifier) ? 2 : -1;
            if (currentOrder <= modifierOrder || !modifiers.add(modifier)) return false;
            modifierOrder = currentOrder;
        }
        String key = parts[parts.length - 1];
        boolean functionKey = key.matches("F(?:[1-9]|1[0-2])");
        boolean alphaNumeric = key.matches("[A-Z0-9]");
        boolean named = SHORTCUT_NAMED_KEYS.contains(key);
        if ("Escape".equals(key)) return "Shift+Escape".equals(binding);
        if (!functionKey && !alphaNumeric && !named) return false;
        return functionKey || !modifiers.isEmpty();
    }

    @PostMapping(value = "/workspaces/{workspaceId}/csv/uploads", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String, Object> uploadCsv(@PathVariable String workspaceId,
                                         @RequestPart("file") MultipartFile file) throws Exception {
        if (file.isEmpty()) throw new ApiException("EMPTY_UPLOAD", "请选择非空的 CSV 或 TSV 文件");
        Workspace workspace = workspaces.require(workspaceId);
        Path path = workspace.storeUpload(file.getOriginalFilename(), file.getInputStream());
        LOG.info("CSV文件已上传 workspace={} name={} bytes={}", workspaceId, file.getOriginalFilename(), file.getSize());
        String delimiter = path.getFileName().toString().toLowerCase(java.util.Locale.ROOT).endsWith(".tsv") ? "\t" : ",";
        return ApiPayloads.map("uploadId", workspace.uploadId(path), "name", file.getOriginalFilename(),
                "delimiter", delimiter);
    }

    @PostMapping("/workspaces/{workspaceId}/csv/preview")
    public Map<String, Object> previewCsv(@PathVariable String workspaceId,
                                          @RequestBody Map<String, Object> body) throws Exception {
        Workspace workspace = workspaces.require(workspaceId);
        String uploadId = ApiPayloads.required(body, "uploadId");
        Charset charset = Charset.forName(ApiPayloads.text(body, "charset").isEmpty()
                ? "UTF-8" : ApiPayloads.text(body, "charset"));
        char delimiter = delimiter(body);
        CsvService.Preview preview = csv.preview(workspace.requireUpload(uploadId), charset, delimiter, 5);
        LOG.info("CSV预览完成 workspace={} uploadId={} rows={} columns={}", workspaceId, uploadId,
                preview.rows().size(), preview.headers().size());
        return ApiPayloads.map("uploadId", uploadId, "name", workspace.requireUpload(uploadId).getFileName().toString(),
                "delimiter", String.valueOf(delimiter), "charset", charset.name(),
                "headers", preview.headers(), "rows", preview.rows());
    }

    @PostMapping("/workspaces/{workspaceId}/csv/imports")
    public Map<String, Object> importCsv(@PathVariable final String workspaceId,
                                         @RequestBody final Map<String, Object> body) {
        final Workspace workspace = workspaces.require(workspaceId);
        final String uploadId = ApiPayloads.required(body, "uploadId");
        final String table = ApiPayloads.required(body, "table");
        final Charset charset = Charset.forName(ApiPayloads.text(body, "charset").isEmpty()
                ? "UTF-8" : ApiPayloads.text(body, "charset"));
        final char delimiter = delimiter(body);
        final Map<String, String> mapping = stringMap(ApiPayloads.object(body, "mapping"));
        String taskId = workspace.startTask("csv.import", id -> {
            String editorId = ApiPayloads.required(body, "editorId");
            EditorSession editor = workspace.editors().require(editorId);
            DatabaseContext context = workspace.requireEditorDatabase(editor);
            try (DatabaseSession session = context.openEditorSession()) {
                String catalog = "sqlite".equals(context.profile().providerId())
                        ? (session.currentCatalog().isEmpty() ? "main" : session.currentCatalog())
                        : context.profile().setting("database");
                long rows = csv.importFile(session, context.provider().dialect(),
                        catalog, context.profile().setting("schema"), table,
                        workspace.requireUpload(uploadId),
                        charset, delimiter, mapping, count -> workspace.events().emit("task.progress",
                                ApiPayloads.map("taskId", id, "message", "已导入 " + count + " 行", "rows", count)));
                session.commit();
                LOG.info("CSV导入任务完成 workspace={} task={} editor={} rows={}", workspaceId, id, editorId, rows);
                return ApiPayloads.map("rows", rows);
            } finally {
                workspace.removeUpload(uploadId);
            }
        });
        return ApiPayloads.map("taskId", taskId);
    }

    @PostMapping("/workspaces/{workspaceId}/result-exports")
    public ResponseEntity<StreamingResponseBody> exportResult(@PathVariable String workspaceId,
                                                               @RequestBody Map<String, Object> body,
                                                               javax.servlet.http.HttpServletRequest servletRequest) {
        final Workspace workspace = workspaces.require(workspaceId);
        final String editorId = ApiPayloads.required(body, "editorId");
        final EditorSession editor = workspace.editors().require(editorId);
        rejectPendingResultChanges(editor, "导出");
        ensureEditorContext(workspace, editor);
        final String format = ApiPayloads.required(body, "format").toLowerCase(Locale.ROOT);
        if (!Arrays.asList("csv", "excel", "sql").contains(format)) {
            throw new ApiException("INVALID_EXPORT_FORMAT", "导出格式必须是 csv、excel 或 sql");
        }
        final String scope = ApiPayloads.required(body, "scope").toLowerCase(Locale.ROOT);
        if (!"visible".equals(scope) && !"full".equals(scope)) {
            throw new ApiException("INVALID_EXPORT_SCOPE", "导出范围必须是 visible 或 full");
        }
        final ResultExportHeaderOptions headerOptions;
        try {
            headerOptions = ResultExportHeaderOptions.fromMap(ApiPayloads.object(body, "headerOptions"));
        } catch (IllegalArgumentException exception) {
            throw new ApiException("INVALID_EXPORT_OPTIONS", exception.getMessage());
        }
        final boolean includeSourceSql = parseIncludeSourceSql(body == null ? null : body.get("includeSourceSql"));
        final DatabaseContext context = workspace.requireEditorDatabase(editor);
        final List<ResultExportService.ExportTarget> targets = new ArrayList<ResultExportService.ExportTarget>();
        final Set<UUID> executionIds = new LinkedHashSet<UUID>();
        Object rawTargets = body == null ? null : body.get("targets");
        if (rawTargets instanceof List) {
            List<?> rawList = (List<?>) rawTargets;
            if (rawList.isEmpty()) {
                throw new ApiException("INVALID_EXPORT_TARGET", "导出目标不能为空");
            }
            for (Object item : rawList) {
                if (!(item instanceof Map)) {
                    throw new ApiException("INVALID_EXPORT_TARGET", "导出目标格式无效");
                }
                @SuppressWarnings("unchecked")
                Map<String, Object> entry = (Map<String, Object>) item;
                targets.add(parseExportTarget(editor, entry, scope, executionIds));
            }
        } else {
            targets.add(parseExportTarget(editor, body, scope, executionIds));
        }
        if ("sql".equals(format)) {
            if (targets.size() == 1) {
                ResultExportService.ExportTarget single = targets.get(0);
                if (!resultExports.canExportSql(single.source(), single.columnIndices(), context.provider().dialect())) {
                    throw new ApiException("SQL_EXPORT_UNSUPPORTED", "当前结果无法可靠映射到单一目标表");
                }
            } else {
                boolean anySupported = false;
                for (ResultExportService.ExportTarget target : targets) {
                    if (resultExports.canExportSql(target.source(), target.columnIndices(), context.provider().dialect())) {
                        anySupported = true;
                        break;
                    }
                }
                if (!anySupported) {
                    throw new ApiException("SQL_EXPORT_UNSUPPORTED", "当前结果均无法可靠映射到单一目标表");
                }
            }
        }
        final List<UUID> acquiredExecutions = new ArrayList<UUID>(executionIds.size());
        try {
            for (UUID executionId : executionIds) {
                workspace.beginResultExport(editor, executionId);
                acquiredExecutions.add(executionId);
            }
        } catch (RuntimeException failure) {
            for (UUID executionId : acquiredExecutions) {
                workspace.endResultExport(editor, executionId);
            }
            throw failure;
        }
        final java.util.concurrent.atomic.AtomicInteger exportState = new java.util.concurrent.atomic.AtomicInteger();
        final Runnable abandonBeforeStart = () -> {
            if (exportState.compareAndSet(0, 2)) {
                for (UUID executionId : acquiredExecutions) {
                    workspace.endResultExport(editor, executionId);
                }
            }
        };
        try {
            org.springframework.web.context.request.async.WebAsyncUtils.getAsyncManager(servletRequest)
                    .registerCallableInterceptor(new Object(), new org.springframework.web.context.request.async.CallableProcessingInterceptor() {
                        @Override public <T> void afterCompletion(org.springframework.web.context.request.NativeWebRequest request,
                                                                  java.util.concurrent.Callable<T> task) {
                            abandonBeforeStart.run();
                        }
                    });
        } catch (RuntimeException failure) { abandonBeforeStart.run(); throw failure; }
        StreamingResponseBody responseBody = output -> {
            if (!exportState.compareAndSet(0, 1)) return;
            try {
                if ("full".equals(scope)) {
                    try (DatabaseSession session = context.openEditorSession()) {
                        LOG.info("结果完整导出开始 workspace={} editor={} format={} targets={} sqlFingerprint={}",
                                workspaceId, editorId, format, targets.size(),
                                SqlLogSupport.fingerprint(targets.get(0).source().sql()));
                        resultExports.writeFullTargets(session, targets, output, format,
                                context.provider().dialect(), headerOptions, includeSourceSql);
                    }
                } else {
                    resultExports.writeLoadedTargets(targets, output, format,
                            context.provider().dialect(), headerOptions, includeSourceSql);
                }
            } catch (SQLException exception) {
                throw new IOException("完整导出失败：" + SqlLogSupport.sanitizeMessage(exception.getMessage()), exception);
            } finally {
                if (exportState.getAndSet(2) == 1) {
                    for (UUID executionId : acquiredExecutions) {
                        workspace.endResultExport(editor, executionId);
                    }
                }
            }
        };
        boolean multi = targets.size() > 1;
        boolean zipCsv = multi && "csv".equals(format);
        boolean zipExcel = "excel".equals(format) && ResultExportService.groupExcelWorkbooks(targets).size() > 1;
        String prefix = "full".equals(scope)
                ? (multi ? "dbstudio-full-results" : "dbstudio-full-result")
                : (multi ? "dbstudio-results" : "dbstudio-result");
        String extension = (zipCsv || zipExcel) ? ".zip" : "excel".equals(format) ? ".xlsx" : "sql".equals(format) ? ".sql" : ".csv";
        try { return resultExportResponse(prefix + extension, format, responseBody); }
        catch (RuntimeException failure) { abandonBeforeStart.run(); throw failure; }
    }

    @PostMapping("/workspaces/{workspaceId}/result-exports/tasks")
    public Map<String, Object> startResultExportTask(@PathVariable final String workspaceId,
                                                     @RequestBody Map<String, Object> body) throws IOException {
        final Workspace workspace = workspaces.require(workspaceId);
        final String editorId = ApiPayloads.required(body, "editorId");
        final EditorSession editor = workspace.editors().require(editorId);
        rejectPendingResultChanges(editor, "导出");
        ensureEditorContext(workspace, editor);
        final String format = ApiPayloads.required(body, "format").toLowerCase(Locale.ROOT);
        if (!Arrays.asList("csv", "excel", "sql").contains(format)) {
            throw new ApiException("INVALID_EXPORT_FORMAT", "导出格式必须是 csv、excel 或 sql");
        }
        final String scope = ApiPayloads.required(body, "scope").toLowerCase(Locale.ROOT);
        if (!"visible".equals(scope) && !"full".equals(scope)) {
            throw new ApiException("INVALID_EXPORT_SCOPE", "导出范围必须是 visible 或 full");
        }
        final ResultExportHeaderOptions headerOptions;
        try {
            headerOptions = ResultExportHeaderOptions.fromMap(ApiPayloads.object(body, "headerOptions"));
        } catch (IllegalArgumentException exception) {
            throw new ApiException("INVALID_EXPORT_OPTIONS", exception.getMessage());
        }
        final boolean includeSourceSql = parseIncludeSourceSql(body == null ? null : body.get("includeSourceSql"));
        final DatabaseContext context = workspace.requireEditorDatabase(editor);
        final List<ResultExportService.ExportTarget> targets = new ArrayList<ResultExportService.ExportTarget>();
        final Set<UUID> executionIds = new LinkedHashSet<UUID>();
        Object rawTargets = body == null ? null : body.get("targets");
        if (rawTargets instanceof List) {
            List<?> rawList = (List<?>) rawTargets;
            if (rawList.isEmpty()) {
                throw new ApiException("INVALID_EXPORT_TARGET", "导出目标不能为空");
            }
            for (Object item : rawList) {
                if (!(item instanceof Map)) {
                    throw new ApiException("INVALID_EXPORT_TARGET", "导出目标格式无效");
                }
                @SuppressWarnings("unchecked")
                Map<String, Object> entry = (Map<String, Object>) item;
                targets.add(parseExportTarget(editor, entry, scope, executionIds));
            }
        } else {
            targets.add(parseExportTarget(editor, body, scope, executionIds));
        }
        if ("sql".equals(format)) {
            if (targets.size() == 1) {
                ResultExportService.ExportTarget single = targets.get(0);
                if (!resultExports.canExportSql(single.source(), single.columnIndices(), context.provider().dialect())) {
                    throw new ApiException("SQL_EXPORT_UNSUPPORTED", "当前结果无法可靠映射到单一目标表");
                }
            } else {
                boolean anySupported = false;
                for (ResultExportService.ExportTarget target : targets) {
                    if (resultExports.canExportSql(target.source(), target.columnIndices(), context.provider().dialect())) {
                        anySupported = true;
                        break;
                    }
                }
                if (!anySupported) {
                    throw new ApiException("SQL_EXPORT_UNSUPPORTED", "当前结果均无法可靠映射到单一目标表");
                }
            }
        }

        final boolean multi = targets.size() > 1;
        final boolean zipCsv = multi && "csv".equals(format);
        final boolean zipExcel = "excel".equals(format) && ResultExportService.groupExcelWorkbooks(targets).size() > 1;
        final String prefix = "full".equals(scope)
                ? (multi ? "dbstudio-full-results" : "dbstudio-full-result")
                : (multi ? "dbstudio-results" : "dbstudio-result");
        final String extension = (zipCsv || zipExcel) ? ".zip" : "excel".equals(format) ? ".xlsx" : "sql".equals(format) ? ".sql" : ".csv";
        final String filename = prefix + extension;
        final String connectionName = context.profile().name() == null ? "" : context.profile().name().trim();
        final String taskId = UUID.randomUUID().toString();
        final long startedAt = System.currentTimeMillis();
        final Path tempFile = workspace.createExportFile(taskId, filename);

        final List<UUID> acquiredExecutions = new ArrayList<UUID>(executionIds.size());
        try {
            for (UUID executionId : executionIds) {
                workspace.beginResultExport(editor, executionId);
                acquiredExecutions.add(executionId);
            }
        } catch (RuntimeException failure) {
            for (UUID executionId : acquiredExecutions) {
                workspace.endResultExport(editor, executionId);
            }
            throw failure;
        }

        final ResultExportTaskStore.ExportHandle handle = workspace.exportTasks()
                .register(taskId, filename, format, scope, connectionName, tempFile);
        final long startedNanos = System.nanoTime();
        final java.util.concurrent.atomic.AtomicLong latestRows = new java.util.concurrent.atomic.AtomicLong();

        workspace.events().emit("export.started", ApiPayloads.map(
                "taskId", taskId,
                "filename", filename,
                "format", format,
                "scope", scope,
                "connectionName", connectionName,
                "targetCount", targets.size(),
                "startedAt", startedAt));

        final ResultExportService.ExportObserver observer = new ResultExportService.ExportObserver() {
            @Override public void onStatementOpened(Statement statement) {
                handle.setActiveStatement(statement);
            }

            @Override public void onProgress(long rows, int sheetCount, String phase, int percent) {
                latestRows.set(rows);
                long elapsedMs = Math.max(1L, (System.nanoTime() - startedNanos) / 1_000_000L);
                long rowsPerSecond = (rows * 1_000L) / elapsedMs;
                workspace.events().emit("export.progress", ApiPayloads.map(
                        "taskId", taskId,
                        "filename", filename,
                        "format", format,
                        "scope", scope,
                        "connectionName", connectionName,
                        "phase", phase,
                        "rows", rows,
                        "sheetCount", sheetCount,
                        "percent", percent,
                        "rowsPerSecond", rowsPerSecond,
                        "elapsedMs", elapsedMs));
            }

            @Override public boolean isCancelled() {
                return handle.isCancelled();
            }
        };

        try {
            java.util.concurrent.Future<?> future = workspace.submitBackground(new Runnable() {
                @Override public void run() {
                    try {
                        LOG.info("异步结果导出开始 workspace={} taskId={} editor={} format={} scope={} targets={}",
                                workspaceId, taskId, editorId, format, scope, targets.size());
                        final ResultExportService.ExportSummary summary;
                        try (OutputStream output = new BufferedOutputStream(Files.newOutputStream(tempFile), 65_536)) {
                            if ("full".equals(scope)) {
                                try (DatabaseSession session = context.openEditorSession()) {
                                    summary = resultExports.writeFullTargets(session, targets, output, format,
                                            context.provider().dialect(), headerOptions, includeSourceSql, observer);
                                }
                            } else {
                                summary = resultExports.writeLoadedTargets(targets, output, format,
                                        context.provider().dialect(), headerOptions, includeSourceSql, observer);
                            }
                        }
                        if (handle.isCancelled()) {
                            throw new ResultExportService.ExportCancelledException();
                        }
                        long fileSize = Files.size(tempFile);
                        long expiresAt = handle.markCompleted(fileSize);
                        long elapsedMs = (System.nanoTime() - startedNanos) / 1_000_000L;
                        LOG.info("异步结果导出完成 workspace={} taskId={} rows={} sheets={} bytes={} durationMs={}",
                                workspaceId, taskId, summary.rows(), summary.sheetCount(), fileSize, elapsedMs);
                        workspace.events().emit("export.completed", ApiPayloads.map(
                                "taskId", taskId,
                                "filename", filename,
                                "format", format,
                                "scope", scope,
                                "connectionName", connectionName,
                                "rows", summary.rows(),
                                "sheetCount", summary.sheetCount(),
                                "fileSize", fileSize,
                                "elapsedMs", elapsedMs,
                                "expiresAt", expiresAt,
                                "downloadUrl", "/api/v1/workspaces/" + workspaceId + "/result-exports/tasks/" + taskId + "/download"));
                    } catch (ResultExportService.ExportCancelledException cancelled) {
                        handle.markCancelled();
                        Thread.interrupted();
                        long elapsedMs = (System.nanoTime() - startedNanos) / 1_000_000L;
                        LOG.info("异步结果导出已取消 workspace={} taskId={} rows={} durationMs={}",
                                workspaceId, taskId, latestRows.get(), elapsedMs);
                        workspace.events().emit("export.cancelled", ApiPayloads.map(
                                "taskId", taskId,
                                "filename", filename,
                                "format", format,
                                "scope", scope,
                                "connectionName", connectionName,
                                "rows", latestRows.get(),
                                "elapsedMs", elapsedMs));
                    } catch (Throwable failure) {
                        long elapsedMs = (System.nanoTime() - startedNanos) / 1_000_000L;
                        if (handle.isCancelled()) {
                            handle.markCancelled();
                            Thread.interrupted();
                            workspace.events().emit("export.cancelled", ApiPayloads.map(
                                    "taskId", taskId,
                                    "filename", filename,
                                    "format", format,
                                    "scope", scope,
                                    "connectionName", connectionName,
                                    "rows", latestRows.get(),
                                    "elapsedMs", elapsedMs));
                        } else {
                            handle.markFailed();
                            String safeMsg = SqlLogSupport.sanitizeMessage(
                                    failure.getMessage() == null || failure.getMessage().trim().isEmpty()
                                            ? failure.getClass().getSimpleName() : failure.getMessage());
                            LOG.warn("异步结果导出失败 workspace={} taskId={} rows={} durationMs={} message={}",
                                    workspaceId, taskId, latestRows.get(), elapsedMs, safeMsg, failure);
                            workspace.events().emit("export.failed", ApiPayloads.map(
                                    "taskId", taskId,
                                    "filename", filename,
                                    "format", format,
                                    "scope", scope,
                                    "connectionName", connectionName,
                                    "rows", latestRows.get(),
                                    "elapsedMs", elapsedMs,
                                    "code", "EXPORT_FAILED",
                                    "message", safeMsg));
                        }
                    } finally {
                        for (UUID executionId : acquiredExecutions) {
                            workspace.endResultExport(editor, executionId);
                        }
                    }
                }
            });
            handle.attachFuture(future);
        } catch (RuntimeException failure) {
            handle.markFailed();
            for (UUID executionId : acquiredExecutions) {
                workspace.endResultExport(editor, executionId);
            }
            throw failure;
        }

        return ApiPayloads.map(
                "taskId", taskId,
                "filename", filename,
                "format", format,
                "scope", scope,
                "connectionName", connectionName,
                "targetCount", targets.size(),
                "startedAt", startedAt);
    }

    @DeleteMapping("/workspaces/{workspaceId}/result-exports/tasks/{taskId}")
    public Map<String, Object> cancelResultExportTask(@PathVariable String workspaceId,
                                                      @PathVariable String taskId) {
        Workspace workspace = workspaces.require(workspaceId);
        boolean cancelled = workspace.exportTasks().cancel(taskId);
        return ApiPayloads.map("taskId", taskId, "cancelled", cancelled);
    }

    @GetMapping("/workspaces/{workspaceId}/result-exports/tasks/{taskId}/download")
    public ResponseEntity<FileSystemResource> downloadResultExportTask(@PathVariable String workspaceId,
                                                                       @PathVariable String taskId) {
        Workspace workspace = workspaces.require(workspaceId);
        ResultExportTaskStore.DownloadableExport item = workspace.exportTasks().requireDownloadable(taskId);
        MediaType contentType = exportContentType(item.filename(), item.format());
        return ResponseEntity.ok()
                .contentType(contentType)
                .contentLength(item.size())
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + item.filename() + "\"")
                .header(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS, HttpHeaders.CONTENT_DISPOSITION)
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(new FileSystemResource(item.file()));
    }

    @PostMapping("/shutdown")
    public Map<String, Object> shutdown() {
        runLifecycle.requestNormalExit();
        Thread closer = new Thread(new Runnable() {
            @Override public void run() {
                try { Thread.sleep(150L); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
                application.close();
            }
        }, "dbstudio-shutdown");
        closer.setDaemon(false);
        closer.start();
        return ApiPayloads.map("accepted", true);
    }

    private static String submittedHistorySql(Map<String, Object> body, List<SqlStatement> statements) {
        String selected = ApiPayloads.text(body, "selectedText");
        if (!selected.trim().isEmpty()) return selected;
        if ("script".equals(ApiPayloads.text(body, "scope"))) return ApiPayloads.text(body, "text");
        return statements.get(0).text();
    }

    private Map<String, String> historyContext(DatabaseContext context, List<SqlStatement> statements) {
        Map<String, String> snapshot = new LinkedHashMap<String, String>();
        snapshot.put("profileName", context.profile().name());
        snapshot.put("providerId", context.profile().providerId());
        snapshot.put("schema", context.profile().setting("schema"));
        snapshot.put("categories", HistorySqlSupport.categories(statements));
        snapshot.put("contextSource", "snapshot");
        try {
            Optional<SavedProfile> profile = profiles.find(context.profile().id());
            if (profile.isPresent()) {
                snapshot.put("environmentId", profile.get().environmentId());
                Optional<EnvironmentEntry> environment = catalog.findEnvironment(profile.get().environmentId());
                if (environment.isPresent()) {
                    snapshot.put("environmentName", environment.get().name());
                    snapshot.put("systemId", environment.get().systemId());
                    Optional<SystemEntry> system = catalog.findSystem(environment.get().systemId());
                    if (system.isPresent()) snapshot.put("systemName", system.get().name());
                }
            }
        } catch (SQLException error) {
            LOG.warn("查询历史上下文读取失败 errorType={}", error.getClass().getSimpleName());
        }
        return snapshot;
    }

    private void finishExecution(Workspace workspace, DatabaseContext context, String editorId, UUID executionId,
                                 QueryExecution execution, Throwable failure, String submittedSql,
                                 Map<String, String> historyContext) {
        boolean failed = failure != null || (execution != null && execution.failed());
        boolean cancelled = execution != null && execution.cancelled();
        long duration = execution == null ? 0 : execution.duration().toMillis();
        EditorSession editor = workspace.editors().require(editorId);
        workspace.events().emit("query.executionComplete", ApiPayloads.map("editorId", editorId,
                "executionId", executionId.toString(), "cancelled", cancelled, "failed", failed,
                "durationMs", duration, "transactionDirty", editor.transactionDirty(),
                "resultChangesDirty", editor.resultChangesDirty()));
        LOG.info("SQL执行完成 workspace={} editor={} execution={} failed={} cancelled={} durationMs={} results={}",
                workspace.id(), editorId, executionId, failed, cancelled, duration,
                execution == null ? 0 : execution.results().size());
        try { workspaceRepository.updateTransactionState(workspace.id(), editorId,
                editor.transactionDirty() ? "active" : "none"); } catch (SQLException ignored) { }
        if (historyContext == null) return;
        try {
            String error = failure == null ? firstError(execution) : safeMessage(failure);
            history.add(new QueryHistoryEntry(context.profile().id(), profileDatabaseDisplay(context.profile()), submittedSql,
                    Instant.now(), duration, cancelled ? "CANCELLED" : failed ? "FAILED" : "SUCCESS",
                    execution == null ? 0 : execution.affectedRows(), error), historyContext);
            workspace.events().emit("history.changed", ApiPayloads.map("executionId", executionId.toString()));
        } catch (Exception error) {
            LOG.warn("查询历史写入失败 execution={} errorType={}", executionId, error.getClass().getSimpleName());
        }
    }

    private static String firstError(QueryExecution execution) {
        if (execution == null) return null;
        for (StatementResult result : execution.results()) if (result.failed()) return result.errorMessage();
        return null;
    }

    private static String safeMessage(Throwable error) {
        Throwable current = error;
        while (current.getCause() != null) current = current.getCause();
        String message = current.getMessage();
        return message == null || message.trim().isEmpty() ? current.getClass().getSimpleName()
                : SqlLogSupport.sanitizeMessage(message);
    }

    private static List<SqlStatement> selectStatements(DatabaseProvider provider, Map<String, Object> body) {
        String scope = ApiPayloads.text(body, "scope");
        String text = ApiPayloads.text(body, "text");
        String selected = ApiPayloads.text(body, "selectedText");
        List<SqlStatement> result;
        if (!selected.trim().isEmpty()) {
            int selectionStartOffset = 0;
            Object rawSelectionStart = body.get("selectionStartOffset");
            if (rawSelectionStart instanceof Number) selectionStartOffset = ((Number) rawSelectionStart).intValue();
            int base = Math.max(0, Math.min(selectionStartOffset, text == null ? 0 : text.length()));
            result = new ArrayList<SqlStatement>();
            for (SqlStatement statement : provider.dialect().split(selected)) {
                result.add(new SqlStatement(statement.text(), base + statement.startOffset(),
                        base + statement.endOffset(), statement.type()));
            }
        }
        else if ("script".equals(scope)) result = provider.dialect().split(text);
        else {
            int cursor = 0;
            Object rawCursor = body.get("cursorOffset");
            if (rawCursor instanceof Number) cursor = ((Number) rawCursor).intValue();
            Optional<SqlStatement> current = provider.dialect().currentStatement(text, cursor);
            result = current.isPresent() ? Collections.singletonList(current.get()) : Collections.<SqlStatement>emptyList();
        }
        if (result.isEmpty()) throw new ApiException("EMPTY_SQL", "没有可执行的 SQL 语句");
        return result;
    }

    private static void requireTemporaryReadOnlySelect(List<SqlStatement> statements) {
        for (SqlStatement statement : statements) {
            if (statement.type() != StatementType.QUERY
                    || !SqlDmlRiskAnalyzer.isTopLevelReadOnlySelect(statement.text())
                    || SqlDmlRiskAnalyzer.hasTopLevelForUpdate(statement.text())) {
                throw new ApiException("TEMPORARY_RESULT_READ_ONLY",
                        "在新结果集执行当前语句仅支持不含 FOR UPDATE 的只读 SELECT");
            }
        }
    }

    private void requireRiskReexecution(Workspace workspace, EditorSession editor,
                                        DatabaseContext context, List<SqlStatement> statements) throws SQLException {
        if (!dangerousStatementWarningEnabled()) {
            workspace.clearRiskConfirmation(editor.id().toString());
            return;
        }
        boolean risky = false;
        for (SqlStatement statement : statements) {
            if (context.provider().dialect().requiresWhereClauseConfirmation(statement)) {
                risky = true;
                break;
            }
        }
        if (!risky) {
            workspace.clearRiskConfirmation(editor.id().toString());
            return;
        }
        String fingerprint = riskFingerprint(context, statements);
        if (workspace.confirmRiskExecution(editor.id().toString(), fingerprint)) return;
        throw new ApiException("RISK_REEXECUTION_REQUIRED",
                "当前语句未包含 WHERE，可能影响大量数据；请再次执行以继续");
    }

    private boolean dangerousStatementWarningEnabled() throws SQLException {
        return !"false".equals(settings.get("editor.dangerousStatementWarningEnabled").orElse("true"));
    }

    private static String riskFingerprint(DatabaseContext context, List<SqlStatement> statements) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            updateFingerprint(digest, context.provider().id());
            updateFingerprint(digest, context.profile().id().toString());
            for (SqlStatement statement : statements) updateFingerprint(digest, statement.text());
            StringBuilder result = new StringBuilder(64);
            for (byte value : digest.digest()) result.append(String.format(Locale.ROOT, "%02x", value & 0xff));
            return result.toString();
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static void updateFingerprint(MessageDigest digest, String value) {
        byte[] bytes = (value == null ? "" : value).getBytes(StandardCharsets.UTF_8);
        digest.update((byte) (bytes.length >>> 24));
        digest.update((byte) (bytes.length >>> 16));
        digest.update((byte) (bytes.length >>> 8));
        digest.update((byte) bytes.length);
        digest.update(bytes);
    }

    private ConnectionProfile profileFrom(Map<String, Object> body) {
        UUID id;
        String rawId = ApiPayloads.text(body, "id");
        try { id = rawId.trim().isEmpty() ? UUID.randomUUID() : UUID.fromString(rawId); }
        catch (IllegalArgumentException exception) { throw new ApiException("INVALID_PROFILE_ID", "连接配置 ID 无效"); }
        Map<String, String> values = stringMap(ApiPayloads.object(body, "settings"));
        values.remove("password");
        return new ConnectionProfile(id, ApiPayloads.required(body, "providerId"),
                ApiPayloads.required(body, "name"), values, "dbstudio/" + id);
    }

    private char[] passwordFor(Map<String, Object> body, ConnectionProfile profile) throws Exception {
        if (!providerUsesPassword(profile.providerId())) return new char[0];
        String supplied = ApiPayloads.text(body, "password");
        if (!supplied.isEmpty()) return supplied.toCharArray();
        return secrets.load(profile.secretRef()).orElse(new char[0]);
    }

    private boolean providerUsesPassword(String providerId) {
        for (ConnectionField field : providers.require(providerId).connectionFields()) {
            if (field.type() == FieldType.PASSWORD) return true;
        }
        return false;
    }

    private static String profileDatabaseDisplay(ConnectionProfile profile) {
        if ("oracle".equals(profile.providerId())) return profile.setting("service");
        if ("sqlite".equals(profile.providerId())) {
            String path = profile.setting("filePath");
            if (path == null || path.isEmpty()) return "";
            Path name = Paths.get(path).getFileName();
            return name == null ? path : name.toString();
        }
        return profile.setting("database");
    }

    private Map<String, Object> saveConnectionProfile(String workspaceId, String forcedId,
                                                       Map<String, Object> body) throws Exception {
        Workspace workspace = workspaces.require(workspaceId);
        Map<String, Object> values = new LinkedHashMap<String, Object>(body);
        if (forcedId != null) values.put("id", forcedId);
        ConnectionProfile profile = profileFrom(values);
        String environmentId = ApiPayloads.required(values, "environmentId");
        if (!catalog.findEnvironment(environmentId).isPresent()) {
            throw new ApiException("ENVIRONMENT_NOT_FOUND", "连接环境不存在或已删除");
        }
        boolean usesPassword = providerUsesPassword(profile.providerId());
        boolean remember = usesPassword && ApiPayloads.bool(values, "rememberPassword", false);
        char[] password = usesPassword ? passwordForWorkspace(workspace, values, profile, false) : new char[0];
        try {
            profiles.save(profile, remember, environmentId);
            if (usesPassword) {
                if (remember && password != null) secrets.save(profile.secretRef(), password);
                else if (!remember) {
                    try { secrets.delete(profile.secretRef()); } catch (Exception ignored) { }
                }
                if (password != null) workspace.cachePassword(profile.id(), password);
            }
        } finally {
            if (password != null) Arrays.fill(password, '\0');
        }
        SavedProfile saved = profiles.find(profile.id()).orElseThrow(
                () -> new ApiException("PROFILE_NOT_FOUND", "数据库链接保存失败"));
        if (forcedId != null) {
            mcpJdbcPool.invalidateProfile(saved.profile().id());
        }
        connectionsChanged();
        return profileMap(saved);
    }

    private SavedProfile bindEditor(Workspace workspace, EditorSession editor, String rawProfileId,
                                    Map<String, Object> body) throws Exception {
        UUID id = profileId(rawProfileId);
        SavedProfile saved = profiles.find(id).orElseThrow(
                () -> new ApiException("PROFILE_NOT_FOUND", "数据库链接不存在或已删除"));
        String key = Workspace.bindingKey(saved);
        DatabaseContext context = workspace.context(key);
        if (context == null) {
            boolean usesPassword = providerUsesPassword(saved.profile().providerId());
            char[] password = usesPassword ? passwordForWorkspace(workspace, body, saved.profile(), true) : new char[0];
            if (password == null) throw new ApiException("PASSWORD_REQUIRED", "该链接需要输入数据库密码");
            DatabaseContext created = null;
            try {
                created = new DatabaseContext(providers.require(saved.profile().providerId()), saved.profile(), password);
                context = workspace.registerContext(key, created);
                created = null;
                if (usesPassword) {
                    workspace.cachePassword(id, password);
                    if (ApiPayloads.bool(body, "rememberPassword", saved.rememberPassword())) {
                        secrets.save(saved.profile().secretRef(), password);
                    }
                }
            } catch (SQLException exception) {
                throw new ApiException("CONNECTION_FAILED", "连接数据库失败：" + safeMessage(exception));
            } finally {
                Arrays.fill(password, '\0');
                if (created != null) created.close();
            }
        }
        try {
            workspace.bind(editor, saved, context);
            return saved;
        } catch (RuntimeException exception) {
            workspace.discardUnusedContext(key);
            throw exception;
        }
    }

    private char[] passwordForWorkspace(Workspace workspace, Map<String, Object> body,
                                        ConnectionProfile profile, boolean required) throws Exception {
        if (body.containsKey("password")) return ApiPayloads.text(body, "password").toCharArray();
        char[] cached = workspace.cachedPassword(profile.id());
        if (cached != null) return cached;
        Optional<char[]> remembered = secrets.load(profile.secretRef());
        if (remembered.isPresent()) return remembered.get();
        return required ? null : null;
    }

    private void resolveTransactionBeforeSwitch(Workspace workspace, EditorSession editor, String action) throws Exception {
        if (editor.activeExecutionId() != null) throw new ApiException("QUERY_BUSY", "查询执行期间不能切换数据库链接");
        if (!editor.transactionDirty()) return;
        if ("commit".equals(action)) workspace.commit(editor).get(30, TimeUnit.SECONDS);
        else if ("rollback".equals(action)) workspace.rollback(editor).get(30, TimeUnit.SECONDS);
        else throw new ApiException("TRANSACTION_DECISION_REQUIRED", "切换链接前必须提交或回滚事务");
    }

    private void resolveLegacyResultChangesBeforeExecution(Workspace workspace, EditorSession editor, String action)
            throws Exception {
        if (!"commit".equals(action) && !"rollback".equals(action)) return;
        if (!editor.transactionDirty()) return;
        if ("commit".equals(action)) workspace.commit(editor).get(30, TimeUnit.SECONDS);
        else workspace.rollback(editor).get(30, TimeUnit.SECONDS);
    }

    private static List<QueryRunner.RowChange> resultRowChanges(Object rawRows) {
        if (!(rawRows instanceof List)) throw new ApiException("INVALID_RESULT_CHANGES", "rows 必须是数组");
        List<QueryRunner.RowChange> result = new ArrayList<QueryRunner.RowChange>();
        java.util.Set<Integer> rowIndices = new java.util.HashSet<Integer>();
        for (Object rawRow : (List<?>) rawRows) {
            if (!(rawRow instanceof Map)) throw new ApiException("INVALID_RESULT_CHANGES", "结果行修改格式无效");
            @SuppressWarnings("unchecked") Map<String, Object> row = (Map<String, Object>) rawRow;
            int rowIndex = integer(row, "rowIndex", -1);
            if (!rowIndices.add(rowIndex)) {
                throw new ApiException("INVALID_RESULT_CHANGES", "结果修改包含重复行");
            }
            Object rawCells = row.get("cells");
            if (!(rawCells instanceof List)) throw new ApiException("INVALID_RESULT_CHANGES", "cells 必须是数组");
            List<QueryRunner.CellChange> cells = new ArrayList<QueryRunner.CellChange>();
            for (Object rawCell : (List<?>) rawCells) {
                if (!(rawCell instanceof Map)) {
                    throw new ApiException("INVALID_RESULT_CHANGES", "结果字段修改格式无效");
                }
                @SuppressWarnings("unchecked") Map<String, Object> cell = (Map<String, Object>) rawCell;
                int columnIndex = integer(cell, "columnIndex", -1);
                Object value = cell.get("value");
                if (value != null && !(value instanceof String)) {
                    throw new ApiException("INVALID_RESULT_CHANGES", "结果字段值必须是字符串或 null");
                }
                cells.add(new QueryRunner.CellChange(columnIndex, (String) value));
            }
            if (!cells.isEmpty()) result.add(new QueryRunner.RowChange(rowIndex, cells));
        }
        if (result.isEmpty()) throw new ApiException("INVALID_RESULT_CHANGES", "没有需要确认的结果修改");
        return result;
    }

    private static List<QueryRunner.ResultOperation> resultOperations(Object rawOperations,
                                                                       StatementResult source) {
        if (!(rawOperations instanceof List)) {
            throw new ApiException("INVALID_RESULT_CHANGES", "operations 必须是数组");
        }
        List<QueryRunner.ResultOperation> result = new ArrayList<QueryRunner.ResultOperation>();
        Set<String> operationIds = new LinkedHashSet<String>();
        for (Object rawOperation : (List<?>) rawOperations) {
            if (!(rawOperation instanceof Map)) {
                throw new ApiException("INVALID_RESULT_CHANGES", "结果修改操作格式无效");
            }
            @SuppressWarnings("unchecked") Map<String, Object> operation = (Map<String, Object>) rawOperation;
            String operationId = ApiPayloads.text(operation, "operationId").trim();
            if (operationId.isEmpty()) operationId = UUID.randomUUID().toString();
            if (!operationIds.add(operationId)) {
                throw new ApiException("INVALID_RESULT_CHANGES", "结果修改包含重复操作编号");
            }
            String kindText = ApiPayloads.required(operation, "kind").trim().toUpperCase(Locale.ROOT);
            final QueryRunner.MutationKind kind;
            try { kind = QueryRunner.MutationKind.valueOf(kindText); }
            catch (IllegalArgumentException exception) {
                throw new ApiException("INVALID_RESULT_CHANGES", "结果修改操作类型无效");
            }
            int rowIndex = -1;
            if (kind != QueryRunner.MutationKind.INSERT) {
                String rowId = ApiPayloads.text(operation, "rowId").trim();
                if (rowId.isEmpty()) {
                    throw new ApiException("INVALID_RESULT_CHANGES", "更新或删除操作必须使用服务端行标识");
                }
                rowIndex = source.rowIds().indexOf(rowId);
                if (rowIndex < 0 || rowIndex >= source.rows().size()) {
                    throw new ApiException("STALE_RESULT", "查询结果行已经过期，请重新执行");
                }
            }
            List<QueryRunner.ValueChange> values = resultValues(operation.get("values"));
            if (kind == QueryRunner.MutationKind.UPDATE && values.isEmpty()) continue;
            if (kind == QueryRunner.MutationKind.DELETE && !values.isEmpty()) {
                throw new ApiException("INVALID_RESULT_CHANGES", "删除操作不能包含字段值");
            }
            result.add(new QueryRunner.ResultOperation(operationId, kind, rowIndex, values));
        }
        if (result.isEmpty()) throw new ApiException("INVALID_RESULT_CHANGES", "没有需要应用的结果修改");
        return result;
    }

    private static List<QueryRunner.ValueChange> resultValues(Object rawValues) {
        if (rawValues == null) return Collections.emptyList();
        if (!(rawValues instanceof List)) throw new ApiException("INVALID_RESULT_CHANGES", "values 必须是数组");
        List<QueryRunner.ValueChange> result = new ArrayList<QueryRunner.ValueChange>();
        for (Object rawValue : (List<?>) rawValues) {
            if (!(rawValue instanceof Map)) {
                throw new ApiException("INVALID_RESULT_CHANGES", "结果字段值格式无效");
            }
            @SuppressWarnings("unchecked") Map<String, Object> value = (Map<String, Object>) rawValue;
            int columnIndex = integer(value, "columnIndex", -1);
            Object encoded = value.get("value");
            QueryRunner.MutationValue mutationValue;
            if (encoded instanceof Map) {
                @SuppressWarnings("unchecked") Map<String, Object> typed = (Map<String, Object>) encoded;
                String kind = ApiPayloads.text(typed, "kind");
                if ("largevaluefile".equalsIgnoreCase(kind)) {
                    throw new ApiException("INVALID_RESULT_CHANGES", "大字段内部文件引用不能由客户端提供");
                }
                Object text = typed.get("value");
                if (text != null && !(text instanceof String)) {
                    throw new ApiException("INVALID_RESULT_CHANGES", "字段值必须是字符串");
                }
                try { mutationValue = new QueryRunner.MutationValue(kind, (String) text); }
                catch (IllegalArgumentException exception) {
                    throw new ApiException("INVALID_RESULT_CHANGES", exception.getMessage());
                }
            } else if (encoded == null) {
                mutationValue = QueryRunner.MutationValue.nullValue();
            } else if (encoded instanceof String) {
                mutationValue = QueryRunner.MutationValue.text((String) encoded);
            } else {
                throw new ApiException("INVALID_RESULT_CHANGES", "字段值格式无效");
            }
            result.add(new QueryRunner.ValueChange(columnIndex, mutationValue));
        }
        return result;
    }

    private List<QueryRunner.ResultOperation> resolveLargeValueDrafts(
            Workspace workspace, EditorSession editor, UUID executionId, int resultIndex,
            List<QueryRunner.ResultOperation> operations, List<String> usedTokens) {
        List<QueryRunner.ResultOperation> result = new ArrayList<QueryRunner.ResultOperation>();
        StatementResult source = result(editor, executionId, resultIndex);
        for (QueryRunner.ResultOperation operation : operations) {
            List<QueryRunner.ValueChange> values = new ArrayList<QueryRunner.ValueChange>();
            for (QueryRunner.ValueChange value : operation.values()) {
                if (!value.value().isLargeValueToken()) { values.add(value); continue; }
                editableLargeValueColumn(source, value.columnIndex());
                String token = value.value().value();
                Path path = workspace.requireLargeValueDraft(token, editor.id().toString(), executionId,
                        resultIndex, value.columnIndex());
                values.add(new QueryRunner.ValueChange(value.columnIndex(),
                        QueryRunner.MutationValue.largeValueFile(path.toString())));
                usedTokens.add(token);
            }
            result.add(new QueryRunner.ResultOperation(operation.operationId(), operation.kind(),
                    operation.rowIndex(), values));
        }
        return result;
    }

    private static UUID resultExecution(EditorSession editor, String rawExecutionId) {
        final UUID executionId;
        if (rawExecutionId == null || rawExecutionId.trim().isEmpty()) {
            executionId = editor.lastExecutionId();
        } else try { executionId = UUID.fromString(rawExecutionId); }
        catch (IllegalArgumentException exception) {
            throw new ApiException("INVALID_EXECUTION_ID", "结果执行编号无效");
        }
        if (!editor.hasExecution(executionId)) {
            throw new ApiException("STALE_RESULT", "查询结果已经过期，请重新执行");
        }
        return executionId;
    }

    private static ResultMutationTarget.Column editableLargeValueColumn(StatementResult source, int columnIndex) {
        ResultMutationTarget target = source.mutationTarget();
        if (target == null || !target.editableForUpdate()) {
            throw new ApiException("RESULT_NOT_EDITABLE", "当前结果不支持大字段编辑");
        }
        for (ResultMutationTarget.Column column : target.columns()) if (column.resultIndex() == columnIndex) {
            if (!("raw".equals(column.typeFamily()) || "clob".equals(column.typeFamily())
                    || "blob".equals(column.typeFamily())) || !column.editable()) {
                throw new ApiException("RESULT_LOB_NOT_EDITABLE", "该字段不支持大字段读写");
            }
            return column;
        }
        throw new ApiException("STALE_RESULT", "结果字段已经过期");
    }

    private long resultEditMaxLobBytes() throws SQLException {
        String value = settings.get("result.edit.maxLobBytes").orElse("268435456");
        try { return Long.parseLong(value); }
        catch (NumberFormatException ignored) { return 268_435_456L; }
    }

    private static List<String> operationIds(QueryRunner.MutationBatchResult batch) {
        List<String> result = new ArrayList<String>();
        for (QueryRunner.OperationResult operation : batch.operations()) result.add(operation.operationId());
        return result;
    }

    private static List<String> hiddenOperationIds(QueryRunner.MutationBatchResult batch) {
        List<String> result = new ArrayList<String>();
        for (QueryRunner.OperationResult operation : batch.operations()) {
            if (!operation.visible()) result.add(operation.operationId());
        }
        return result;
    }

    private static void rejectPendingResultChanges(EditorSession editor, String operation) {
        if (editor.resultChangesDirty()) {
            throw new ApiException("RESULT_CHANGES_PENDING",
                    "请先提交或回滚结果修改后再" + operation);
        }
    }

    private DatabaseContext databaseFor(Workspace workspace, Map<String, Object> body) {
        String editorId = ApiPayloads.text(body, "editorId");
        if (editorId.isEmpty()) throw new ApiException("EDITOR_REQUIRED", "数据库操作需要编辑标签上下文");
        EditorSession editor = workspace.editors().require(editorId);
        editor.touch();
        ensureEditorContext(workspace, editor);
        return workspace.requireEditorDatabase(editor);
    }

    private void ensureEditorContext(Workspace workspace, EditorSession editor) {
        if (editor.hasContext()) return;
        SavedProfile saved = workspace.binding(editor);
        if (saved == null) throw new ApiException("NOT_CONNECTED", "当前编辑标签尚未选择数据库链接");
        try { bindEditor(workspace, editor, saved.profile().id().toString(), Collections.<String,Object>emptyMap()); }
        catch (ApiException exception) { throw exception; }
        catch (Exception exception) { throw new ApiException("CONNECTION_REOPEN_FAILED", safeMessage(exception), exception); }
    }

    private void connectionsChanged() {
        workspaces.broadcast("connections.changed", ApiPayloads.map("revision", Instant.now().toString()));
        mcpSessionRegistry.broadcastNotification(mcpJsonRpcHandler.resourcesChangedNotificationJson());
    }

    private static UUID profileId(String raw) {
        try { return UUID.fromString(raw); }
        catch (Exception exception) { throw new ApiException("INVALID_PROFILE_ID", "连接配置 ID 无效"); }
    }

    private static String catalogName(Map<String, Object> body) {
        String value = ApiPayloads.required(body, "name").trim();
        if (value.length() > 64) throw new ApiException("INVALID_CATALOG_NAME", "名称不能超过64个字符");
        return value;
    }

    private static Map<String, String> stringMap(Map<String, Object> source) {
        Map<String, String> result = new LinkedHashMap<String, String>();
        for (Map.Entry<String, Object> entry : source.entrySet()) {
            result.put(entry.getKey(), entry.getValue() == null ? "" : String.valueOf(entry.getValue()));
        }
        return result;
    }

    private Map<String, String> readSettings() throws SQLException {
        Map<String, String> result = new LinkedHashMap<String, String>();
        for (String key : SETTING_KEYS) {
            Optional<String> value = settings.get(key);
            if (value.isPresent()) {
                String stored = value.get();
                if ("keyboard.shortcuts".equals(key)) stored = stripLegacyShortcutBindings(stored);
                if ("editor.executionWarningMinutes".equals(key)) {
                    try { stored = validateExecutionWarningMinutes(stored); }
                    catch (ApiException ignored) { stored = DEFAULT_EXECUTION_WARNING_MINUTES; }
                }
                result.put(key, stored);
            }
        }
        if (!result.containsKey("files.sortField")) result.put("files.sortField", "name");
        if (!result.containsKey("files.sortDirection")) result.put("files.sortDirection", "asc");
        if (!result.containsKey("layout.fileRecentHeight")) result.put("layout.fileRecentHeight", "160");
        if (!result.containsKey("ui.theme")) result.put("ui.theme", "system");
        if (!result.containsKey("performance.autoMemoryReclaimEnabled")) result.put("performance.autoMemoryReclaimEnabled", "true");
        if (!result.containsKey("performance.memoryReclaimThresholdRows")) result.put("performance.memoryReclaimThresholdRows", "10000");
        if (!Arrays.asList("true", "false").contains(result.get("performance.autoMemoryReclaimEnabled")))
            result.put("performance.autoMemoryReclaimEnabled", "true");
        try {
            int reclaimRows = Integer.parseInt(result.get("performance.memoryReclaimThresholdRows"));
            if (reclaimRows < 1 || reclaimRows > 10_000_000) throw new NumberFormatException();
        } catch (NumberFormatException invalid) { result.put("performance.memoryReclaimThresholdRows", "10000"); }
        if (!result.containsKey("result.maxRows")) result.put("result.maxRows", "1000");
        if (!result.containsKey("result.autoRefreshIntervalSeconds")) {
            result.put("result.autoRefreshIntervalSeconds", "10");
        }
        if (!result.containsKey("result.streamBatchRows")) result.put("result.streamBatchRows", "100");
        if (!result.containsKey("result.clobMaxCharacters")) {
            result.put("result.clobMaxCharacters", String.valueOf(QueryRunner.DEFAULT_CLOB_MAX_CHARACTERS));
        }
        if (!isValidSeniorModeFontSize(result.get("result.seniorModeFontSize"))) {
            result.put("result.seniorModeFontSize", "30");
        }
        if (!result.containsKey("result.columnLayoutScope")) result.put("result.columnLayoutScope", "result");
        if (!result.containsKey("result.columnJumpPanelPinned")) result.put("result.columnJumpPanelPinned", "false");
        if (!result.containsKey("result.copyHeaderOnDoubleClick")) result.put("result.copyHeaderOnDoubleClick", "true");
        if (!result.containsKey("result.copySeparator")) result.put("result.copySeparator", "comma");
        if (!result.containsKey("result.jumpToLastOnFiveClicks")) result.put("result.jumpToLastOnFiveClicks", "true");
        if (!result.containsKey("result.headerSortingEnabled")) result.put("result.headerSortingEnabled", "true");
        if (!result.containsKey("result.headerFilteringEnabled")) result.put("result.headerFilteringEnabled", "true");
        if (!result.containsKey("result.showColumnRemarksInHeader")) result.put("result.showColumnRemarksInHeader", "false");
        if (!result.containsKey("result.zebraStripesEnabled")) result.put("result.zebraStripesEnabled", "false");
        if (!result.containsKey("result.compareHighlightMode")) result.put("result.compareHighlightMode", "identical");
        if (!result.containsKey("result.compareScope")) result.put("result.compareScope", "record");
        if (!result.containsKey("result.compareCaseSensitive")) result.put("result.compareCaseSensitive", "false");
        if (!result.containsKey("result.scrollOptimizationBufferScreens")) {
            result.put("result.scrollOptimizationBufferScreens", "1");
        }
        if (!result.containsKey("result.edit.maxLobBytes")) result.put("result.edit.maxLobBytes", "268435456");
        if (!result.containsKey("statusBar.showSelectedColumnRemarks")) result.put("statusBar.showSelectedColumnRemarks", "true");
        if (!result.containsKey("connection.maxActiveSessions")) result.put("connection.maxActiveSessions", "10");
        if (!result.containsKey("connection.autoCommit")) result.put("connection.autoCommit", "false");
        if (!result.containsKey("editor.completionCandidateLimit")) result.put("editor.completionCandidateLimit", "100");
        if (!result.containsKey("editor.completionPreciseMatchingEnabled")) {
            result.put("editor.completionPreciseMatchingEnabled", "false");
        }
        if (!result.containsKey("editor.completionSnippets")) result.put("editor.completionSnippets", "[]");
        if (!result.containsKey("editor.minimapEnabled")) result.put("editor.minimapEnabled", "true");
        if (!result.containsKey("editor.wordWrapEnabled")) result.put("editor.wordWrapEnabled", "false");
        if (!result.containsKey("editor.rainbowBracketsEnabled")) result.put("editor.rainbowBracketsEnabled", "false");
        if (!result.containsKey("editor.sqlDiagnosticsEnabled")) result.put("editor.sqlDiagnosticsEnabled", "true");
        if (!result.containsKey("editor.objectInspectorOpacity")) result.put("editor.objectInspectorOpacity", "100");
        if (!result.containsKey("editor.dangerousStatementWarningEnabled")) {
            result.put("editor.dangerousStatementWarningEnabled", "true");
        }
        if (!result.containsKey("editor.continueOnError")) result.put("editor.continueOnError", "false");
        if (!result.containsKey("editor.executionWarningMinutes")) {
            result.put("editor.executionWarningMinutes", DEFAULT_EXECUTION_WARNING_MINUTES);
        }
        if (!result.containsKey("appearance.colorSchemes")) result.put("appearance.colorSchemes", DEFAULT_COLOR_SCHEMES);
        if (!result.containsKey("keyboard.shortcuts")) result.put("keyboard.shortcuts", DEFAULT_SHORTCUTS);
        if (!result.containsKey("connection.idleTimeoutMinutes")) result.put("connection.idleTimeoutMinutes", "10");
        if (!result.containsKey("connection.transactionDisconnectRollbackMinutes")) {
            result.put("connection.transactionDisconnectRollbackMinutes", "10");
        }
        return result;
    }

    private static boolean isValidSeniorModeFontSize(String value) {
        if (value == null || !value.matches("[0-9]+")) return false;
        try {
            int size = Integer.parseInt(value);
            return size >= 20 && size <= 36 && size % 2 == 0;
        } catch (NumberFormatException invalid) {
            return false;
        }
    }

    @SuppressWarnings("unchecked")
    private String stripLegacyShortcutBindings(String value) {
        if (value == null || value.trim().isEmpty()) return value;
        try {
            Object parsed = objectMapper.readValue(value, Object.class);
            if (!(parsed instanceof Map)) return value;
            Map<String, Object> bindings = new LinkedHashMap<String, Object>((Map<String, Object>) parsed);
            for (String legacy : LEGACY_SHORTCUT_ACTION_IDS) bindings.remove(legacy);
            return serializeShortcutBindings(bindings);
        } catch (Exception ignored) {
            return value;
        }
    }

    private static Map<String, Object> providerMap(DatabaseProvider provider) {
        List<Object> fields = new ArrayList<Object>();
        for (ConnectionField field : provider.connectionFields()) {
            String type = "INTEGER".equals(field.type().name()) ? "NUMBER" : field.type().name();
            List<Object> options = new ArrayList<Object>();
            for (ConnectionFieldOption option : field.options()) {
                options.add(ApiPayloads.map("value", option.value(), "label", option.label()));
            }
            fields.add(ApiPayloads.map("key", field.key(), "label", field.label(), "type", type,
                    "required", field.required(), "defaultValue", field.defaultValue(),
                    "description", field.description(), "options", options));
        }
        List<String> capabilities = new ArrayList<String>();
        for (DatabaseCapability capability : provider.capabilities().values()) capabilities.add(capability.name());
        return ApiPayloads.map("id", provider.id(), "displayName", provider.displayName(),
                "fields", fields, "capabilities", capabilities);
    }

    private static Map<String, Object> sqlDiagnosticMap(SqlDiagnostic diagnostic) {
        return ApiPayloads.map("code", diagnostic.code(), "category", diagnostic.category(),
                "severity", diagnostic.severity(), "message", diagnostic.message(),
                "startOffset", diagnostic.startOffset(), "endOffset", diagnostic.endOffset());
    }

    private static Map<String, Object> profileMap(SavedProfile saved) {
        ConnectionProfile profile = saved.profile();
        return ApiPayloads.map("id", profile.id().toString(), "providerId", profile.providerId(),
                "name", profile.name(), "settings", profile.settings(),
                "rememberPassword", saved.rememberPassword(), "environmentId", saved.environmentId(),
                "revision", saved.revision());
    }

    private SavedProfile completionProfile(Workspace workspace, Map<String, Object> body) throws SQLException {
        String editorId = ApiPayloads.text(body, "editorId");
        String rawProfileId = ApiPayloads.text(body, "profileId");
        if (editorId.isEmpty() == rawProfileId.isEmpty()) {
            throw new ApiException("INVALID_COMPLETION_SOURCE", "补全信息必须且只能指定编辑标签或数据库链接");
        }
        if (!editorId.isEmpty()) {
            SavedProfile saved = workspace.binding(workspace.editors().require(editorId));
            if (saved == null) throw new ApiException("NOT_CONNECTED", "当前编辑标签尚未选择数据库链接");
            return saved;
        }
        return profiles.find(profileId(rawProfileId)).orElseThrow(
                () -> new ApiException("PROFILE_NOT_FOUND", "数据库链接不存在或已删除"));
    }

    private char[] completionPassword(Workspace workspace, SavedProfile saved) throws Exception {
        if (!providerUsesPassword(saved.profile().providerId())) return new char[0];
        char[] password = workspace.cachedPassword(saved.profile().id());
        if (password == null) password = secrets.load(saved.profile().secretRef()).orElse(null);
        if (password == null) throw new ApiException("PASSWORD_REQUIRED", "获取补全信息需要数据库密码");
        return password;
    }

    private static List<DatabaseNamespace> selectedCompletionNamespaces(
            Map<String, Object> body, List<DatabaseNamespace> available) {
        Object raw = body.get("selectedNamespaces");
        if (!(raw instanceof List) || ((List<?>) raw).isEmpty()) {
            throw new ApiException("INVALID_COMPLETION_NAMESPACE", "至少选择一个Schema用于SQL补全");
        }
        Map<String, DatabaseNamespace> allowed = new LinkedHashMap<String, DatabaseNamespace>();
        for (DatabaseNamespace namespace : available) allowed.put(namespaceIdentity(
                namespace.catalog(), namespace.schema()), namespace);
        List<DatabaseNamespace> selected = new ArrayList<DatabaseNamespace>();
        Set<String> seen = new LinkedHashSet<String>();
        for (Object item : (List<?>) raw) {
            if (!(item instanceof Map)) throw new ApiException("INVALID_COMPLETION_NAMESPACE", "Schema选择格式无效");
            @SuppressWarnings("unchecked") Map<String, Object> value = (Map<String, Object>) item;
            String identity = namespaceIdentity(ApiPayloads.text(value, "catalog"), ApiPayloads.text(value, "schema"));
            DatabaseNamespace namespace = allowed.get(identity);
            if (namespace == null) throw new ApiException("INVALID_COMPLETION_NAMESPACE", "选择了不可访问的Schema");
            if (seen.add(identity)) selected.add(namespace);
        }
        return selected;
    }

    private static String namespaceIdentity(String catalog, String schema) {
        return (catalog == null ? "" : catalog).toUpperCase(Locale.ROOT) + '\u0000'
                + (schema == null ? "" : schema).toUpperCase(Locale.ROOT);
    }

    private static Map<String, Object> completionNamespaceMap(DatabaseNamespace value) {
        return ApiPayloads.map("key", CompletionSnapshotService.namespaceKey(value.catalog(), value.schema()),
                "catalog", value.catalog(), "schema", value.schema(), "label", value.label(),
                "kind", value.kind().name().toLowerCase(Locale.ROOT), "current", value.current(),
                "system", value.system());
    }

    private static Map<String, Object> completionSnapshotMap(Snapshot snapshot) {
        List<Object> namespaces = new ArrayList<Object>();
        for (NamespaceSnapshot namespace : snapshot.namespaces()) {
            List<Object> objects = new ArrayList<Object>();
            for (ObjectSnapshot object : namespace.objects()) {
                List<Object> columns = new ArrayList<Object>();
                for (ColumnSnapshot column : object.columns()) {
                    columns.add(ApiPayloads.map("name", column.name(), "typeName", column.typeName(),
                            "remarks", column.remarks()));
                }
                objects.add(ApiPayloads.map("name", object.name(), "kind", object.kind(),
                        "remarks", object.remarks(), "columns", columns));
            }
            namespaces.add(ApiPayloads.map("key", namespace.key(), "catalog", namespace.catalog(),
                    "schema", namespace.schema(), "label", namespace.label(), "objects", objects));
        }
        List<Object> synonyms = new ArrayList<Object>();
        for (CompletionSynonymInfo synonym : snapshot.synonyms()) synonyms.add(completionSynonymMap(synonym));
        Map<String, Object> coverage = ApiPayloads.map(
                "objects", snapshot.objectsComplete() ? "complete" : "partial",
                "columns", snapshot.columnsComplete() ? "complete" : "partial",
                "synonyms", snapshot.synonymsComplete() ? "complete" : "partial");
        return ApiPayloads.map("formatVersion", snapshot.formatVersion(), "providerId", snapshot.providerId(),
                "sourceProfileId", snapshot.sourceProfileId(), "generatedAt", snapshot.generatedAt(),
                "defaultNamespaceKey", snapshot.defaultNamespaceKey(),
                "selectedNamespaceKeys", snapshot.selectedNamespaceKeys(), "namespaces", namespaces,
                "synonyms", synonyms, "coverage", coverage);
    }

    private static Map<String, Object> completionSynonymMap(CompletionSynonymInfo value) {
        String namespaceKey = value.publicSynonym() ? "public"
                : CompletionSnapshotService.namespaceKey("", value.owner());
        String targetNamespaceKey = value.targetOwner().isEmpty() ? ""
                : CompletionSnapshotService.namespaceKey("", value.targetOwner());
        return ApiPayloads.map("namespaceKey", namespaceKey, "name", value.name(),
                "targetNamespaceKey", targetNamespaceKey, "targetSchema", value.targetOwner(),
                "targetName", value.targetName(), "databaseLink", value.databaseLink(),
                "isPublic", value.publicSynonym());
    }

    private static Map<String, Object> objectStreamRecord(String type, List<DatabaseObject> objects) {
        List<Object> values = new ArrayList<Object>(objects.size());
        for (DatabaseObject object : objects) {
            values.add(ApiPayloads.map("namespaceKey",
                    CompletionSnapshotService.namespaceKey(object.catalog(), object.schema()),
                    "catalog", object.catalog(), "schema", object.schema(), "name", object.name(),
                    "kind", object.type() == DatabaseObjectType.VIEW ? "view" : "table",
                    "remarks", object.remarks()));
        }
        return ApiPayloads.map("type", type, "values", values);
    }

    private static void writerLine(NdjsonWriter writer, Map<String, Object> value) throws SQLException {
        try {
            writer.line(value);
        } catch (IOException exception) {
            throw new SQLException("补全元数据流已断开", exception);
        }
    }

    private static Map<String, Object> objectDescriptorMap(DatabaseObject object) {
        String namespace = object.schema().isEmpty() ? object.catalog() : object.schema();
        String qualified = namespace.isEmpty() ? object.name() : namespace + "." + object.name();
        return ApiPayloads.map("catalog", object.catalog(), "schema", object.schema(), "name", object.name(),
                "type", object.type().name(), "remarks", object.remarks(), "qualifiedName", qualified);
    }

    private static Map<String, Object> objectColumnMap(ColumnInfo column) {
        return ApiPayloads.map("name", column.name(), "typeName", column.typeName(), "length", column.size(),
                "precision", column.size(), "scale", column.scale(), "nullable", column.nullable(),
                "defaultValue", column.defaultValue(), "primaryKey", column.primaryKey(),
                "autoIncrement", column.autoIncrement(), "generated", column.generated(),
                "remarks", column.remarks(), "ordinal", column.ordinal());
    }

    private static Map<String, Object> objectIndexMap(ObjectIndexInfo index) {
        List<Object> columns = new ArrayList<Object>();
        for (ObjectIndexColumnInfo column : index.columns()) columns.add(ApiPayloads.map(
                "name", column.name(), "expression", column.expression(), "direction", column.direction(),
                "ordinal", column.ordinal()));
        return ApiPayloads.map("name", index.name(), "primary", index.primary(), "unique", index.unique(),
                "type", index.type(), "status", index.status(), "visible", index.visible(),
                "partitioned", index.partitioned(), "tablespace", index.tablespace(), "columns", columns);
    }

    private static Map<String, Object> objectPartitionMap(ObjectPartitionInfo partition) {
        return ApiPayloads.map("id", partition.id(), "name", partition.name(), "parentName", partition.parentName(),
                "position", partition.position(), "method", partition.method(), "expression", partition.expression(),
                "boundary", partition.boundary(), "tablespace", partition.tablespace(),
                "estimatedRows", partition.estimatedRows(), "dataBytes", partition.dataBytes(),
                "hasSubpartitions", partition.hasSubpartitions());
    }

    private static Map<String, Object> systemMap(SystemEntry value) {
        return ApiPayloads.map("id", value.id(), "name", value.name(), "revision", value.revision());
    }

    private static Map<String, Object> environmentMap(EnvironmentEntry value) {
        return ApiPayloads.map("id", value.id(), "systemId", value.systemId(),
                "name", value.name(), "revision", value.revision());
    }

    private static List<Map<String, Object>> metadataGroups(DatabaseProvider provider, String catalog, String schema) {
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        addGroup(result, provider, catalog, schema, DatabaseObjectType.TABLE, DatabaseCapability.TABLES);
        addGroup(result, provider, catalog, schema, DatabaseObjectType.VIEW, DatabaseCapability.VIEWS);
        addGroup(result, provider, catalog, schema, DatabaseObjectType.INDEX, DatabaseCapability.INDEXES);
        addGroup(result, provider, catalog, schema, DatabaseObjectType.CONSTRAINT, DatabaseCapability.CONSTRAINTS);
        addGroup(result, provider, catalog, schema, DatabaseObjectType.TRIGGER, DatabaseCapability.TRIGGERS);
        addGroup(result, provider, catalog, schema, DatabaseObjectType.SEQUENCE, DatabaseCapability.SEQUENCES);
        addGroup(result, provider, catalog, schema, DatabaseObjectType.SYNONYM, DatabaseCapability.SYNONYMS);
        addGroup(result, provider, catalog, schema, DatabaseObjectType.TYPE, DatabaseCapability.TYPES);
        addGroup(result, provider, catalog, schema, DatabaseObjectType.PROCEDURE, DatabaseCapability.PROCEDURES);
        addGroup(result, provider, catalog, schema, DatabaseObjectType.FUNCTION, DatabaseCapability.FUNCTIONS);
        addGroup(result, provider, catalog, schema, DatabaseObjectType.PACKAGE, DatabaseCapability.PACKAGES);
        return result;
    }

    private static final class NdjsonWriter {
        private final OutputStreamWriter writer;
        private final ObjectMapper mapper;
        private long bytes;

        private NdjsonWriter(OutputStreamWriter writer, ObjectMapper mapper) {
            this.writer = writer;
            this.mapper = mapper;
        }

        private void line(Map<String, Object> value) throws IOException {
            String json = mapper.writeValueAsString(value);
            writer.write(json);
            writer.write('\n');
            writer.flush();
            bytes += json.getBytes(StandardCharsets.UTF_8).length + 1L;
        }

        private long bytes() { return bytes; }
    }

    /** Converts provider Writer calls directly into flushed NDJSON chunks. */
    private static final class DdlEventWriter extends Writer {
        private final NdjsonWriter target;
        private int sequence;
        private long characters;
        private long contentBytes;
        private DdlEventWriter(NdjsonWriter target) { this.target = target; }
        @Override public void write(char[] value, int offset, int length) throws IOException {
            if (length <= 0) return;
            write(new String(value, offset, length));
        }
        @Override public void write(String value) throws IOException {
            if (value == null || value.isEmpty()) return;
            target.line(ApiPayloads.map("type", "chunk", "sequence", sequence++, "text", value));
            characters += value.length();
            contentBytes += value.getBytes(StandardCharsets.UTF_8).length;
        }
        @Override public void flush() { }
        @Override public void close() { }
        private long characters() { return characters; }
        private long contentBytes() { return contentBytes; }
    }

    private static final class CompletionProgressEmitter {
        private static final long INTERVAL_NANOS = 250_000_000L;
        private final Workspace workspace;
        private final String loadId;
        private final String sourceProfileId;
        private final String environmentId;
        private String phase = "";
        private long lastEmission;

        private CompletionProgressEmitter(Workspace workspace, String loadId,
                                          String sourceProfileId, String environmentId) {
            this.workspace = workspace;
            this.loadId = loadId;
            this.sourceProfileId = sourceProfileId;
            this.environmentId = environmentId;
        }

        private void emit(String nextPhase, long completed, String message) {
            long now = System.nanoTime();
            if (nextPhase.equals(phase) && completed > 0 && now - lastEmission < INTERVAL_NANOS) return;
            phase = nextPhase;
            lastEmission = now;
            workspace.events().emit("metadata.completionProgress", ApiPayloads.map(
                    "loadId", loadId, "phase", nextPhase, "completed", completed, "total", 0,
                    "message", message, "sourceProfileId", sourceProfileId,
                    "environmentId", environmentId));
        }
    }

    private static void addGroup(List<Map<String, Object>> result, DatabaseProvider provider, String catalog, String schema,
                                 DatabaseObjectType type, DatabaseCapability capability) {
        if (provider.capabilities().supports(capability)) result.add(node("group", type.displayName(), false,
                catalog, schema, type.name(), null, type.displayName()));
    }

    private static Map<String, Object> node(String kind, String label, boolean leaf, String catalog,
                                             String schema, String objectType, String name, String detail) {
        String rawId = kind + "|" + catalog + "|" + schema + "|" + objectType + "|" + name + "|" + label;
        return ApiPayloads.map("id", UUID.nameUUIDFromBytes(rawId.getBytes(StandardCharsets.UTF_8)).toString(),
                "label", label, "kind", kind, "leaf", leaf, "catalog", catalog,
                "schema", schema, "objectType", objectType, "name", name, "detail", detail);
    }

    private static DatabaseObject objectFrom(Map<String, Object> body) {
        return new DatabaseObject(objectType(ApiPayloads.required(body, "objectType")),
                ApiPayloads.text(body, "catalog"), ApiPayloads.text(body, "schema"),
                ApiPayloads.required(body, "name"), ApiPayloads.text(body, "remarks"),
                Collections.<String, String>emptyMap());
    }

    private static DatabaseObjectType objectType(String raw) {
        try { return DatabaseObjectType.valueOf(raw); }
        catch (IllegalArgumentException exception) { throw new ApiException("INVALID_OBJECT_TYPE", "数据库对象类型无效"); }
    }

    private static char delimiter(Map<String, Object> body) {
        String value = ApiPayloads.text(body, "delimiter");
        return "\\t".equals(value) || "\t".equals(value) ? '\t' : value.isEmpty() ? ',' : value.charAt(0);
    }

    private static int integer(Map<String, Object> body, String key, int defaultValue) {
        Object value = body.get(key);
        if (value == null) return defaultValue;
        if (value instanceof Number) return ((Number) value).intValue();
        try { return Integer.parseInt(String.valueOf(value)); }
        catch (NumberFormatException exception) {
            throw new ApiException("INVALID_NUMBER", key + " 必须是整数");
        }
    }

    private static long longValue(Map<String, Object> body, String key) {
        Object value = body == null ? null : body.get(key);
        if (value instanceof Number) return ((Number) value).longValue();
        try { return Long.parseLong(String.valueOf(value)); }
        catch (NumberFormatException exception) {
            throw new ApiException("INVALID_NUMBER", key + " 必须是整数");
        }
    }

    private static StatementResult result(EditorSession editor, UUID executionId, int index) {
        QueryExecution execution = editor.execution(executionId);
        if (execution == null || index < 0 || index >= execution.results().size()) {
            throw new ApiException("RESULT_NOT_FOUND", "查询结果不存在或已经过期");
        }
        StatementResult result = execution.results().get(index);
        if (result.isExecutionPlan()) throw new ApiException("PLAN_NOT_DATA", "执行计划不支持数据分页、编辑或导出");
        return result;
    }

    private static List<Integer> exportIndices(Map<String, Object> body, String key, int size, String label,
                                               boolean allowEmpty) {
        Object raw = body == null ? null : body.get(key);
        if (!(raw instanceof List) || (!allowEmpty && ((List<?>) raw).isEmpty())) {
            throw new ApiException("INVALID_EXPORT_RANGE", "导出" + label + "不能为空");
        }
        List<Integer> result = new ArrayList<Integer>();
        Set<Integer> seen = new LinkedHashSet<Integer>();
        for (Object value : (List<?>) raw) {
            int index = exportIndex(value, label);
            if (index < 0 || index >= size) throw new ApiException("STALE_EXPORT_RANGE", "导出" + label + "已过期");
            if (!seen.add(index)) throw new ApiException("INVALID_EXPORT_RANGE", "导出" + label + "索引不能重复");
            result.add(index);
        }
        if (!allowEmpty && result.isEmpty()) throw new ApiException("INVALID_EXPORT_RANGE", "导出" + label + "不能为空");
        return result;
    }

    private static int exportIndex(Object value, String label) {
        if (value instanceof Number) {
            double numeric = ((Number) value).doubleValue();
            if (!Double.isFinite(numeric) || numeric != Math.rint(numeric)
                    || numeric < Integer.MIN_VALUE || numeric > Integer.MAX_VALUE) {
                throw new ApiException("INVALID_EXPORT_RANGE", "导出" + label + "索引无效");
            }
            return (int) numeric;
        }
        try { return Integer.parseInt(String.valueOf(value)); }
        catch (NumberFormatException exception) {
            throw new ApiException("INVALID_EXPORT_RANGE", "导出" + label + "索引无效");
        }
    }

    private static List<Integer> allIndices(int size) {
        List<Integer> result = new ArrayList<Integer>(size);
        for (int index = 0; index < size; index++) result.add(index);
        return result;
    }

    private static ResultExportService.ExportTarget parseExportTarget(EditorSession editor,
                                                                      Map<String, Object> body,
                                                                      String scope,
                                                                      Set<UUID> executionIds) {
        final Object rawResultIndex = body == null ? null : body.get("resultIndex");
        final int resultIndex = rawResultIndex == null ? -1 : exportIndex(rawResultIndex, "结果");
        if (resultIndex < 0) throw new ApiException("INVALID_RESULT_INDEX", "结果序号无效");
        final UUID executionId = resultExecution(editor, ApiPayloads.required(body, "executionId"));
        if (editor.historicalExecution(executionId)) {
            throw new ApiException("HISTORICAL_RESULT", "断线前结果快照不能通过服务端导出");
        }
        final StatementResult source = result(editor, executionId, resultIndex);
        if (!source.hasRows()) throw new ApiException("RESULT_NOT_EXPORTABLE", "当前结果没有可导出的字段");
        final List<Integer> rows = "visible".equals(scope)
                ? exportIndices(body, "rowIndices", source.rows().size(), "行", true) : Collections.<Integer>emptyList();
        final List<Integer> columns = "visible".equals(scope)
                ? exportIndices(body, "columnIndices", source.columns().size(), "字段", false) : allIndices(source.columns().size());
        final String title = ApiPayloads.text(body, "title").trim();
        final String sheetName = ApiPayloads.text(body, "sheetName").trim();
        final Object rawWorkbookIndex = body == null ? null : body.get("workbookIndex");
        final int workbookIndex = rawWorkbookIndex == null ? 0 : exportIndex(rawWorkbookIndex, "工作簿");
        if (workbookIndex < 0) throw new ApiException("INVALID_EXPORT_OPTIONS", "工作簿序号无效");
        final List<String> columnRemarks = parseColumnRemarks(body);
        executionIds.add(executionId);
        return new ResultExportService.ExportTarget(source, title, sheetName, workbookIndex, rows, columns, columnRemarks);
    }

    private static boolean parseIncludeSourceSql(Object raw) {
        if (raw == null) {
            return false;
        }
        if (raw instanceof Boolean) {
            return ((Boolean) raw).booleanValue();
        }
        String text = String.valueOf(raw).trim().toLowerCase(Locale.ROOT);
        if ("true".equals(text)) {
            return true;
        }
        if ("false".equals(text)) {
            return false;
        }
        throw new ApiException("INVALID_EXPORT_OPTIONS", "导出原始 SQL 开关设置无效");
    }

    private static List<String> parseColumnRemarks(Map<String, Object> body) {
        Object raw = body == null ? null : body.get("columnRemarks");
        if (!(raw instanceof List)) {
            return Collections.emptyList();
        }
        List<?> values = (List<?>) raw;
        List<String> remarks = new ArrayList<String>(values.size());
        for (Object value : values) {
            remarks.add(value == null ? "" : String.valueOf(value));
        }
        return remarks;
    }

    private static MediaType exportContentType(String filename, String format) {
        return filename.endsWith(".zip")
                ? MediaType.parseMediaType("application/zip")
                : "excel".equals(format)
                ? MediaType.parseMediaType(ConnectionWorkbookService.CONTENT_TYPE)
                : "sql".equals(format)
                ? new MediaType("text", "plain", StandardCharsets.UTF_8)
                : new MediaType("text", "csv", StandardCharsets.UTF_8);
    }

    private static ResponseEntity<StreamingResponseBody> resultExportResponse(String filename, String format,
                                                                                StreamingResponseBody body) {
        return ResponseEntity.ok().contentType(exportContentType(filename, format))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
                .header(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS, HttpHeaders.CONTENT_DISPOSITION)
                .header(HttpHeaders.CACHE_CONTROL, "no-store").body(body);
    }

    private static ResponseEntity<byte[]> xlsxResponse(String filename, byte[] body) {
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(ConnectionWorkbookService.CONTENT_TYPE))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
                .header(HttpHeaders.CACHE_CONTROL, "no-store").body(body);
    }

    private static void cacheImportedPasswords(Workspace workspace, Object rawRows,
                                               Map<String, Object> result) {
        if (!(rawRows instanceof List) || !(result.get("rows") instanceof List)) return;
        Map<String, String> profileIds = new LinkedHashMap<String, String>();
        for (Object raw : (List<?>) result.get("rows")) {
            if (!(raw instanceof Map)) continue;
            @SuppressWarnings("unchecked") Map<String, Object> row = (Map<String, Object>) raw;
            profileIds.put(ApiPayloads.text(row, "rowId"), ApiPayloads.text(row, "profileId"));
        }
        for (Object raw : (List<?>) rawRows) {
            if (!(raw instanceof Map)) continue;
            @SuppressWarnings("unchecked") Map<String, Object> row = (Map<String, Object>) raw;
            String password = ApiPayloads.text(row, "password");
            String profileId = profileIds.get(ApiPayloads.text(row, "rowId"));
            if (password.isEmpty() || profileId == null || profileId.isEmpty()) continue;
            char[] value = password.toCharArray();
            try { workspace.cachePassword(UUID.fromString(profileId), value); }
            finally { Arrays.fill(value, '\0'); }
        }
    }
}
