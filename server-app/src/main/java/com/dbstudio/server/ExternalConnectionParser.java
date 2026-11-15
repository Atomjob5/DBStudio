package com.dbstudio.server;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;
import org.xml.sax.helpers.DefaultHandler;

/** Reads external files into the same editable, transient drafts used by the Excel importer. */
final class ExternalConnectionParser {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int MAX_ROWS = 5000;

    List<Map<String, Object>> navicat(byte[] bytes) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        factory.setXIncludeAware(false); factory.setExpandEntityReferences(false);
        javax.xml.parsers.DocumentBuilder builder = factory.newDocumentBuilder();
        builder.setErrorHandler(new DefaultHandler() {
            @Override public void error(SAXParseException e) throws SAXException { throw e; }
            @Override public void fatalError(SAXParseException e) throws SAXException { throw e; }
        });
        Element root = builder.parse(new ByteArrayInputStream(bytes)).getDocumentElement();
        if (!"Connections".equals(root.getTagName())) throw invalid();
        NodeList connections = root.getElementsByTagName("Connection");
        checkCount(connections.getLength());
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        for (int i = 0; i < connections.getLength(); i++) {
            Element connection = (Element) connections.item(i);
            String type = connection.getAttribute("ConnType");
            Map<String, Object> row = row("navicat", String.valueOf(i + 1), i + 1,
                    connection.getAttribute("ConnectionName"), type);
            row.put("sourceFolder", first(connection.getAttribute("Group"), connection.getAttribute("Folder")));
            Map<String, String> settings = settings(row);
            settings.put("host", connection.getAttribute("Host"));
            settings.put("port", connection.getAttribute("Port"));
            settings.put("username", connection.getAttribute("UserName"));
            settings.put("database", connection.getAttribute("Database"));
            if ("oracle".equals(row.get("providerId"))) {
                String mode = connection.getAttribute("OraServiceNameType");
                settings.put("connectionMode", "SID".equalsIgnoreCase(mode) ? "sid" : "service");
                settings.put("service", first(connection.getAttribute("ServiceName"), connection.getAttribute("Database")));
                if (!mode.isEmpty() && !Arrays.asList("SID", "SERVICENAME", "SERVICE NAME", "SERVICE").contains(mode.toUpperCase(Locale.ROOT))) {
                    issue(row, "ORACLE_MODE", "error", "无法识别 Oracle Service Name/SID 类型，请移除此项后手动创建");
                }
                if ("TNS".equalsIgnoreCase(connection.getAttribute("OraConnType")) || !connection.getAttribute("TNS").isEmpty()) {
                    issue(row, "TNS", "error", "暂不支持迁移 Oracle TNS 配置");
                }
                String role = connection.getAttribute("OraRole");
                if (!role.isEmpty() && !"DEFAULT".equalsIgnoreCase(role)) issue(row, "ROLE", "error", "暂不支持迁移 Oracle 特权角色");
            }
            for (String flag : Arrays.asList("SSH", "SSL", "HTTP", "HTTP_Proxy", "NamedPipe", "OraOSAuthen")) {
                if (enabled(connection.getAttribute(flag))) issue(row, flag, "error", "暂不支持迁移已启用的 " + flag + " 配置");
            }
            String cloud = connection.getAttribute("ServiceProvider");
            if (!cloud.isEmpty() && !"Default".equalsIgnoreCase(cloud)) issue(row, "CLOUD_AUTH", "error", "暂不支持迁移云服务认证配置");
            String encrypted = connection.getAttribute("Password");
            if (!encrypted.isEmpty()) {
                try {
                    // NCX schema versions do not uniquely identify the password cipher.
                    String version = root.getAttribute("Ver");
                    if (!version.isEmpty() && !version.matches("1\\.[0-4]")) {
                        credentialIssue(row, "unsupported", "此 NCX 密码版本暂不支持，请手动填写密码");
                    } else {
                        String password;
                        try { password = ConnectionImportCredentials.navicat(encrypted, false); }
                        catch (Exception invalidAes) { password = ConnectionImportCredentials.navicat(encrypted, true); }
                        recovered(row, password);
                    }
                } catch (Exception ignored) { credentialIssue(row, "failed", "密码恢复失败，请手动填写密码"); }
            }
            missingIdentity(row);
            result.add(row);
        }
        return result;
    }

    List<Map<String, Object>> dbeaver(byte[] bytes, byte[] credentialsBytes) throws Exception {
        JsonNode root = JSON.readTree(bytes);
        if (root == null || !root.isObject() || !root.path("connections").isObject()) throw invalid();
        checkCount(root.path("connections").size());
        JsonNode credentials = JSON.createObjectNode();
        boolean credentialsFailed = false;
        if (credentialsBytes != null) {
            byte[] plaintext = null;
            try {
                plaintext = ConnectionImportCredentials.dbeaver(credentialsBytes);
                credentials = JSON.readTree(plaintext);
                if (credentials == null || !credentials.isObject()) throw invalid();
            } catch (Exception ignored) { credentialsFailed = true; }
            finally { if (plaintext != null) Arrays.fill(plaintext, (byte) 0); }
        }
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        Iterator<Map.Entry<String, JsonNode>> entries = root.path("connections").fields();
        while (entries.hasNext()) {
            Map.Entry<String, JsonNode> entry = entries.next();
            JsonNode connection = entry.getValue();
            if (!connection.isObject()) throw invalid();
            JsonNode config = connection.path("configuration");
            String driver = connection.path("driver").asText("");
            String provider = connection.path("provider").asText("");
            String type = first(driver, provider);
            Map<String, Object> row = row("dbeaver", entry.getKey(), result.size() + 1,
                    connection.path("name").asText(""), type);
            // DBeaver's generic provider covers many unrelated JDBC drivers: never guess from it.
            if ("mysql".equals(provider) && (driver.isEmpty() || "mysql8".equals(driver) || "mysql5".equals(driver))) row.put("providerId", "mysql");
            if ("oracle".equals(provider) && (driver.isEmpty() || "oracle_thin".equals(driver))) row.put("providerId", "oracle");
            row.put("sourceFolder", connection.path("folder").asText(""));
            row.put("sourceType", config.path("type").asText(""));
            Map<String, String> settings = settings(row);
            settings.put("host", config.path("host").asText(""));
            settings.put("port", config.path("port").asText(""));
            settings.put("database", config.path("database").asText(""));
            settings.put("username", first(config.path("credentials").path("user").asText(""),
                    first(config.path("user").asText(""), config.path("auth-properties").path("userName").asText(""))));
            if ("oracle".equals(row.get("providerId"))) {
                JsonNode providerProperties = config.path("provider-properties");
                String mode = providerProperties.path("@dbeaver-sid-service@").asText(
                        providerProperties.path("connection-type").asText("SERVICE"));
                String connectionType = providerProperties.path("@dbeaver-connection-type@").asText("BASIC");
                if (!"BASIC".equals(connectionType) && !("CUSTOM".equals(connectionType) && !config.path("url").asText("").isEmpty())) {
                    issue(row, "ORACLE_CONNECTION_TYPE", "error", "暂不支持迁移 Oracle TNS 或其他连接方式");
                }
                if (!"THIN".equals(providerProperties.path("@dbeaver-driver-type@").asText("THIN"))) {
                    issue(row, "ORACLE_DRIVER", "error", "暂不支持迁移 Oracle OCI 驱动配置");
                }
                settings.put("connectionMode", "SID".equalsIgnoreCase(mode) ? "sid" : "service");
                settings.put("service", config.path("database").asText(""));
                if (!"SID".equalsIgnoreCase(mode) && !"SERVICE".equalsIgnoreCase(mode)) issue(row, "ORACLE_MODE", "error", "暂不支持此 Oracle 连接方式");
            }
            String url = config.path("url").asText("");
            if (!url.isEmpty()) applyUrl(row, url);
            JsonNode handlers = config.path("handlers");
            Iterator<JsonNode> handlerValues = handlers.elements();
            while (handlerValues.hasNext()) {
                if (handlerValues.next().path("enabled").asBoolean(false)) {
                    issue(row, "NETWORK_HANDLER", "error", "暂不支持迁移已启用的 SSH、TLS 或代理处理器"); break;
                }
            }
            if (!config.path("network-profile").asText("").isEmpty()
                    || !config.path("config-profile").asText("").isEmpty()
                    || !connection.path("auth-profile").asText("").isEmpty()
                    || !config.path("auth-profile").asText("").isEmpty()
                    || !connection.path("network-profile").asText("").isEmpty()) {
                issue(row, "CONFIG_PROFILE", "error", "连接依赖外部网络或认证配置，无法等价迁移");
            }
            for (JsonNode event : config.path("events")) if (event.path("enabled").asBoolean(false)) {
                issue(row, "CONNECTION_EVENT", "error", "暂不支持迁移连接前后执行的命令"); break;
            }
            Iterator<String> providerKeys = config.path("provider-properties").fieldNames();
            while (providerKeys.hasNext()) {
                String key = providerKeys.next();
                if (!"oracle".equals(row.get("providerId")) || !Arrays.asList("connection-type", "@dbeaver-sid-service@",
                        "@dbeaver-connection-type@", "@dbeaver-driver-type@").contains(key)) {
                    issue(row, "PROVIDER_PROPERTIES", "error", "此连接包含额外驱动配置，无法等价迁移"); break;
                }
            }
            String authModel = config.path("auth-model").asText("native");
            if (!authModel.isEmpty() && !"native".equals(authModel)) issue(row, "AUTH_MODEL", "error", "暂不支持迁移此认证方式");
            if (config.path("properties").size() > 0 || config.path("bootstrap").size() > 0) {
                issue(row, "SESSION_PROPERTIES", "error", "此连接包含额外 JDBC 属性或会话初始化设置，无法等价迁移");
            }
            JsonNode auth = credentials.path(entry.getKey()).path("#connection");
            for (JsonNode authProperties : Arrays.asList(config.path("auth-properties"), config.path("credentials"), auth)) {
                Iterator<String> authKeys = authProperties.fieldNames();
                while (authKeys.hasNext()) {
                    String key = authKeys.next();
                    if (!Arrays.asList("user", "userName", "username", "password").contains(key)) {
                        issue(row, "AUTH_PROPERTIES", "error", "凭据包含额外认证参数，无法等价迁移"); break;
                    }
                }
            }
            String username = first(auth.path("user").asText(""), first(auth.path("userName").asText(""), auth.path("username").asText("")));
            if (!username.isEmpty()) settings.put("username", username);
            if (credentialsFailed) credentialIssue(row, "failed", "凭据文件无法恢复，可能受主密码保护，请手动填写用户名和密码");
            else if (auth.has("password") && auth.path("password").isTextual()) recovered(row, auth.path("password").asText());
            else if (config.path("credentials").path("password").isTextual()) recovered(row, config.path("credentials").path("password").asText());
            else if (config.path("auth-properties").path("password").isTextual()) recovered(row, config.path("auth-properties").path("password").asText());
            else if (config.has("password") && config.path("password").isTextual()) recovered(row, config.path("password").asText());
            else credentialIssue(row, "missing", credentialsBytes == null ? "未提供配套凭据文件，可手动填写用户名和密码" : "凭据文件中没有匹配的数据库密码，可手动填写");
            missingIdentity(row);
            result.add(row);
        }
        return result;
    }

    private static void applyUrl(Map<String, Object> row, String url) {
        String provider = String.valueOf(row.get("providerId"));
        boolean databaseUrl = "mysql".equals(provider) || "oceanbase-oracle".equals(provider);
        Pattern pattern = databaseUrl
                ? Pattern.compile(Pattern.quote("oceanbase-oracle".equals(provider) ? "jdbc:oceanbase:oracle://" : "jdbc:mysql://")
                        + "(\\[[^\\]]+\\]|[^/:?;,@]+)(?::([0-9]+))?(?:/([^?;#]*))?")
                : "oracle".equals(provider)
                ? Pattern.compile("jdbc:oracle:thin:@(?://)?(\\[[^\\]]+\\]|[^/:?;,@]+):([0-9]+)([/:])([^/?;#:@]+)") : null;
        Matcher match = pattern == null ? null : pattern.matcher(url);
        if (match == null || !match.matches()) {
            issue(row, "CONNECTION_URL", "error", "连接 URL 包含不支持的格式或参数，无法等价迁移"); return;
        }
        Map<String, String> settings = settings(row);
        settings.put("host", match.group(1));
        settings.put("port", match.group(2) == null ? ("oceanbase-oracle".equals(provider) ? "2881" : "3306") : match.group(2));
        if (databaseUrl) settings.put("database", match.group(3) == null ? "" : match.group(3));
        else {
            settings.put("connectionMode", ":".equals(match.group(3)) ? "sid" : "service");
            settings.put("service", match.group(4));
        }
    }

    private static Map<String, Object> row(String format, String sourceId, int position, String name, String type) {
        Map<String, Object> row = new LinkedHashMap<String, Object>();
        row.put("rowId", UUID.randomUUID().toString()); row.put("profileId", UUID.randomUUID().toString());
        row.put("sourceFormat", format); row.put("sourceId", sourceId); row.put("sourceRow", position);
        row.put("sourceFolder", ""); row.put("sourceType", type); row.put("name", name);
        String provider = type.toLowerCase(Locale.ROOT);
        if ("oracle_thin".equals(provider)) provider = "oracle";
        if ("mysql8".equals(provider) || "mysql5".equals(provider)) provider = "mysql";
        row.put("providerId", provider);
        row.put("systemName", ""); row.put("environmentName", ""); row.put("credentialStatus", "missing");
        row.put("settings", new LinkedHashMap<String, String>());
        row.put("issues", new ArrayList<Map<String, Object>>());
        return row;
    }

    private static void missingIdentity(Map<String, Object> row) {
        // Unlike a manually created connection, an absent imported host/user must not silently become localhost/root.
        if (settings(row).getOrDefault("host", "").trim().isEmpty()) issue(row, "MISSING_HOST", "error", "来源配置缺少主机，请补填主机", "host");
        if ("oracle".equals(row.get("providerId")) && settings(row).getOrDefault("service", "").trim().isEmpty()) {
            issue(row, "MISSING_SERVICE", "error", "来源配置缺少服务名或 SID，请补填", "service");
        }
        if (settings(row).getOrDefault("username", "").trim().isEmpty()) issue(row, "MISSING_USERNAME", "error", "来源配置缺少用户名，请补填用户名", "username");
    }

    private static void recovered(Map<String, Object> row, String password) {
        row.put("password", password); row.put("rememberPassword", !password.isEmpty()); row.put("credentialStatus", "recovered");
    }

    private static void credentialIssue(Map<String, Object> row, String status, String message) {
        row.put("credentialStatus", status); issue(row, "CREDENTIALS", "warning", message);
    }

    private static void issue(Map<String, Object> row, String code, String severity, String message) {
        issue(row, code, severity, message, "");
    }
    @SuppressWarnings("unchecked")
    private static void issue(Map<String, Object> row, String code, String severity, String message, String field) {
        ((List<Map<String, Object>>) row.get("issues")).add(ApiPayloads.map(
                "code", code, "severity", severity, "message", message, "field", field));
    }
    @SuppressWarnings("unchecked") private static Map<String, String> settings(Map<String, Object> row) {
        return (Map<String, String>) row.get("settings");
    }
    private static String first(String one, String two) { return one.isEmpty() ? two : one; }
    private static boolean enabled(String text) { return "true".equalsIgnoreCase(text) || "1".equals(text); }
    private static void checkCount(int size) {
        if (size == 0) throw new ApiException("EMPTY_CONNECTION_IMPORT", "配置文件中没有可导入的连接");
        if (size > MAX_ROWS) throw new ApiException("CONNECTION_IMPORT_TOO_LARGE", "单次最多导入 5000 条数据库链接");
    }
    private static ApiException invalid() { return new ApiException("INVALID_CONNECTION_IMPORT_FILE", "配置文件结构无效"); }
}
