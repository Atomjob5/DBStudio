import { createIcon, type IconNode } from "./createIcon";

type NodeAttrs = Readonly<Record<string, string | number>>;

const path = (d: string, attrs?: NodeAttrs): IconNode => ["path", attrs ? { d, ...attrs } : { d }];
const rect = (x: number, y: number, width: number, height: number, rx = 2, attrs?: NodeAttrs): IconNode =>
  ["rect", attrs ? { x, y, width, height, rx, ...attrs } : { x, y, width, height, rx }];
const circle = (cx: number, cy: number, r: number, attrs?: NodeAttrs): IconNode =>
  ["circle", attrs ? { cx, cy, r, ...attrs } : { cx, cy, r }];
const ellipse = (cx: number, cy: number, rx: number, ry: number, attrs?: NodeAttrs): IconNode =>
  ["ellipse", attrs ? { cx, cy, rx, ry, ...attrs } : { cx, cy, rx, ry }];

// Apple SF Symbols hierarchical secondary tone: softens context geometry so the primary verb reads cleanly.
const SECONDARY: NodeAttrs = { opacity: 0.46 };

// Shared geometry is deliberately reused by related actions, rather than by old icon names.
const document: IconNode[] = [path("M14 3H6a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V9Z"), path("M14 3v6h6")];
const table: IconNode[] = [rect(3, 4, 18, 16), path("M3 9h18M9 9v11")];
const connection: IconNode[] = [path("M8 7H6a3 3 0 0 0-3 3v4a3 3 0 0 0 3 3h2M16 7h2a3 3 0 0 1 3 3v4a3 3 0 0 1-3 3h-2M8 12h8")];

