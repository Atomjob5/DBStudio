export interface PasteAnchorRect { left: number; top: number; right: number; bottom: number }
export interface PasteViewport { left: number; top: number; width: number; height: number }
export const PASTE_VIEWPORT_MARGIN = 12;
const ANCHOR_GAP = 6;

export function pastePopoverPosition(anchor: PasteAnchorRect, size: { width: number; height: number },
                                     viewport: PasteViewport): { x: number; y: number } {
  const left = viewport.left + PASTE_VIEWPORT_MARGIN;
  const top = viewport.top + PASTE_VIEWPORT_MARGIN;
  const right = viewport.left + viewport.width - PASTE_VIEWPORT_MARGIN;
  const bottom = viewport.top + viewport.height - PASTE_VIEWPORT_MARGIN;
  const below = anchor.bottom + ANCHOR_GAP;
  const above = anchor.top - ANCHOR_GAP - size.height;
  const requestedY = below + size.height <= bottom ? below : above >= top ? above : below;
  return { x: Math.max(left, Math.min(anchor.left, right - size.width)),
    y: Math.max(top, Math.min(requestedY, bottom - size.height)) };
}
