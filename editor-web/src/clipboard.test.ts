import { afterEach, describe, expect, it, vi } from "vitest";
import { readClipboardContent, writeGridClipboard } from "./clipboard";
afterEach(() => vi.unstubAllGlobals());
describe("grid clipboard capability fallback", () => {
  it("writes plain text alongside structured HTML", async () => {
    const write = vi.fn().mockResolvedValue(undefined);
    vi.stubGlobal("navigator", { clipboard: { write } });
    vi.stubGlobal("ClipboardItem", class { constructor(public values: Record<string, Blob>) {} });
    expect(await writeGridClipboard("NULL", "<table>typed</table>")).toBe(true);
    expect(Object.keys(write.mock.calls[0][0][0].values)).toEqual(["text/plain", "text/html"]);
  });
  it("falls back to plain text when rich writes are unsupported", async () => {
    const writeText = vi.fn().mockResolvedValue(undefined);
    vi.stubGlobal("navigator", { clipboard: { write: vi.fn().mockRejectedValue(new Error("unsupported")), writeText } });
    expect(await writeGridClipboard("NULL", "<table>typed</table>")).toBe(false);
    expect(writeText).toHaveBeenCalledWith("NULL");
  });
  it("propagates clipboard read refusal instead of using stale data", async () => {
    vi.stubGlobal("navigator", { clipboard: { read: vi.fn().mockRejectedValue(new Error("denied")) } });
    await expect(readClipboardContent()).rejects.toThrow("denied");
  });
});
