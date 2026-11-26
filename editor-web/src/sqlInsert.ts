import { completionDialect } from "./completion/sqlDialect";
import { lexStatementAt, scanSqlStructure, sqlContentRange, type SqlStatementRange, type SqlToken } from "./completion/sqlLexer";
import type { SqlObjectReference } from "./types";

const symbol = (token: SqlToken | undefined, value: string, depth?: number) =>
  token?.kind === "symbol" && token.value === value && (depth === undefined || token.depth === depth);

export interface InsertValue extends SqlStatementRange { text: string }
export interface InsertStatement {
  range: SqlStatementRange;
  keywords: SqlStatementRange[];
  reference?: SqlObjectReference;
  columns?: { name: string; quoted: boolean }[];
  rows: InsertValue[][];
  error: string;
}
export interface InsertSnapshot {
  modelKey: string;
  versionId: number;
  sql: string;
  offset: number;
  statement: InsertStatement;
}
export interface InsertValueEdit extends SqlStatementRange { text: string }

/** Ranges always refer to the original document, never to a reformatted SQL copy. */
export function parseInsertAt(sql: string, offset: number, providerId: string,
                              defaults: { catalog?: string; schema?: string } = {}): InsertStatement | null {
  const dialect = completionDialect(providerId);
  const lexed = lexStatementAt(sql, offset, dialect), tokens = lexed.tokens;
  if (tokens[0]?.lower !== "insert" || tokens[0].quoted) return null;
  const result: InsertStatement = { range: { start: lexed.start, end: lexed.end },
    keywords: [{ start: tokens[0].start, end: tokens[0].end }], rows: [], error: "" };
  const fail = (message: string) => { result.error = message; return result; };
  let index = 1;
  if (dialect.id === "mysql") {
    while (tokens[index] && !tokens[index].quoted
      && ["low_priority", "delayed", "high_priority", "ignore"].includes(tokens[index].lower)) index++;
  } else if (dialect.id === "sqlite" && tokens[index] && !tokens[index].quoted && tokens[index].lower === "or"
    && tokens[index + 1] && !tokens[index + 1].quoted
    && ["abort", "fail", "ignore", "replace", "rollback"].includes(tokens[index + 1].lower)) {
    index += 2;
  }
  if (tokens[index]?.lower !== "into" || tokens[index].quoted) return fail("仅支持单表 INSERT INTO … VALUES 语句");
  result.keywords.push({ start: tokens[index].start, end: tokens[index].end });
  index++;
  const parts: SqlToken[] = [];
  if (tokens[index]?.kind !== "word") return fail("INSERT 缺少目标表");
  parts.push(tokens[index++]);
  while (symbol(tokens[index], ".") && tokens[index + 1]?.kind === "word" && parts.length < 3) {
    index++; parts.push(tokens[index++]);
  }
  const names = parts.map(part => part.value);
  const catalogScoped = dialect.id === "mysql" || dialect.id === "sqlite";
  result.reference = { objectName: names.at(-1)!, viaAlias: false,
    catalog: catalogScoped ? names.at(-2) ?? defaults.catalog : names.length > 2 ? names[0] : defaults.catalog,
    schema: catalogScoped ? defaults.schema : names.at(-2) ?? defaults.schema,
    quoted: parts.some(part => part.quoted), range: { start: parts[0].start, end: parts.at(-1)!.end } };
  const fragment = sql.slice(lexed.start, lexed.end);
  if (scanSqlStructure(fragment, dialect).issues.length) return fail("SQL 结构不完整，请检查引号、注释及括号");
  if (symbol(tokens[index], "(")) {
    index++;
    result.columns = [];
    while (index < tokens.length) {
      const column = tokens[index++];
      if (column?.kind !== "word" || column.depth !== 1) return fail("字段列表格式不正确");
      result.columns.push({ name: column.value, quoted: column.quoted });
      if (symbol(tokens[index], ")", 0)) { index++; break; }
      if (!symbol(tokens[index], ",", 1)) return fail("字段列表格式不正确");
      index++;
    }
    const identities = result.columns.map(column => catalogScoped ? column.name.toLocaleLowerCase()
      : column.quoted ? column.name : column.name.toLocaleUpperCase());
    if (new Set(identities).size !== identities.length) return fail("字段列表包含重复字段");
  }
  if (tokens[index]?.lower !== "values" || tokens[index].quoted) return fail("仅支持 VALUES 数据，暂不支持 INSERT SELECT 或 INSERT SET");
  index++;
  while (index < tokens.length) {
    if (!symbol(tokens[index], "(", 0)) return fail("VALUES 缺少完整的数据行");
    let start = tokens[index++].end;
    const row: InsertValue[] = [];
    let closed = false;
    while (index < tokens.length) {
      const token = tokens[index++];
      if (symbol(token, ",", 1) || symbol(token, ")", 0)) {
        const range = sqlContentRange(sql, start, token.start, dialect);
        if (range.start === range.end) return fail("VALUES 包含空表达式，请使用 NULL、DEFAULT 或 ''");
        row.push({ ...range, text: sql.slice(range.start, range.end) });
        start = token.end;
        if (token.value === ")") { closed = true; break; }
      }
    }
    if (!closed) return fail("VALUES 数据行未闭合");
    result.rows.push(row);
    if (row.length !== (result.columns?.length ?? result.rows[0].length)) return fail("字段数量与 VALUES 值数量不匹配");
    if (!symbol(tokens[index], ",")) break;
    index++;
    if (!tokens[index]) return fail("VALUES 缺少完整的数据行");
  }
  if (!result.rows.length) return fail("VALUES 缺少数据行");
  const tail = tokens[index];
  if (tail && !(dialect.id === "mysql" && tail.lower === "on" && tokens[index + 1]?.lower === "duplicate"
    && tokens[index + 2]?.lower === "key" && tokens[index + 3]?.lower === "update")
    && !(dialect.id === "sqlite" && ((tail.lower === "on" && tokens[index + 1]?.lower === "conflict")
      || tail.lower === "returning"))
    && !(dialect.id === "oracle" && tail.lower === "returning")) return fail("暂不支持此 INSERT 语句尾部语法");
  return result;
}

