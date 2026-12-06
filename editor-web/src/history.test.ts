import { describe, expect, it } from "vitest";
import { highlightHistorySegments, historyDateRange, historyOptions, parseHistoryKeywords } from "./history";
describe("history date and context filters", () => {
  it("converts Beijing dates to an exact UTC half-open interval", () => {
    expect(historyDateRange(["2026-10-14", "2026-10-14"])).toEqual({ from: "2026-10-13T16:00:00.000Z", to: "2026-10-14T16:00:00.000Z" });
    expect(historyDateRange(["2026-12-31", "2027-01-01"])).toEqual({ from: "2026-12-30T16:00:00.000Z", to: "2027-01-01T16:00:00.000Z" });
    expect(historyDateRange(null)).toEqual({});
  });
  it("merges renamed IDs while retaining unknown and removed connections", () => {
    expect(historyOptions([{ profileId: "removed", profileName: "新名称" }, { profileId: "removed", profileName: "旧名称" },
      { profileId: null, profileName: null }], "profile")).toEqual([{ id: "removed", name: "新名称" }, { id: "__unknown__", name: "未知" }]);
  });
  it("parses whitespace-separated multi-terms and quoted exact phrases", () => {
    expect(parseHistoryKeywords("  sel   data  SEL ")).toEqual(["sel", "data"]);
    expect(parseHistoryKeywords('"select 0"   orders')).toEqual(["select 0", "orders"]);
    expect(parseHistoryKeywords('"unclosed term')).toEqual(["unclosed", "term"]);
    expect(parseHistoryKeywords("a b c d e f g h i j")).toHaveLength(8);
  });
  it("highlights all matched keyword segments case-insensitively", () => {
    expect(highlightHistorySegments("SELECT * FROM user_data", ["sel", "data"])).toEqual([
      { text: "SEL", hit: true },
      { text: "ECT * FROM user_", hit: false },
      { text: "data", hit: true }
    ]);
  });
});
