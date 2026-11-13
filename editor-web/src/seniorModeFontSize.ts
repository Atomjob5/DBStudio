export const DEFAULT_SENIOR_MODE_FONT_SIZE = 30;
export const MIN_SENIOR_MODE_FONT_SIZE = 20;
export const MAX_SENIOR_MODE_FONT_SIZE = 36;
export const SENIOR_MODE_FONT_SIZE_STEP = 2;

export function normalizeSeniorModeFontSize(value: unknown): number {
  const size = typeof value === "number" ? value
    : typeof value === "string" && /^\d+$/.test(value) ? Number(value) : NaN;
  return Number.isInteger(size) && size >= MIN_SENIOR_MODE_FONT_SIZE && size <= MAX_SENIOR_MODE_FONT_SIZE
    && size % SENIOR_MODE_FONT_SIZE_STEP === 0 ? size : DEFAULT_SENIOR_MODE_FONT_SIZE;
}