export const NewQueryIcon = /* @__PURE__ */ createIcon("NewQueryIcon", [path("M12 3H6a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h9M8 8h4M8 12h3M17 12v8M13 16h8")]);
export const OpenSqlIcon = /* @__PURE__ */ createIcon("OpenSqlIcon", [
  path("M3 18.5V6a2 2 0 0 1 2-2h4l2 2.5h7a2 2 0 0 1 2 2V10", SECONDARY),
  path("M3 19l2.4-7.6A2 2 0 0 1 7.3 10h13.3a1.2 1.2 0 0 1 1.15 1.55l-2.1 7A2 2 0 0 1 17.75 20H4.5A1.5 1.5 0 0 1 3 19Z")
]);
export const SaveSqlIcon = /* @__PURE__ */ createIcon("SaveSqlIcon", [path("M4 3h13l4 4v12a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V4a1 1 0 0 1 1-1Z"), rect(7, 3, 9, 6, 1), rect(7, 14, 10, 7, 1), path("M13 5v2")]);
export const FormatSqlIcon = /* @__PURE__ */ createIcon("FormatSqlIcon", [
  path("M7.5 3.5v4M5.5 5.5h4M18.5 14.5v4M16.5 16.5h4", SECONDARY),
  path("M3.2 18.7 11.7 10.2a1.45 1.45 0 0 1 2.1 2.1L5.3 20.8a1.45 1.45 0 0 1-2.1-2.1ZM10 11.9l2.1 2.1"),
  path("M17.2 2.5C17.6 5.2 18.8 6.4 21.5 6.8 18.8 7.2 17.6 8.4 17.2 11.1 16.8 8.4 15.6 7.2 12.9 6.8 15.6 6.4 16.8 5.2 17.2 2.5Z")
]);
export const CompactSqlIcon = /* @__PURE__ */ createIcon("CompactSqlIcon", [
  path("M4 12h16"),
  path("M12 2.5V9M8.5 5.5 12 9l3.5-3.5M12 21.5V15M8.5 18.5 12 15l3.5 3.5")
]);
export const SqlUppercaseIcon = /* @__PURE__ */ createIcon("SqlUppercaseIcon", [
  path("M3 18 6.5 6 10 18M4.2 14h4.6M14 18l3.5-12L21 18M15.2 14h4.6")
]);
export const SqlLowercaseIcon = /* @__PURE__ */ createIcon("SqlLowercaseIcon", [
  circle(6.9, 13.6, 3.4),
  circle(17.1, 13.6, 3.4),
  path("M10.3 10.2V17M20.5 10.2V17")
]);
export const SqlInIcon = /* @__PURE__ */ createIcon("SqlInIcon", [
  path("M5.5 5.5C2.8 8.5 2.8 15.5 5.5 18.5M18.5 5.5c2.7 3 2.7 10 0 13", SECONDARY),
  path("M8 8.5v7M11.4 15.5v-7l4.6 7v-7")
]);
export const LineCommentIcon = /* @__PURE__ */ createIcon("LineCommentIcon", [
  path("M15.5 9h5.5M3 15.5h13", SECONDARY),
  path("M3 9h3.5M9 9h3.5")
]);
export const BlockCommentIcon = /* @__PURE__ */ createIcon("BlockCommentIcon", [
  path("M4.2 18.5 9.5 5.5M16 7v8M12.5 9l7 4M19.5 9l-7 4")
]);
export const ExecuteSqlIcon = /* @__PURE__ */ createIcon("ExecuteSqlIcon", [path("M7 3v18l14-9Z")]);
export const StopExecutionIcon = /* @__PURE__ */ createIcon("StopExecutionIcon", [rect(5, 5, 14, 14)]);
export const CommitTransactionIcon = /* @__PURE__ */ createIcon("CommitTransactionIcon", [
  path("M4.5 12.5 9.5 17.5 19.5 6.5")
]);
export const RollbackTransactionIcon = /* @__PURE__ */ createIcon("RollbackTransactionIcon", [
  path("M6.2 8.5a7 7 0 1 1 0 8M6.2 4.2v4.3h4.3")
]);
export const ImportDataIcon = /* @__PURE__ */ createIcon("ImportDataIcon", [path("M3 12v7a2 2 0 0 0 2 2h14a2 2 0 0 0 2-2v-7M3 16h18M9 16v5M12 2v10M8 8l4 4 4-4")]);
export const ExportDataIcon = /* @__PURE__ */ createIcon("ExportDataIcon", [path("M3 12v7a2 2 0 0 0 2 2h14a2 2 0 0 0 2-2v-7M3 16h18M9 16v5M12 12V2M8 6l4-4 4 4")]);
export const QueryHistoryIcon = /* @__PURE__ */ createIcon("QueryHistoryIcon", [circle(9, 9, 6), path("M9 5v4l3 2M3 19h9M16 15h5M16 19h5")]);
export const TaskManagerIcon = /* @__PURE__ */ createIcon("TaskManagerIcon", [rect(3, 3, 18, 18), path("m6 8 1 1 2-2M12 8h6M6 13h3M12 13h6M6 18h3M12 18h6")]);
export const SettingsIcon = /* @__PURE__ */ createIcon("SettingsIcon", [path("M9 2h6v3l4 4h3v6h-3l-4 4v3H9v-3l-4-4H2V9h3l4-4Z"), circle(12, 12, 3.5)]);
export const ExitAppIcon = /* @__PURE__ */ createIcon("ExitAppIcon", [path("M10 3H5a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h5M11 12h10M17 8l4 4-4 4")]);
export const DatabaseObjectsIcon = /* @__PURE__ */ createIcon("DatabaseObjectsIcon", [ellipse(12, 5, 9, 3), path("M3 5v14c0 1.7 4 3 9 3s9-1.3 9-3V5M3 12c0 1.7 4 3 9 3s9-1.3 9-3")]);
export const ConnectionManagerIcon = /* @__PURE__ */ createIcon("ConnectionManagerIcon", [...connection]);
export const MoreIcon = /* @__PURE__ */ createIcon("MoreIcon", [circle(4, 12, 1), circle(12, 12, 1), circle(20, 12, 1)]);
export const SunIcon = /* @__PURE__ */ createIcon("SunIcon", [circle(12, 12, 4), path("M12 2v2M12 20v2M2 12h2M20 12h2M5 5l1.5 1.5M17.5 17.5 19 19M5 19l1.5-1.5M17.5 6.5 19 5")]);
export const MoonIcon = /* @__PURE__ */ createIcon("MoonIcon", [path("M20.5 14A9 9 0 0 1 10 3a9 9 0 1 0 10.5 11Z")]);
export const FollowSystemIcon = /* @__PURE__ */ createIcon("FollowSystemIcon", [rect(3, 3, 18, 13), path("M12 16v5M8 21h8M3 12h18")]);
export const CloseIcon = /* @__PURE__ */ createIcon("CloseIcon", [path("m6 6 12 12M18 6 6 18")]);
export const ClearIcon = /* @__PURE__ */ createIcon("ClearIcon", [circle(12, 12, 9), path("m9 9 6 6M15 9l-6 6")]);
export const CheckIcon = /* @__PURE__ */ createIcon("CheckIcon", [path("m4 12 5 5L20 6")]);
export const ChevronDownIcon = /* @__PURE__ */ createIcon("ChevronDownIcon", [path("m5 9 7 7 7-7")]);
export const ChevronUpIcon = /* @__PURE__ */ createIcon("ChevronUpIcon", [path("m5 15 7-7 7 7")]);
export const ChevronRightIcon = /* @__PURE__ */ createIcon("ChevronRightIcon", [path("m9 5 7 7-7 7")]);
export const ChevronLeftIcon = /* @__PURE__ */ createIcon("ChevronLeftIcon", [path("m15 5-7 7 7 7")]);
export const DoubleChevronLeftIcon = /* @__PURE__ */ createIcon("DoubleChevronLeftIcon", [path("m11 5-7 7 7 7M20 5l-7 7 7 7")]);
export const DoubleChevronRightIcon = /* @__PURE__ */ createIcon("DoubleChevronRightIcon", [path("m4 5 7 7-7 7M13 5l7 7-7 7")]);
export const CopyIcon = /* @__PURE__ */ createIcon("CopyIcon", [rect(8, 8, 13, 13), path("M16 8V5a2 2 0 0 0-2-2H5a2 2 0 0 0-2 2v9a2 2 0 0 0 2 2h3")]);
export const RefreshIcon = /* @__PURE__ */ createIcon("RefreshIcon", [path("M20 9a8 8 0 0 0-14-4L3 8M3 3v5h5M4 15a8 8 0 0 0 14 4l3-3M16 16h5v5")]);
export const FilterIcon = /* @__PURE__ */ createIcon("FilterIcon", [path("M3 4h18l-7 8v7l-4 2v-9Z")]);
export const ResetFilterIcon = /* @__PURE__ */ createIcon("ResetFilterIcon", [path("M20 5H3l7 8v7l4-2v-5M17 12a4 4 0 1 1-4 4M17 12v4h4")]);
export const CalendarIcon = /* @__PURE__ */ createIcon("CalendarIcon", [rect(3, 5, 18, 16), path("M7 2v6M17 2v6M3 11h18M7 15h2M15 15h2M7 18h2")]);
export const SortNoneIcon = /* @__PURE__ */ createIcon("SortNoneIcon", [path("M7 3v18M3 7l4-4 4 4M17 3v18M13 17l4 4 4-4")]);
export const SortAscendingIcon = /* @__PURE__ */ createIcon("SortAscendingIcon", [path("M6 21V3M2 7l4-4 4 4M14 5h2M14 12h5M14 19h8")]);
export const SortDescendingIcon = /* @__PURE__ */ createIcon("SortDescendingIcon", [path("M6 3v18M2 17l4 4 4-4M14 5h8M14 12h5M14 19h2")]);
export const ApplyChangesIcon = /* @__PURE__ */ createIcon("ApplyChangesIcon", [
  circle(12, 12, 9, SECONDARY),
  path("m8 12.3 2.8 2.8 5.6-6.2")
]);
export const UndoDraftIcon = /* @__PURE__ */ createIcon("UndoDraftIcon", [
  path("M9 5 4.5 9.5 9 14M4.5 9.5H14a5.25 5.25 0 0 1 0 10.5h-4")
]);
export const AddRowIcon = /* @__PURE__ */ createIcon("AddRowIcon", [
  path("M12 5v14M5 12h14")
]);
export const RemoveRowIcon = /* @__PURE__ */ createIcon("RemoveRowIcon", [
  path("M5 12h14")
]);
export const ChangeListIcon = /* @__PURE__ */ createIcon("ChangeListIcon", [
  path("M13 8.5h7.5M13 17.5h7.5", SECONDARY),
  path("M6.5 5.5v6M3.5 8.5h6M3.5 17.5h6")
]);
export const EditResultIcon = /* @__PURE__ */ createIcon("EditResultIcon", [
  path("M11 4H5a2 2 0 0 0-2 2v13a2 2 0 0 0 2 2h13a2 2 0 0 0 2-2v-6", SECONDARY),
  path("M17.5 3.5a2.12 2.12 0 0 1 3 3L11 16l-4 1 1-4Z")
]);
export const RestoreColumnsIcon = /* @__PURE__ */ createIcon("RestoreColumnsIcon", [
  path("M4 3.5h16V8H4ZM9.3 3.5V8M14.7 3.5V8", SECONDARY),
  path("M8.8 12.3a4.5 4.5 0 1 1 0 6.4M8.8 9.6v2.7h2.7")
]);
export const JumpColumnIcon = /* @__PURE__ */ createIcon("JumpColumnIcon", [
  rect(3, 10.5, 18, 10, 2, SECONDARY),
  rect(9, 10.5, 6, 10, 1),
  path("M12 3v5M9.2 5.5 12 8.3 14.8 5.5")
]);
export const SingleRecordIcon = /* @__PURE__ */ createIcon("SingleRecordIcon", [
  rect(3, 4, 18, 16, 2.5, SECONDARY),
  path("M7 8.5h2M7 12h2M7 15.5h2M12 8.5h5M12 12h5M12 15.5h5")
]);
export const ResultTableIcon = /* @__PURE__ */ createIcon("ResultTableIcon", [...table, path("M3 14h18M15 9v11")]);
export const CompareRecordsIcon = /* @__PURE__ */ createIcon("CompareRecordsIcon", [
  path("M9 4H5a2 2 0 0 0-2 2v12a2 2 0 0 0 2 2h4M15 4h4a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2h-4", SECONDARY),
  path("M7.5 9h9M14 6.5 16.5 9 14 11.5M16.5 15h-9M10 12.5 7.5 15 10 17.5")
]);
export const AutoRefreshIcon = /* @__PURE__ */ createIcon("AutoRefreshIcon", [
  path("M20.2 12a8.2 8.2 0 1 1-2.4-5.8M17.8 2.6v3.6h-3.6"),
  path("M12 7.5V12l3 2")
]);
export const LoadNextPageIcon = /* @__PURE__ */ createIcon("LoadNextPageIcon", [
  path("M12 4.5V19M6.5 13.5 12 19l5.5-5.5")
]);
export const LoadAllRowsIcon = /* @__PURE__ */ createIcon("LoadAllRowsIcon", [
  path("M6.5 5 12 10.5 17.5 5M6.5 11 12 16.5 17.5 11M5 20h14")
]);
export const PinIcon = /* @__PURE__ */ createIcon("PinIcon", [path("M8 3h8M9 3v6l-3 5v2h12v-2l-3-5V3M12 16v6")]);
export const UnpinIcon = /* @__PURE__ */ createIcon("UnpinIcon", [path("M8 3h8M15 3v5M6 12v4h10M12 16v6M3 3l18 18")]);
export const WindowOpacityIcon = /* @__PURE__ */ createIcon("WindowOpacityIcon", [
  rect(3, 3, 12, 12, 2.5, SECONDARY),
  rect(9, 9, 12, 12, 2.5)
]);
export const NewWorkspaceIcon = /* @__PURE__ */ createIcon("NewWorkspaceIcon", [path("M21 10V5a2 2 0 0 0-2-2H5a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h5M3 8h18M17 13v8M13 17h8")]);
export const RenameIcon = /* @__PURE__ */ createIcon("RenameIcon", [path("M3 8h9M3 14h5M3 20h5m10-17 3 3-9 9H9v-3ZM17 18h4M19 16v5")]);
export const DeleteItemIcon = /* @__PURE__ */ createIcon("DeleteItemIcon", [path("M3 6h18M9 6V3h6v3M5 6l1 15h12l1-15M10 10v7M14 10v7")]);
export const ClearCacheIcon = /* @__PURE__ */ createIcon("ClearCacheIcon", [path("M9 3H3v6h6ZM3 15v6h6v-6ZM15 3v6h6V3ZM13 20l6-8 3 3-5 7ZM16 16l4 3")]);
export const ClearHistoryIcon = /* @__PURE__ */ createIcon("ClearHistoryIcon", [path("M9 3H3v18h6M6 7h3M6 12h3M6 17h2M12 20l7-9 3 3-6 8ZM16 15l4 3")]);
export const DownloadTemplateIcon = /* @__PURE__ */ createIcon("DownloadTemplateIcon", [path("M13 3H4v18h7M4 8h9M8 8v13M4 13h7M18 8v12M14 16l4 4 4-4")]);
export const ExportConnectionsIcon = /* @__PURE__ */ createIcon("ExportConnectionsIcon", [path("M7 4H5a2 2 0 0 0-2 2v5a2 2 0 0 0 2 2h2M12 4h2a2 2 0 0 1 2 2v5a2 2 0 0 1-2 2h-2M7 8h5M12 18h10M18 14l4 4-4 4")]);
export const TestConnectionIcon = /* @__PURE__ */ createIcon("TestConnectionIcon", [
  path("M13 2.5 4.5 13.5H12l-1 8 8.5-11H12l1-8Z")
]);
export const ProbeConnectionIcon = /* @__PURE__ */ createIcon("ProbeConnectionIcon", [
  path("M2.5 12h4l2.3-6.5 4.2 13 2.5-6.5h6")
]);
export const DisconnectIcon = /* @__PURE__ */ createIcon("DisconnectIcon", [
  path("M10.6 7.4l2-2a4.3 4.3 0 0 1 6 6l-2 2M13.4 16.6l-2 2a4.3 4.3 0 0 1-6-6l2-2"),
  path("M4 4l16 16")
]);
export const EditConnectionIcon = /* @__PURE__ */ createIcon("EditConnectionIcon", [
  path("m14 6.5 4 4", SECONDARY),
  path("M16.5 4a2.12 2.12 0 0 1 3 3L8 18.5l-4 1 1-4Z")
]);
export const AddSnippetIcon = /* @__PURE__ */ createIcon("AddSnippetIcon", [path("m7 4-4 4 4 4M13 4l4 4-4 4M3 19h6M17 13v8M13 17h8")]);
export const ManageConnectionsIcon = /* @__PURE__ */ createIcon("ManageConnectionsIcon", [
  path("M12 5v14M5 12h14")
]);
export const ExpandPlanIcon = /* @__PURE__ */ createIcon("ExpandPlanIcon", [
  path("M7 9 12 4l5 5M7 15l5 5 5-5")
]);
export const CollapsePlanIcon = /* @__PURE__ */ createIcon("CollapsePlanIcon", [
  path("M7 5l5 5 5-5M7 19l5-5 5 5")
]);
export const PlanTextIcon = /* @__PURE__ */ createIcon("PlanTextIcon", [...document, path("M8 12h8M8 16h8")]);
export const PlanTreeIcon = /* @__PURE__ */ createIcon("PlanTreeIcon", [rect(3, 2, 8, 5, 1), rect(13, 10, 8, 5, 1), rect(13, 18, 8, 4, 1), path("M6 7v13h7M6 12h7")]);
export const ShowPasswordIcon = /* @__PURE__ */ createIcon("ShowPasswordIcon", [path("M2 12s3.5-7 10-7 10 7 10 7-3.5 7-10 7S2 12 2 12Z"), circle(12, 12, 3)]);
export const HidePasswordIcon = /* @__PURE__ */ createIcon("HidePasswordIcon", [path("M3 3l18 18M9 5a12 12 0 0 1 13 7 15 15 0 0 1-3 4M6 6a18 18 0 0 0-4 6s3.5 7 10 7a12 12 0 0 0 4-1M10 10a3 3 0 0 0 4 4")]);
export const WorkspaceIcon = /* @__PURE__ */ createIcon("WorkspaceIcon", [rect(3, 3, 18, 18), path("M3 8h18M9 8v13M12 12h6M12 16h4")]);
export const StatusSuccessIcon = /* @__PURE__ */ createIcon("StatusSuccessIcon", [circle(12, 12, 9), path("m7 12 3 3 7-7")]);
export const StatusWarningIcon = /* @__PURE__ */ createIcon("StatusWarningIcon", [path("M12 3 22 21H2ZM12 9v5M12 17v1")]);
export const StatusErrorIcon = /* @__PURE__ */ createIcon("StatusErrorIcon", [path("M8 2h8l6 6v8l-6 6H8l-6-6V8ZM9 9l6 6M15 9l-6 6")]);
export const StatusInfoIcon = /* @__PURE__ */ createIcon("StatusInfoIcon", [circle(12, 12, 9), path("M12 11v6M12 7v1")]);
export const NotificationIcon = /* @__PURE__ */ createIcon("NotificationIcon", [
  path("M18 8a6 6 0 0 0-12 0c0 7-3 9-3 9h18s-3-2-3-9"),
  path("M10.3 21a1.94 1.94 0 0 0 3.4 0")
]);
export const FolderIcon = /* @__PURE__ */ createIcon("FolderIcon", [path("M3 5h6l2 2h10v13H3Z")]);
export const FileIcon = /* @__PURE__ */ createIcon("FileIcon", [...document, path("M8 12h8M8 16h8")]);

