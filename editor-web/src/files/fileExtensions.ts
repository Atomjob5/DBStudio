export const FILE_EXTENSION_OPTIONS = [
  { value: ".sql", label: "SQL 脚本 (.sql)" },
  { value: ".pck", label: "PL/SQL 包 (.pck)" },
  { value: ".pks", label: "PL/SQL 包规范 (.pks)" },
  { value: ".pkb", label: "PL/SQL 包体 (.pkb)" },
  { value: ".prc", label: "存储过程 (.prc)" },
  { value: ".fnc", label: "函数 (.fnc)" },
  { value: ".trg", label: "触发器 (.trg)" },
  { value: ".typ", label: "类型规范 (.typ)" },
  { value: ".tpb", label: "类型体 (.tpb)" },
  { value: ".txt", label: "文本 (.txt)" },
  { value: ".json", label: "JSON (.json)" },
  { value: ".xml", label: "XML (.xml)" },
  { value: ".csv", label: "CSV (.csv)" },
];
export function normalizeExtensions(values: string[]): string[] {
  const result = new Set<string>();
  for (const part of values.flatMap(value => value.split(/[,;，；\s]+/))) {
    const value = part.trim().toLowerCase().replace(/^\*?\.?/, "");
    if (!value || value === "*") continue;
    if (!/^[\p{L}\p{N}_-]+(?:\.[\p{L}\p{N}_-]+)*$/u.test(value)) throw new Error("后缀格式无效，请选择预置类型或输入 sql、.sql、*.sql");
    result.add(`.${value}`);
  }
  return [...result];
}
