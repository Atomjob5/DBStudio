import { describe, expect, it } from "vitest";
import { pastePopoverPosition } from "./pastePopoverPosition";

describe("paste popover viewport placement", () => {
  const viewport = { left: 0, top: 0, width: 1440, height: 900 };
  it("opens below the anchor when there is enough space", () => {
    expect(pastePopoverPosition({ left: 100, right: 250, top: 50, bottom: 80 },
      { width: 680, height: 400 }, viewport)).toEqual({ x: 100, y: 86 });
  });
  it("flips above a bottom-right anchor using the measured size", () => {
    expect(pastePopoverPosition({ left: 1300, right: 1400, top: 800, bottom: 830 },
      { width: 680, height: 549 }, viewport)).toEqual({ x: 748, y: 245 });
  });
  it("shifts a growing preview inside the viewport when neither side fits", () => {
    const anchor = { left: 100, right: 200, top: 400, bottom: 430 };
    const viewport = { left: 0, top: 0, width: 546, height: 664 };
    expect(pastePopoverPosition(anchor, { width: 522, height: 180 }, viewport).y).toBe(436);
    expect(pastePopoverPosition(anchor, { width: 522, height: 549 }, viewport))
      .toEqual({ x: 12, y: 103 });
  });
  it("respects a visual viewport offset and its safe edges", () => {
    expect(pastePopoverPosition({ left: 0, right: 100, top: 0, bottom: 40 },
      { width: 376, height: 576 }, { left: 50, top: 100, width: 400, height: 600 }))
      .toEqual({ x: 62, y: 112 });
  });
});