export const FolderOpenIcon = /* @__PURE__ */ createIcon("FolderOpenIcon", [path("M3 18V5h6l2 2h10v4M3 20l4-9h15l-4 9Z")]);
export const SearchIcon = /* @__PURE__ */ createIcon("SearchIcon", [circle(11, 11, 7), path("m20 20-4.2-4.2")]);
export const HelpCircleIcon = /* @__PURE__ */ createIcon("HelpCircleIcon", [circle(12, 12, 9), path("M9.5 9.2a2.6 2.6 0 0 1 5 .9c0 1.7-2.5 2.2-2.5 3.6"), path("M12 17.2h.01")]);
export const ViewNodeIcon = /* @__PURE__ */ createIcon("ViewNodeIcon", [rect(3, 5, 18, 14), path("M3 10h18M8 14h8")]);
export const ColumnNodeIcon = /* @__PURE__ */ createIcon("ColumnNodeIcon", [rect(4, 4, 16, 16), path("M10 4v16M14 9h3M14 14h3")]);
export const UploadCloudIcon = /* @__PURE__ */ createIcon("UploadCloudIcon", [path("M12 16V7m-4 4 4-4 4 4"), path("M20 16.5a4 4 0 0 0-1.2-7.8A6 6 0 0 0 7 7.5a4.5 4.5 0 0 0-.5 9")]);
export const EmptyResultIcon = /* @__PURE__ */ createIcon("EmptyResultIcon", [...table, path("M13 13h5M13 17h3")]);
export const AdvancedExportIcon = /* @__PURE__ */ createIcon("AdvancedExportIcon", [
  path("M4 6h16M4 12h16M4 18h16", SECONDARY),
  circle(9, 6, 2),
  circle(15, 12, 2),
  circle(11, 18, 2)
]);
