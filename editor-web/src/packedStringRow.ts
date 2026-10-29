const PACKED_ROW = Symbol("packed-result-row");
interface PackedCells { text: string; ends: Int32Array }
type RowTarget = Array<string | null> & { [PACKED_ROW]: PackedCells };
const LATIN1 = /^[\x00-\xff]*$/;

function indexProperty(property: PropertyKey): number | undefined {
  if (typeof property !== "string" || !/^(?:0|[1-9]\d*)$/.test(property)) return undefined;
  const value = Number(property);
  return Number.isSafeInteger(value) ? value : undefined;
}

function readCell(state: PackedCells, index: number): string | null | undefined {
  if (index >= state.ends.length) return undefined;
  const end = state.ends[index];
  if (end < 0) return null;
  const previous = index === 0 ? 0 : state.ends[index - 1];
  return state.text.slice(previous < 0 ? ~previous : previous, end);
}

// A shared handler avoids allocating closures for every retained row.
const handler: ProxyHandler<RowTarget> = {
  get(target, property, receiver) {
    const state = target[PACKED_ROW];
    if (property === "length") return state.ends.length;
    if (property === "toJSON") return () => Array.from(receiver as Array<string | null>);
    const index = indexProperty(property);
    return index === undefined ? Reflect.get(target, property, receiver) : readCell(state, index);
  },
  has(target, property) {
    const index = indexProperty(property);
    return index === undefined ? Reflect.has(target, property) : index < target[PACKED_ROW].ends.length;
  },
  ownKeys(target) {
    return [...Reflect.ownKeys(target), ...Array.from({ length: target[PACKED_ROW].ends.length }, (_, i) => String(i))];
  },
  getOwnPropertyDescriptor(target, property) {
    const index = indexProperty(property);
    return index === undefined ? Reflect.getOwnPropertyDescriptor(target, property)
      : index < target[PACKED_ROW].ends.length
        ? { value: readCell(target[PACKED_ROW], index), enumerable: true, configurable: true, writable: false }
        : undefined;
  },
  set: () => false,
  defineProperty: () => false,
  deleteProperty: () => false
};

export function isPackedStringRow(value: Array<unknown>): boolean {
  return Boolean((value as RowTarget)[PACKED_ROW]);
}

/** Retains cell text without a separate long-lived String for every cell. */
export function compactStringRow(values: Array<unknown>): Array<string | null> | undefined {
  if (isPackedStringRow(values)) return values as Array<string | null>;
  if (values.length < 8) return undefined;
  let characters = 0;
  let originalBytes = 24 + 4 * values.length;
  let allLatin1 = true;
  for (const value of values) {
    if (value === null || value === "") continue;
    if (typeof value !== "string" || value.length > 4096) return undefined;
    const latin1 = LATIN1.test(value);
    allLatin1 &&= latin1;
    characters += value.length;
    if (characters > 1048576) return undefined;
    originalBytes += 24 + value.length * (latin1 ? 1 : 2);
  }
  const packedBytes = 224 + 4 * values.length + characters * (allLatin1 ? 1 : 2);
  if (characters < 256 || originalBytes - packedBytes < 128) return undefined;
  const cells = values as Array<string | null>;
  const ends = new Int32Array(cells.length);
  let position = 0;
  for (let index = 0; index < cells.length; index++) {
    const value = cells[index];
    if (value === null) ends[index] = ~position;
    else { position += value.length; ends[index] = position; }
  }
  const target = [] as unknown as RowTarget;
  Object.defineProperty(target, PACKED_ROW, { value: Object.freeze({ text: cells.join(""), ends }) });
  return new Proxy(target, handler);
}
