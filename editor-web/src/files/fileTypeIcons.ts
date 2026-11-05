import { createIcon, type IconNode } from "../icons/createIcon";
import { FileIcon } from "../icons";

const path = (d: string): IconNode => ["path", { d }];
const rect = (x: number, y: number, width: number, height: number, rx = 2): IconNode =>
  ["rect", { x, y, width, height, rx }];

// Standalone type symbols: no shared document frame or decorative badges.
// Geometry follows the existing 24px / 2px rounded-stroke icon system.
const definitions = [
  ["sql", "SqlScript", [
    ["ellipse", { cx: 12, cy: 5, rx: 8, ry: 3 }] as IconNode,
    path("M4 5v13c0 1.7 3.6 3 8 3s8-1.3 8-3V5M4 11.5c0 1.7 3.6 3 8 3s8-1.3 8-3"),
  ], "#b83280", "#ed75b7"],
  ["pck", "PackageFile", [
    path("m12 3 9 5v9l-9 5-9-5V8Zm-9 5 9 5 9-5M12 13v9M7.5 5.5l9 5V15"),
  ], "#8860bf", "#bb9ae7"],
  ["pks", "PackageSpec", [path("M8 3H4v18h4M16 3h4v18h-4")], "#7656af", "#b49ae0"],
  ["pkb", "PackageBody", [
    path("m12 8 7 4-7 4-7-4Zm-7 4v6l7 4 7-4v-6M12 16v6M5 12l-3-5 7-4 3 5 3-5 7 4-3 5"),
  ], "#92529d", "#d492dd"],
  ["prc", "ProcedureFile", [path("M3 12h12M10 6l6 6-6 6M21 5v14")], "#287e88", "#6fc6d0"],
  ["fnc", "FunctionFile", [path("M7 3c-4 4-4 14 0 18M17 3c4 4 4 14 0 18")], "#317c59", "#7acb9f"],
  ["trg", "TriggerFile", [path("m13 2-10 12h8l-1 8L21 9h-8Z")], "#b17617", "#e7bc69"],
  ["typ", "TypeSpecFile", [path("m12 3 9 9-9 9-9-9Z")], "#ac6337", "#e7a77e"],
  ["tpb", "TypeBodyFile", [rect(3, 3, 11, 11), path("M14 10h7v11H10v-7")], "#a36a32", "#d9ae72"],
  ["txt", "TextFile", [path("M4 6h16M4 12h11M4 18h14")], "#647184", "#b0bccd"],
  ["json", "JsonFile", [
    path("M9 3H7a2 2 0 0 0-2 2v4c0 2-1 3-3 3 2 0 3 1 3 3v4a2 2 0 0 0 2 2h2M15 3h2a2 2 0 0 1 2 2v4c0 2 1 3 3 3-2 0-3 1-3 3v4a2 2 0 0 1-2 2h-2"),
  ], "#9c7b1e", "#d5bf72"],
  ["xml", "XmlFile", [path("m7 6-5 6 5 6M17 6l5 6-5 6M14 4l-4 16")], "#bd6241", "#efa186"],
  ["csv", "CsvFile", [rect(3, 4, 18, 16), path("M3 9h18M3 14h18M9 9v11")], "#368349", "#8acb91"],
] as const;

export const FILE_TYPE_ICONS = Object.fromEntries(definitions.map(([extension, name, geometry, light, dark]) => [`.${extension}`,
  { icon: createIcon(`${name}Icon`, geometry), light, dark }]));

export function fileTypeVisual(name: string) {
  return FILE_TYPE_ICONS[name.slice(name.lastIndexOf(".")).toLowerCase()] ?? { icon: FileIcon, light: "var(--db-muted)", dark: "var(--db-muted)" };
}
