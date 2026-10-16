export function toInClause(text: string): string | undefined {
  const values = text.split(/\r\n|\r|\n/).map((line) => line.trim()).filter(Boolean);
  if (!values.length) return undefined;
  return `IN (${values.map((value) => `'${value.replace(/'/g, "''")}'`).join(", ")})`;
}