export function insertKeywordAt(statement: InsertStatement | null, offset: number): SqlStatementRange | undefined {
  return statement?.keywords.find(range => offset >= range.start && offset < range.end);
}

export function validateInsertExpression(text: string, providerId: string): string {
  const dialect = completionDialect(providerId);
  if (!text.trim() || sqlContentRange(text, 0, text.length, dialect).start === text.length) return "值不能为空，请使用 NULL、DEFAULT 或 ''";
  if (scanSqlStructure(text, dialect).issues.length) return "表达式包含未闭合的引号、注释或括号";
  // Wrapping catches line comments that would swallow the row delimiter as well.
  const wrapped = `INSERT INTO t (v) VALUES (${text})`;
  const parsed = parseInsertAt(wrapped, 0, providerId);
  if (!parsed || parsed.error || parsed.rows.length !== 1 || parsed.rows[0].length !== 1) return "请输入单个完整的 SQL 值表达式，不能包含顶层逗号或分号";
  const content = sqlContentRange(text, 0, text.length, dialect);
  const prefixLength = "INSERT INTO t (v) VALUES (".length;
  if (parsed.rows[0][0].start !== prefixLength + content.start || parsed.rows[0][0].end !== prefixLength + content.end) {
    return "表达式不能越过当前值的边界";
  }
  if (lexStatementAt(text, 0, dialect).tokens.some(token => token.value === ";")) return "表达式不能包含语句分隔符";
  // A semicolon can end the first lexed statement, so inspect the whole structure too.
  const structure = scanSqlStructure(text, dialect);
  if (structure.statements.length !== 1 || structure.statements[0].end < text.trimEnd().length) return "表达式不能包含语句分隔符";
  return "";
}

export function insertDraftEdits(statement: InsertStatement, drafts: Record<string, string>): InsertValueEdit[] {
  return Object.entries(drafts).flatMap(([key, text]) => {
    const [row, column] = key.split(":").map(Number);
    const value = statement.rows[row]?.[column];
    return value && value.text !== text ? [{ start: value.start, end: value.end, text }] : [];
  });
}
