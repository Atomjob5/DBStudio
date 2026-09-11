package com.dbstudio.oceanbase.oracle;

import com.dbstudio.oracle.common.PlanValidation;
import com.dbstudio.spi.DatabaseSession;
import com.dbstudio.spi.ExecutionPlan;
import com.dbstudio.spi.ExecutionPlanAdapter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Execution-plan support for an OceanBase tenant running in Oracle mode. */
public final class OceanBaseExecutionPlanAdapter implements ExecutionPlanAdapter {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern CHILD = Pattern.compile("^CHILD_(\\d+)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern TEXT_DETAIL = Pattern.compile("^\\s*(\\d+)\\s*-\\s*(.*)$");
    private static final Set<String> JSON_CORE_FIELDS = new HashSet<String>();
    static {
        Collections.addAll(JSON_CORE_FIELDS, "ID", "OPERATOR", "NAME", "EST.ROWS", "EST.TIME(US)",
                "COST", "ACCESS", "ACCESS_TYPE", "INDEX", "KEY");
    }

    @Override public void validate(String sql) throws SQLException { PlanValidation.validate(sql); }

    /**
     * Gets the original EXTENDED/traditional text and the JSON plan on the same JDBC session.
     * The text is retained for the text view even when JSON is unavailable.
     */
    @Override public ExecutionPlan explain(DatabaseSession session, String sql, Control control) throws SQLException {
        validate(sql);
        try {
            control.checkCancelled();
            String rawText = readPlan(session, "EXPLAIN EXTENDED " + sql, control);
            control.checkCancelled();

            String jsonText = null;
            String jsonFailure = null;
            try {
                jsonText = readPlan(session, "EXPLAIN FORMAT = JSON " + sql, control);
                control.checkCancelled();
            } catch (SQLException failure) {
                // A real cancellation must escape. Other JSON-only failures are safe to
                // downgrade because the traditional plan has already been obtained.
                control.checkCancelled();
                jsonFailure = failure.getMessage();
                if (jsonFailure == null || jsonFailure.trim().isEmpty()) jsonFailure = "JSON 请求失败";
            }

            if (jsonText != null) {
                ExecutionPlan jsonPlan = parseJson(sql, jsonText);
                if (!jsonPlan.getNodes().isEmpty() && jsonPlan.getWarning().isEmpty()) {
                    return new ExecutionPlan(sql, "oceanbase-oracle", rawText,
                            jsonPlan.getNodes(), "");
                }
                jsonFailure = jsonPlan.getWarning();
            }

            ExecutionPlan traditional = parseTraditional(sql, rawText);
            String warning = traditional.getWarning();
            if (jsonFailure != null && !jsonFailure.trim().isEmpty()) {
                warning = "JSON 计划不可用，已使用传统文本计划";
                if (!traditional.getWarning().isEmpty()) warning += "；" + traditional.getWarning();
            }
            return new ExecutionPlan(sql, "oceanbase-oracle", rawText,
                    traditional.getNodes(), warning);
        } finally {
            control.cleanup();
        }
    }

    private String readPlan(DatabaseSession session, String explainSql, Control control) throws SQLException {
        StringBuilder result = new StringBuilder();
        boolean traditional = explainSql.startsWith("EXPLAIN EXTENDED ");
        try (Statement statement = session.jdbcConnection().createStatement()) {
            control.active(statement);
            try (ResultSet rows = statement.executeQuery(explainSql)) {
                while (rows.next()) {
                    control.checkCancelled();
                    String value = rows.getString(1);
                    if (value != null) result.append(value);
                    if (traditional) result.append('\n');
                }
            }
        }
        return result.toString();
    }

    /** Compatibility entry point for callers that supplied a traditional plan directly. */
    public ExecutionPlan parse(String sql, String raw) { return parseTraditional(sql, raw); }

    /** Parses the JSON plan returned by OceanBase FORMAT = JSON. */
    public ExecutionPlan parseJson(String sql, String raw) {
        if (raw == null) raw = "";
        List<ExecutionPlan.Node> nodes = new ArrayList<ExecutionPlan.Node>();
        String warning = "";
        try {
            JsonNode root = unwrapRoot(JSON.readTree(raw));
            if (root == null || !root.isObject()) throw new IllegalArgumentException("根节点不是对象");
            visitJson(root, "root", null, nodes, new HashSet<String>());
            if (nodes.isEmpty()) throw new IllegalArgumentException("没有有效算子节点");
        } catch (Exception failure) {
            nodes.clear();
            warning = "无法解析 OceanBase JSON 执行计划，请查看原始文本";
        }
        return new ExecutionPlan(sql, "oceanbase-oracle", raw, nodes, warning);
    }

    private JsonNode unwrapRoot(JsonNode root) {
        if (root == null || root.isNull()) return null;
        if (root.isArray()) {
            if (root.size() != 1) return null;
            return unwrapRoot(root.get(0));
        }
        if (!root.isObject()) return null;
        if (text(root, "OPERATOR") != null) return root;
        for (Iterator<Map.Entry<String, JsonNode>> fields = root.fields(); fields.hasNext();) {
            Map.Entry<String, JsonNode> field = fields.next();
            String key = canonical(field.getKey());
            if (("PLAN".equals(key) || "QUERY_PLAN".equals(key) || "PLAN_TREE".equals(key)
                    || "ROOT".equals(key)) && field.getValue().isContainerNode()) {
                JsonNode candidate = unwrapRoot(field.getValue());
                if (candidate != null) return candidate;
            }
        }
        if (root.size() == 1) return unwrapRoot(root.elements().next());
        return null;
    }

    private void visitJson(JsonNode node, String path, String parentId,
                           List<ExecutionPlan.Node> nodes, Set<String> ids) {
        if (node == null || node.isNull()) return;
        if (!node.isObject()) throw new IllegalArgumentException("算子节点不是对象");
        if (node.size() == 0) return; // OceanBase may emit an empty optional child.

        String operation = text(node, "OPERATOR");
        if (operation == null || operation.trim().isEmpty()) {
            throw new IllegalArgumentException("非空算子节点缺少 OPERATOR");
        }
        String id = text(node, "ID");
        if (id != null) id = id.trim();
        if (id == null || id.isEmpty()) id = path;
        if (!ids.add(id)) throw new IllegalArgumentException("重复的算子 ID");

        Map<String, String> details = new LinkedHashMap<String, String>();
        Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> field = fields.next();
            String key = field.getKey();
            String normalized = canonical(key);
            if (CHILD.matcher(key).matches() || JSON_CORE_FIELDS.contains(normalized)) continue;
            details.put(key, jsonValue(field.getValue()));
        }

        String condition = text(node, "FILTER");
        if (condition == null) condition = text(node, "FILTER_PREDICATES");
        nodes.add(new ExecutionPlan.Node(id, parentId, operation.trim(), text(node, "NAME"),
                firstText(node, "ACCESS", "ACCESS_TYPE"), firstText(node, "INDEX", "KEY"),
                text(node, "EST.ROWS"), text(node, "COST"), text(node, "EST.TIME(US)"),
                condition, details));

        List<Map.Entry<String, JsonNode>> children = new ArrayList<Map.Entry<String, JsonNode>>();
        fields = node.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> field = fields.next();
            Matcher child = CHILD.matcher(field.getKey());
            if (child.matches()) children.add(field);
        }
        Collections.sort(children, new Comparator<Map.Entry<String, JsonNode>>() {
            @Override public int compare(Map.Entry<String, JsonNode> left, Map.Entry<String, JsonNode> right) {
                Matcher aMatcher = CHILD.matcher(left.getKey());
                Matcher bMatcher = CHILD.matcher(right.getKey());
                aMatcher.matches(); bMatcher.matches();
                int a = Integer.parseInt(aMatcher.group(1));
                int b = Integer.parseInt(bMatcher.group(1));
                int order = Integer.compare(a, b);
                return order != 0 ? order : left.getKey().compareToIgnoreCase(right.getKey());
            }
        });
        for (Map.Entry<String, JsonNode> child : children) {
            JsonNode value = child.getValue();
            if (value == null || value.isNull()) continue;
            if (value.isArray()) {
                for (int index = 0; index < value.size(); index++) {
                    visitJson(value.get(index), path + "/" + child.getKey() + "[" + index + "]",
                            id, nodes, ids);
                }
            } else visitJson(value, path + "/" + child.getKey(), id, nodes, ids);
        }
    }

    private ExecutionPlan parseTraditional(String sql, String raw) {
        if (raw == null) raw = "";
        List<ExecutionPlan.Node> nodes = new ArrayList<ExecutionPlan.Node>();
        List<Integer> depths = new ArrayList<Integer>();
        List<String> parents = new ArrayList<String>();
        Map<String, Integer> headers = new HashMap<String, Integer>();
        boolean hierarchyReliable = true;
        String warning = "";
        try {
            for (String line : raw.split("\\r?\\n", -1)) {
                String trimmed = line.trim();
                if (!trimmed.startsWith("|")) continue;
                String[] cells = trimmed.split("\\|", -1);
                if (trimmed.contains("OPERATOR") && trimmed.contains("ID")) {
                    headers.clear();
                    for (int i = 1; i < cells.length - 1; i++) headers.put(canonical(cells[i]), i);
                    continue;
                }
                String id = cell(cells, headers, "ID");
                String operationCell = cell(cells, headers, "OPERATOR");
                if (headers.isEmpty() || !id.matches("\\d+") || operationCell.isEmpty()) continue;
                ParsedOperation operation = parseOperation(operationCell);
                if (operation.name.isEmpty()) throw new IllegalArgumentException("算子名称为空");
                if (!nodes.isEmpty() && operation.depth == 0) hierarchyReliable = false;
                while (!depths.isEmpty() && depths.get(depths.size() - 1) >= operation.depth) {
                    depths.remove(depths.size() - 1);
                    parents.remove(parents.size() - 1);
                }
                if (!nodes.isEmpty() && operation.depth > 0 && parents.isEmpty()) hierarchyReliable = false;
                String parent = hierarchyReliable && !parents.isEmpty()
                        ? parents.get(parents.size() - 1) : null;
                Map<String, String> details = new LinkedHashMap<String, String>();
                details.put("原始算子行", line);
                nodes.add(new ExecutionPlan.Node(id, parent, operation.name, cell(cells, headers, "NAME"),
                        firstCell(cells, headers, "ACCESS", "ACCESS_TYPE"),
                        firstCell(cells, headers, "INDEX", "KEY"), cell(cells, headers, "EST.ROWS"),
                        cell(cells, headers, "COST"), cell(cells, headers, "EST.TIME(US)"), null, details));
                depths.add(operation.depth);
                parents.add(id);
            }
            if (nodes.isEmpty()) throw new IllegalArgumentException("没有有效算子行");
            if (!hierarchyReliable) {
                List<ExecutionPlan.Node> flat = new ArrayList<ExecutionPlan.Node>();
                for (ExecutionPlan.Node node : nodes) {
                    flat.add(new ExecutionPlan.Node(node.getId(), null, node.getOperation(), node.getObject(),
                            node.getAccess(), node.getIndex(), node.getEstimatedRows(), node.getCost(),
                            node.getEstimatedTimeUs(), node.getCondition(), node.getDetails()));
                }
                nodes = flat;
                warning = "无法可靠识别传统计划的层级，已显示为平面表格";
            }
        } catch (RuntimeException failure) {
            nodes.clear();
            warning = "无法完整解析此版本的计划格式，请查看原始文本";
        }

        Map<String, StringBuilder> sections = traditionalDetails(raw);
        if (!nodes.isEmpty() && !sections.isEmpty()) {
            List<ExecutionPlan.Node> enriched = new ArrayList<ExecutionPlan.Node>();
            for (ExecutionPlan.Node node : nodes) {
                Map<String, String> details = new LinkedHashMap<String, String>(node.getDetails());
                String condition = node.getCondition();
                StringBuilder section = sections.get(node.getId());
                if (section != null) {
                    String value = section.toString().trim();
                    details.put("算子附加信息", value);
                    if (condition == null) condition = extractFilter(value);
                }
                enriched.add(new ExecutionPlan.Node(node.getId(), node.getParentId(), node.getOperation(),
                        node.getObject(), node.getAccess(), node.getIndex(), node.getEstimatedRows(), node.getCost(),
                        node.getEstimatedTimeUs(), condition, details));
            }
            nodes = enriched;
        }
        return new ExecutionPlan(sql, "oceanbase-oracle", raw, nodes, warning);
    }

    private Map<String, StringBuilder> traditionalDetails(String raw) {
        Map<String, StringBuilder> sections = new LinkedHashMap<String, StringBuilder>();
        boolean outputSection = false;
        String currentId = null;
        for (String line : raw.split("\\r?\\n", -1)) {
            String trimmed = line.trim();
            if (trimmed.equalsIgnoreCase("Outputs & filters:")) {
                outputSection = true;
                currentId = null;
                continue;
            }
            if (!outputSection) continue;
            if (trimmed.equalsIgnoreCase("Used Hint:") || trimmed.equalsIgnoreCase("Outline Data:")
                    || trimmed.equalsIgnoreCase("Query Plan:")) {
                outputSection = false;
                currentId = null;
                continue;
            }
            Matcher heading = TEXT_DETAIL.matcher(line);
            if (heading.matches()) {
                currentId = heading.group(1);
                sections.put(currentId, new StringBuilder(heading.group(2)));
            } else if (currentId != null && !trimmed.isEmpty() && !trimmed.matches("-+")) {
                sections.get(currentId).append('\n').append(line);
            }
        }
        return sections;
    }

    private static String extractFilter(String value) {
        int filter = value.indexOf("filter(");
        if (filter < 0) return null;
        int depth = 1;
        int end = filter + "filter(".length();
        for (; end < value.length() && depth > 0; end++) {
            if (value.charAt(end) == '(') depth++;
            else if (value.charAt(end) == ')') depth--;
        }
        return depth == 0 ? value.substring(filter + "filter(".length(), end - 1) : null;
    }

    private static ParsedOperation parseOperation(String raw) {
        int branch = -1;
        for (int i = 0; i < raw.length(); i++) {
            char character = raw.charAt(i);
            if (character == '└' || character == '├' || character == '┌' || character == '┬') {
                branch = i;
                break;
            }
        }
        if (branch >= 0) {
            String value = raw.substring(branch).replaceFirst("^[└├┌┬][─-]*", "").trim();
            return new ParsedOperation(branch + 1, value);
        }
        int leading = 0;
        while (leading < raw.length() && Character.isWhitespace(raw.charAt(leading))) leading++;
        return new ParsedOperation(leading, raw.trim());
    }

    private static String firstCell(String[] cells, Map<String, Integer> headers, String first, String second) {
        String value = cell(cells, headers, first);
        return value.isEmpty() ? cell(cells, headers, second) : value;
    }

    private static String cell(String[] cells, Map<String, Integer> headers, String name) {
        Integer index = headers.get(canonical(name));
        if (index == null || index >= cells.length) return "";
        // Leading whitespace in OPERATOR is meaningful for the traditional tree.
        return "OPERATOR".equals(canonical(name)) ? cells[index] : cells[index].trim();
    }

    private static String firstText(JsonNode node, String first, String second) {
        String value = text(node, first);
        return value == null || value.trim().isEmpty() ? text(node, second) : value;
    }

    private static String text(JsonNode node, String name) {
        if (node == null || !node.isObject()) return null;
        String target = canonical(name);
        Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> field = fields.next();
            if (target.equals(canonical(field.getKey()))) return scalar(field.getValue());
        }
        return null;
    }

    private static String scalar(JsonNode value) {
        if (value == null || value.isNull() || value.isContainerNode()) return null;
        return value.isTextual() ? value.textValue() : value.toString();
    }

    private static String jsonValue(JsonNode value) {
        if (value == null || value.isNull()) return null;
        return value.isTextual() ? value.textValue() : value.toString();
    }

    private static String canonical(String value) {
        return value == null ? "" : value.trim().toUpperCase(Locale.ROOT).replaceAll("\\s+", "");
    }

    private static final class ParsedOperation {
        final int depth;
        final String name;
        ParsedOperation(int depth, String name) { this.depth = depth; this.name = name; }
    }
}
