import type { ViewRow } from "./resultGrid";

/** Lazily indexes a display order. Appending does not revisit its existing prefix. */
export class ResultViewIndex {
  private positions?: Map<number, number>;

  constructor(private rows: ViewRow[], private identityOrder = false) {}

  update(rows: ViewRow[], appendOnly: boolean, identityOrder = false): void {
    const previousLength = this.rows.length;
    this.rows = rows;
    if (identityOrder || identityOrder !== this.identityOrder) this.positions = undefined;
    this.identityOrder = identityOrder;
    if (identityOrder) return;
    if (!appendOnly || rows.length < previousLength) {
      this.positions = undefined;
    } else if (this.positions) {
      this.appendPositions(previousLength);
    }
  }

  position(sourceIndex: number): number | undefined {
    if (this.identityOrder) return Number.isInteger(sourceIndex) && sourceIndex >= 0 && sourceIndex < this.rows.length
      ? sourceIndex : undefined;
    if (!this.positions) {
      this.positions = new Map();
      this.appendPositions(0);
    }
    return this.positions.get(sourceIndex);
  }

  private appendPositions(start: number): void {
    for (let index = start; index < this.rows.length; index++) {
      this.positions!.set(this.rows[index].sourceIndex, index);
    }
  }
}
