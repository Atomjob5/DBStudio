import type { InsertSnapshot, InsertValueEdit } from "./sqlInsert";

export interface InsertEditorOpenRequest {
  snapshot: InsertSnapshot;
  editorId: string;
  providerId: string;
  connectionDisplay: string;
  x: number;
  y: number;
  read: () => InsertSnapshot | undefined;
  apply: (snapshot: InsertSnapshot, edits: InsertValueEdit[]) => InsertSnapshot | undefined;
  dispose: () => void;
}
