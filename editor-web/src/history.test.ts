import { describe, expect, it } from "vitest";
import { historyDateRange, historyOptions } from "./history";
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
});
