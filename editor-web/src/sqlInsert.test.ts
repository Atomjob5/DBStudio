import { describe, expect, it } from "vitest";
import { insertDraftEdits, insertKeywordAt, parseInsertAt, validateInsertExpression } from "./sqlInsert";

describe("INSERT value ranges", () => {
  it("locates one statement, preserves reordered fields, literals, nested commas and trailing SQL", () => {
    const sql = "SELECT 1;\nINSERT IGNORE INTO `sales`.`users` (`name`, id, status)\nVALUES (/* keep */ '张,三' /* trailing */, 1, COALESCE(NULL, fn(2, 3))),\n('O''Brien', 2, DEFAULT) ON DUPLICATE KEY UPDATE status=VALUES(status); SELECT 2;";
    const parsed = parseInsertAt(sql, sql.indexOf("INSERT"), "mysql")!;
    expect(parsed.error).toBe("");
    expect(parsed.reference).toMatchObject({ catalog: "sales", objectName: "users" });
    expect(parsed.columns?.map(column => column.name)).toEqual(["name", "id", "status"]);
    expect(parsed.rows.map(row => row.map(value => value.text))).toEqual([
      ["'张,三'", "1", "COALESCE(NULL, fn(2, 3))"], ["'O''Brien'", "2", "DEFAULT"]
    ]);
    const edits = insertDraftEdits(parsed, { "0:0": "'李四'", "1:2": "NULL" });
    let changed = sql;
    for (const edit of edits.sort((a, b) => b.start - a.start)) changed = changed.slice(0, edit.start) + edit.text + changed.slice(edit.end);
    expect(changed).toContain("/* keep */ '李四' /* trailing */");
    expect(changed).toContain("('O''Brien', 2, NULL) ON DUPLICATE KEY UPDATE status=VALUES(status); SELECT 2;");
    expect(insertKeywordAt(parsed, sql.indexOf("INSERT"))).toBeDefined();
    expect(insertKeywordAt(parsed, sql.indexOf("INTO"))).toBeDefined();
    expect(insertKeywordAt(parsed, sql.indexOf("users"))).toBeUndefined();
    expect(parseInsertAt(sql, 0, "mysql")).toBeNull();
  });
  it("supports Oracle quoted identifiers, q-quotes and returning", () => {
    const parsed = parseInsertAt('insert into "App"."Users" ("Name", ID) values (q\'[a,b;()]\', 42) returning ID into :id', 2, "oracle")!;
    expect(parsed.error).toBe("");
    expect(parsed.reference).toMatchObject({ schema: "App", objectName: "Users" });
    expect(parsed.rows[0].map(value => value.text)).toEqual(["q'[a,b;()]'", "42"]);
  });
  it("supports implicit lists and string-only values, comments and backslash escapes", () => {
    const parsed = parseInsertAt("INSERT INTO users VALUES ('a\\'b', 'x'), ('', 'y')", 0, "mysql")!;
    expect(parsed.columns).toBeUndefined();
    expect(parsed.error).toBe("");
    expect(parsed.rows).toHaveLength(2);
    expect(parsed.rows[1][0].text).toBe("''");
  });
  it("does not interpret quoted punctuation identifiers as separators", () => {
    const parsed = parseInsertAt('INSERT INTO t ("(", ",") VALUES (fn(")"), "a")', 0, "oracle")!;
    expect(parsed.error).toBe("");
    expect(parsed.columns?.map(column => column.name)).toEqual(["(", ","]);
    expect(parsed.rows[0].map(value => value.text)).toEqual(['fn(")")', '"a"']);
    expect(parseInsertAt('INSERT INTO t(id,"ID") VALUES(1,2)', 0, "oracle")?.error).toContain("重复");
    expect(parseInsertAt('INSERT INTO t(id,`ID`) VALUES(1,2)', 0, "mysql")?.error).toContain("重复");
  });
  it("supports SQLite conflict clauses, bracket identifiers, ON CONFLICT, and RETURNING", () => {
    const sql = "INSERT OR IGNORE INTO [main].[users] ([id], `name`) VALUES (1, 'a\\b') ON CONFLICT(id) DO NOTHING RETURNING id";
    const parsed = parseInsertAt(sql, 2, "sqlite")!;
    expect(parsed.error).toBe("");
    expect(parsed.reference).toMatchObject({ catalog: "main", objectName: "users" });
    expect(parsed.columns?.map(column => column.name)).toEqual(["id", "name"]);
    expect(parsed.rows[0].map(value => value.text)).toEqual(["1", "'a\\b'"]);
    expect(parseInsertAt("INSERT INTO t(id, [ID]) VALUES (1, 2)", 0, "sqlite")?.error).toContain("重复");
  });
  it.each([
    "INSERT INTO t(a,b) VALUES (1)", "INSERT INTO t(a) VALUES (1),(2,3)",
    "INSERT INTO t(a) VALUES (1,)", "INSERT INTO t(a) VALUES ('unfinished)",
    "INSERT INTO t(a) SELECT 1", "INSERT INTO t SET a=1", "INSERT ALL INTO t VALUES (1) SELECT 1 FROM dual",
    "INSERT INTO t(a,a) VALUES(1,2)", "INSERT INTO t VALUES ()", "INSERT INTO t VALUES (1),",
    "INSERT INTO t VALUES (1) garbage"
  ])("rejects unsupported or incomplete SQL: %s", sql => {
    expect(parseInsertAt(sql, 0, "mysql")?.error).not.toBe("");
  });
  it("does not open on keywords inside comments or quoted identifiers", () => {
    const sql = "/* INSERT INTO x */ INSERT INTO t (`into`) VALUES ('INSERT INTO')";
    const parsed = parseInsertAt(sql, 0, "mysql")!;
    expect(insertKeywordAt(parsed, sql.indexOf("INSERT"))).toBeUndefined();
    expect(insertKeywordAt(parsed, sql.indexOf("`into`") + 1)).toBeUndefined();
    expect(parseInsertAt("SELECT 'INSERT INTO t VALUES(1)'", 12, "mysql")).toBeNull();
  });
});

describe("SQL expression validation", () => {
  it.each(["'张三'", "''", "NULL", "DEFAULT", "NOW()", "COALESCE(fn(1,2),3)", "(SELECT x FROM t LIMIT 1)", "'a;--,b'", "1 /* comment */"])("accepts %s", value => {
    expect(validateInsertExpression(value, "mysql")).toBe("");
  });
  it.each(["", " ", "/* comment */", "1,2", "'unfinished", "fn(", "1;", "1; SELECT 2", "1) ON DUPLICATE KEY UPDATE v=(1", "1 -- swallow closing bracket"])("rejects %s", value => {
    expect(validateInsertExpression(value, "mysql")).not.toBe("");
  });
});
