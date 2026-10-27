// Structure and INSERT windows share a stack, so either can be brought to the front.
let zIndex = 3000;
export function nextFloatingWindowZIndex(): number { return ++zIndex; }
