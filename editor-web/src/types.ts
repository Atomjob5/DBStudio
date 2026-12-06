export type FieldType = "TEXT" | "NUMBER" | "PASSWORD" | "BOOLEAN" | "SELECT" | "FILE";
export type ThemePreference = "system" | "light" | "dark";
export type ResolvedTheme = "light" | "dark";
export type ExecutionTimelineStage = "thinking" | "planning" | "preparing-result" | "success";

export interface SqlTransformRange {
  startLineNumber: number;
  startColumn: number;
  endLineNumber: number;
  endColumn: number;
}

export interface SqlTransformTarget {
  modelKey: string;
  text: string;
  range: SqlTransformRange;
  versionId: number;
  selected: boolean;
  cursorOffset: number;
}

/** A physical table/view reference resolved only from the current SQL statement. */
export interface SqlObjectReference {
  catalog?: string;
  schema?: string;
  objectName: string;
  alias?: string;
  viaAlias: boolean;
  quoted: boolean;
  range: { start: number; end: number };
}

export type ObjectDescriptorType = "TABLE" | "VIEW";

export interface ObjectDescriptor {
  catalog: string;
  schema: string;
  name: string;
  type: ObjectDescriptorType;
  remarks: string;
  qualifiedName: string;
}

export interface ObjectColumnInfo {
  name: string;
  typeName: string;
  length: number;
  precision: number;
  scale: number;
  nullable: boolean;
  defaultValue: string | null;
  primaryKey: boolean;
  autoIncrement: boolean;
  generated: boolean;
  remarks: string;
  ordinal: number;
}

export interface ObjectIndexColumnInfo {
  name: string;
  expression: string;
  direction: string;
  ordinal: number;
}

export interface ObjectIndexInfo {
  name: string;
  primary: boolean;
  unique: boolean;
  type: string;
  status: string;
  visible: boolean;
  partitioned: boolean;
  tablespace: string;
  columns: ObjectIndexColumnInfo[];
}

export interface ObjectPartitionInfo {
  id: string;
  name: string;
  parentName: string;
  position: number;
  method: string;
  expression: string;
  boundary: string;
  tablespace: string;
  estimatedRows: number | null;
  dataBytes: number | null;
  hasSubpartitions: boolean;
}

export interface ObjectSectionPage<T> {
  object: ObjectDescriptor;
  items: T[];
  nextPageToken?: string;
  supported: boolean;
  warning?: string;
}

export type ObjectDdlStreamEvent =
  | { type: "begin"; object: ObjectDescriptor }
  | { type: "chunk"; sequence: number; text: string }
  | { type: "complete"; characters: number; bytes: number }
  | { type: "error"; code: string; message: string };

export type SqlTransformApplyResult = "applied" | "unchanged" | "stale" | "missing";
export type SqlEditorSelectionAction = "uppercase" | "lowercase" | "toInClause" | "lineComment" | "blockComment";

export interface ConnectionField {
  key: string;
  label: string;
  type: FieldType;
  required: boolean;
  defaultValue: string;
  description: string;
  options?: Array<{ value: string; label: string }>;
}

export interface ProviderInfo {
  id: string;
  displayName: string;
  fields: ConnectionField[];
  capabilities: string[];
}

export interface SavedProfile {
  id: string;
  providerId: string;
  name: string;
  settings: Record<string, string>;
  rememberPassword: boolean;
  environmentId: string;
  revision: string;
}

export interface ConnectionSystem { id: string; name: string; revision: string; }
export interface ConnectionEnvironment { id: string; systemId: string; name: string; revision: string; }
export type EditorConnectionState = "unbound" | "ready" | "active" | "suspended" | "credentials-required" | "unavailable";
export type JdbcConnectionState = "idle" | "busy" | "transaction" | "probing" | "unresponsive"
  | "aborting" | "disconnected" | "error";
export interface JdbcConnectionSnapshot {
  connectionId: string;
  stateVersion: number;
  profileId: string;
  profileName: string;
  providerId: string;
  state: JdbcConnectionState;
  editorId?: string;
  editorTitle?: string;
  executionId?: string;
  transactionDirty: boolean;
  transactionOperationActive?: boolean;
  createdAt: number;
  lastActiveAt: number;
  lastProbeLatencyMs?: number | null;
  disconnectedAt?: number | null;
  message?: string;
}
export type JdbcExecutionState = "running" | "success" | "failed" | "cancelled" | "connection-aborted";
export interface JdbcExecutionSummary {
  executionId: string;
  workspaceId: string;
  workspaceName: string;
  editorId: string;
  editorTitle: string;
  profileId: string;
  profileName: string;
  providerId: string;
  databaseName?: string;
  schemaName?: string;
  startedAt: number;
  completedAt?: number | null;
  durationMs?: number | null;
  status: JdbcExecutionState;
  rowCount: number;
  message?: string | null;
}
export interface JdbcExecutionDetail extends JdbcExecutionSummary { sql: string; }
export interface JdbcConnectionSlotSnapshot {
  slotId: string;
  slotNumber: number;
  stateVersion: number;
  state: JdbcConnectionState;
  physicalConnected: boolean;
  overLimit: boolean;
  historyCount: number;
  connectionId?: string | null;
  profileId?: string | null;
  profileName?: string | null;
  providerId?: string | null;
  databaseName?: string | null;
  schemaName?: string | null;
  workspaceId?: string | null;
  workspaceName?: string | null;
  editorId?: string | null;
  editorTitle?: string | null;
  executionId?: string | null;
  transactionDirty: boolean;
  transactionOperationActive?: boolean;
  createdAt?: number | null;
  lastActiveAt?: number | null;
  lastExecutionAt?: number | null;
  lastProbeLatencyMs?: number | null;
  disconnectedAt?: number | null;
  message?: string | null;
}
export interface JdbcConnectionSlotsResponse {
  maximum: number;
  activeCount: number;
  overLimitCount: number;
  slots: JdbcConnectionSlotSnapshot[];
  generatedAt: number;
}
export type TransportState = "connecting" | "ready" | "reconnecting" | "recovering" | "offline";
export type TransactionState = "none" | "active" | "disconnected-protected" | "auto-rolled-back" | "lost";
export type WorkspaceState = "available" | "in-use" | "disconnected" | "disconnected-transaction";
export type RecoveryState = "none" | "unsaved-content" | "transaction-protected" | "transaction-rolled-back";
export interface WorkspaceSummary {
  id: string;
  name: string;
  createdAt: string;
  updatedAt: string;
  lastOpenedAt?: string;
  state: WorkspaceState;
  recoveryState: RecoveryState;
  unsavedEditorCount: number;
  transactionCount: number;
}
export interface RecoveredEditor {
  fileReference?: string;
  id: string;
  title: string;
  content: string;
  dirty: boolean;
  sortOrder: number;
  fileName?: string;
  filePath?: string;
  active: boolean;
  transactionState: TransactionState;
  connectionState: EditorConnectionState;
  connection?: EditorConnectionBinding;
}
export interface WorkspaceRecoverySummary {
  message: string;
  unsavedEditorCount: number;
  transactionCount: number;
  transactionRecoverable: boolean;
}
export interface WorkspaceOpenResponse {
  workspaceId: string;
  workspace?: WorkspaceSummary;
  recoveryDecisionRequired?: boolean;
  processRestarted?: boolean;
  transactionRolledBack?: boolean;
  recovery?: WorkspaceRecoverySummary;
  editors?: RecoveredEditor[];
}
export interface EditorConnectionBinding extends SavedProfile {
  unavailable?: boolean;
  stale?: boolean;
}

export interface ConnectionCatalog {
  systems: ConnectionSystem[];
  environments: ConnectionEnvironment[];
  profiles: SavedProfile[];
}

export interface BootstrapResponse {
  providers: ProviderInfo[];
  profiles: SavedProfile[];
  systems?: ConnectionSystem[];
  environments?: ConnectionEnvironment[];
  recentFiles: string[];
  settings: Record<string, string>;
}

export interface ConnectionInput {
  id?: string;
  providerId: string;
  name: string;
  environmentId: string;
  settings: Record<string, string>;
  password: string;
  rememberPassword: boolean;
}

export type ConnectionClonePasswordStatus = "copied" | "not-remembered" | "unavailable";

export interface ConnectionCloneResult {
  profile: SavedProfile;
  passwordStatus: ConnectionClonePasswordStatus;
}

export type ConnectionImportOperation = "create" | "update";
export type ConnectionImportTestStatus = "untested" | "testing" | "success" | "failed";

export interface ConnectionImportIssue {
  code: string;
  severity: "error" | "warning";
  message: string;
  field?: string;
}

export interface ConnectionImportRow {
  sourceFormat?: "excel" | "navicat" | "dbeaver";
  sourceId?: string;
  sourceFolder?: string;
  sourceType?: string;
  credentialStatus?: "recovered" | "missing" | "unsupported" | "failed" | "none";
  issues?: ConnectionImportIssue[];
  rowId: string;
  sourceRow: number;
  profileId: string;
  systemName: string;
  environmentName: string;
  name: string;
  providerId: string;
  settings: Record<string, string>;
  createsSystem: boolean;
  createsEnvironment: boolean;
  operation: ConnectionImportOperation;
  matchedProfileId: string;
  matchedRevision: string;
  errors: string[];
  warnings: string[];
  testStatus?: ConnectionImportTestStatus;
  testMessage?: string;
  password?: string;
  rememberPassword: boolean;
}

export interface ConnectionImportPreview {
  filename: string;
  rows: ConnectionImportRow[];
  summary: {
    total: number;
    created: number;
    updated: number;
    invalid: number;
    newSystems: number;
    newEnvironments: number;
  };
}

export interface ConnectionImportResult {
  createdSystems: number;
  createdEnvironments: number;
  createdProfiles: number;
  updatedProfiles: number;
  rows: Array<{
    rowId: string;
    sourceRow: number;
    profileId: string;
    operation: ConnectionImportOperation;
    name: string;
  }>;
}

export interface MetadataNode {
  id: string;
  label: string;
  kind: "catalog" | "schema" | "group" | "object" | "column";
  leaf: boolean;
  catalog?: string;
  schema?: string;
  objectType?: string;
  name?: string;
  remarks?: string;
  detail?: string;
}

export interface CompletionNamespaceDescriptor {
  key: string;
  catalog: string;
  schema: string;
  label: string;
  kind: "catalog" | "schema";
  current: boolean;
  system: boolean;
}

export interface CompletionNamespacesResponse {
  providerId: string;
  sourceProfileId: string;
  namespaces: CompletionNamespaceDescriptor[];
}

export interface CompletionColumnSnapshot {
  name: string;
  typeName: string;
  remarks: string;
}

export interface CompletionObjectSnapshot {
  name: string;
  kind: "table" | "view";
  remarks: string;
  columns: CompletionColumnSnapshot[];
}

export interface CompletionNamespaceSnapshot {
  key: string;
  catalog: string;
  schema: string;
  label: string;
  objects: CompletionObjectSnapshot[];
}

export type CompletionMetadataCoverage = "complete" | "partial" | "unknown";

/** Describes which parts of a completion snapshot are safe to use for semantic diagnostics. */
export interface CompletionCoverage {
  objects: CompletionMetadataCoverage;
  columns: CompletionMetadataCoverage;
  synonyms: CompletionMetadataCoverage;
}

export interface CompletionSynonymSnapshot {
  namespaceKey: string;
  name: string;
  targetNamespaceKey?: string;
  targetSchema?: string;
  targetName: string;
  databaseLink?: string;
  isPublic?: boolean;
}

export type CompletionCacheState = "empty" | "loading" | "ready" | "error";
export interface CompletionSnapshot {
  formatVersion: 1;
  providerId: string;
  sourceProfileId: string;
  generatedAt: string;
  defaultNamespaceKey: string;
  selectedNamespaceKeys: string[];
  namespaces: CompletionNamespaceSnapshot[];
  synonyms?: CompletionSynonymSnapshot[];
  coverage?: CompletionCoverage;
}

export interface CompletionCacheSummary {
  providerId: string;
  sourceProfileId: string;
  generatedAt: string;
  selectedNamespaceKeys: string[];
  objectCount: number;
  columnCount: number;
  estimatedBytes: number;
  warning?: string;
  coverage?: CompletionCoverage;
}

export interface CompletionManifest extends CompletionCacheSummary {
  formatVersion: 2;
  cacheKey: string;
  activeGeneration: string;
  defaultNamespaceKey: string;
  namespaces: Array<{
    key: string;
    catalog: string;
    schema: string;
    label: string;
  }>;
  synonyms?: CompletionSynonymSnapshot[];
}

export interface CompletionCandidate {
  displayLabel: string;
  documentationPath: string;
  insertText: string;
  filterText: string;
  kind: "keyword" | "schema" | "table" | "view" | "column" | "snippet";
  remarks: string;
  typeName: string;
}

export interface CompletionResult {
  items: CompletionCandidate[];
  incomplete: boolean;
}

export type SqlDiagnosticCategory = "syntax" | "risk" | "semantic";
export type SqlDiagnosticSeverity = "error" | "warning";

export interface SqlDiagnostic {
  code: string;
  category: SqlDiagnosticCategory;
  severity: SqlDiagnosticSeverity;
  message: string;
  startOffset: number;
  endOffset: number;
}

export interface SqlQuickFix {
  diagnosticCode: string;
  title: string;
  isPreferred: boolean;
  edits: Array<{ startOffset: number; endOffset: number; text: string }>;
}

export interface SqlDiagnosticsResponse {
  modelVersion: number;
  providerId: string;
  diagnostics: SqlDiagnostic[];
}

export interface LocalSqlDiagnostics {
  diagnostics: SqlDiagnostic[];
  quickFixes: SqlQuickFix[];
}

export interface SqlCompletionSnippet {
  id: string;
  trigger: string;
  remarks: string;
  sql: string;
}

export interface ResultColumnRemarkLookup {
  index: number;
  catalog: string;
  schema: string;
  table: string;
  name: string;
}

export interface ResolvedResultColumnRemark {
  index: number;
  remarks: string;
}
export interface CompletionProgress {
  loadId: string;
  phase: "discovering" | "loading";
  completed: number;
  total: number;
  message: string;
  sourceProfileId?: string;
  environmentId?: string;
}
export interface CompletionCache {
  key: string;
  label: string;
  state: CompletionCacheState;
  hasSnapshot: boolean;
  summary?: CompletionCacheSummary;
  loadId?: string;
  sourceProfileId?: string;
  generatedAt?: string;
  progress?: CompletionProgress;
  error?: string;
  notice?: "loading" | "success" | "error";
  startedAt?: number;
}

export interface CompletionCacheStats {
  environmentCount: number;
  suggestionCount: number;
  estimatedBytes: number;
  loadingCount: number;
}

export interface McpSqlDiffState {
  sourceEditorId: string;
  sourceTitle: string;
  originalSql: string;
  modifiedSql: string;
  appliedAt: number;
}

export interface EditorTab {
  fileReference?: import("./files/workspaceFiles").FileReference;
  fileMissing?: boolean;
  fileConflict?: boolean;
  id: string;
  title: string;
  content: string;
  filePath?: string;
  fileHandle?: FileSystemFileHandle;
  dirty: boolean;
  transactionDirty: boolean;
  resultChangesDirty?: boolean;
  transactionState?: TransactionState;
  busy: boolean;
  activeExecutionId?: string;
  executionStartedAt?: number;
  executionPhase: "idle" | "starting" | "running" | "cancelling" | "force-abort-required" | "aborting";
  executionTimelineStage?: ExecutionTimelineStage;
  transactionOperation: "idle" | "committing" | "rolling-back";
  connection?: EditorConnectionBinding;
  connectionState: EditorConnectionState;
  mcpDiff?: McpSqlDiffState;
  mcpDiffTabId?: string;
}

export interface ExecutionPlanNode {
  id: string; parentId: string | null; operation: string; object: string | null;
  access: string | null; index: string | null; estimatedRows: string | null;
  cost: string | null; estimatedTimeUs?: string | null; condition: string | null;
  details: Record<string, string | null>;
}
export interface ExecutionPlan {
  sql: string; providerId: string; rawText: string; warning: string; nodes: ExecutionPlanNode[];
}
export interface QueryResult {
  displayType?: "data" | "execution-plan";
  plan?: ExecutionPlan;
  resultIndex: number;
  sql: string;
  sourceStartOffset?: number;
  sourceEndOffset?: number;
  type: string;
  columns: string[];
  columnDetails?: QueryColumn[];
  mutationTarget?: QueryMutationTarget;
  editCapability?: QueryMutationTarget;
  dialectId?: string;
  rows: Array<Array<string | null>>;
  /** Opaque identities generated by the server; always parallel to rows. */
  rowIds?: string[];
  updateCount: number;
  truncated: boolean;
  durationMs: number;
  errorMessage?: string;
  complete: boolean;
}

export type ResultExportFormat = "csv" | "excel" | "sql";
export type ResultExportHeaderMode = "name" | "comment" | "name_comment" | "two_rows";
export type ResultExportLongCommentPolicy = "smart" | "truncate" | "full";

export interface ResultExportHeaderOptions {
  mode: ResultExportHeaderMode;
  longCommentPolicy: ResultExportLongCommentPolicy;
  maxCommentLength: number;
  attachExcelNote: boolean;
}

export interface ResultExportTargetRequest {
  executionId: string;
  resultIndex: number;
  title?: string;
  sheetName?: string;
  workbookIndex?: number;
  rowIndices?: number[];
  columnIndices?: number[];
  columnRemarks?: string[];
}

export interface ResultExportRequest {
  format: ResultExportFormat;
  scope: "visible" | "full";
  editorId: string;
  executionId?: string;
  resultIndex?: number;
  title?: string;
  sheetName?: string;
  rowIndices?: number[];
  columnIndices?: number[];
  columnRemarks?: string[];
  targets?: ResultExportTargetRequest[];
  headerOptions?: ResultExportHeaderOptions;
  includeSourceSql?: boolean;
}

export interface ResultExportTaskStartResponse {
  taskId: string;
  filename: string;
  format: ResultExportFormat;
  scope: "visible" | "full";
  connectionName?: string;
  targetCount?: number;
  startedAt: number;
}

export interface ResultExportTaskProgressEvent {
  taskId: string;
  filename: string;
  format: ResultExportFormat;
  scope: "visible" | "full";
  connectionName?: string;
  phase: "streaming" | "packing";
  rows: number;
  sheetCount: number;
  percent: number;
  rowsPerSecond: number;
  elapsedMs: number;
}

export interface ResultExportTaskCompletedEvent {
  taskId: string;
  filename: string;
  format: ResultExportFormat;
  scope: "visible" | "full";
  connectionName?: string;
  rows: number;
  sheetCount: number;
  fileSize: number;
  elapsedMs: number;
  expiresAt: number;
  downloadUrl: string;
}

export interface ResultExportTaskCancelledEvent {
  taskId: string;
  filename: string;
  format: ResultExportFormat;
  scope: "visible" | "full";
  connectionName?: string;
  rows: number;
  elapsedMs: number;
}

export interface ResultExportTaskFailedEvent {
  taskId: string;
  filename: string;
  format: ResultExportFormat;
  scope: "visible" | "full";
  connectionName?: string;
  rows: number;
  elapsedMs: number;
  code?: string;
  message: string;
}

export interface QueryColumn {
  label: string;
  name: string;
  remarks: string;
  catalog: string;
  schema: string;
  table: string;
  typeName: string;
  precision?: number | null;
  scale?: number | null;
  jdbcType?: number;
  quotedLabel?: string;
}

export type SelectedResultColumn = QueryColumn;

export interface StatusBarTask {
  id: string;
  kind: string;
  label: string;
  message: string;
  state: "running" | "success" | "error";
  completed?: number;
  total?: number;
  startedAt: number;
  updatedAt: number;
  dismissible?: boolean;
}

export interface StatusBarSystemItem {
  id: string;
  label: string;
  message: string;
  tone: "neutral" | "running" | "success" | "warning" | "error";
  updatedAt: number;
  dismissible?: boolean;
}

export interface QueryMutationColumn {
  resultIndex: number;
  name: string;
  quotedName: string;
  jdbcType: number;
  typeName?: string;
  typeFamily?: "text" | "number" | "boolean" | "date" | "time" | "timestamp" | "raw" | "clob" | "blob" | "complex";
  size?: number;
  scale?: number;
  nullable?: boolean;
  defaultValue?: string;
  defaultAvailable?: boolean;
  autoIncrement?: boolean;
  generated?: boolean;
  editable?: boolean;
  readOnlyReason?: string;
  enumValues?: string[];
}

export interface QueryMutationKey {
  name: string;
  primary: boolean;
  resultColumnIndices: number[];
}

export interface QueryMutationTarget {
  qualifiedName: string;
  columns: QueryMutationColumn[];
  uniqueKeys: QueryMutationKey[];
  editableForUpdate?: boolean;
  mode?: "editable" | "readOnly";
  reasonCode?: string;
  reason?: string;
  lockMode?: string;
  updateSupported?: boolean;
  insertSupported?: boolean;
  deleteSupported?: boolean;
  emptyStringIsNull?: boolean;
}

export interface QueryExecutionState {
  displayType?: "data" | "execution-plan";
  executionId: string;
  editorId: string;
  results: QueryResult[];
  statementCount?: number;
  busy: boolean;
  cancelled: boolean;
  failed: boolean;
  durationMs: number;
  historical?: boolean;
  temporary?: boolean;
}

export interface QueryExecutionSource {
  sql: string;
  startOffset: number;
  endOffset: number;
}

export type HistoryCategory = "QUERY" | "DATA_CHANGE" | "STRUCTURE_CHANGE" | "OTHER";
export type HistoryQuickFilter = "ALL" | "FAILED" | Exclude<HistoryCategory, "OTHER">;
export type HistoryStatusFilter = "ALL" | "SUCCESS" | "FAILED" | "CANCELLED";
export type HistorySortBy = "executedAt" | "durationMs";
export type HistorySortDir = "asc" | "desc";
export interface HistoryContext {
  systemId?: string | null;
  systemName?: string | null;
  environmentId?: string | null;
  environmentName?: string | null;
  profileId?: string | null;
  profileName?: string | null;
}
export interface HistoryEntry extends HistoryContext {
  id: string;
  sql: string;
  catalog?: string | null;
  schema?: string | null;
  providerId?: string | null;
  contextSource: "snapshot" | "reconstructed" | "unknown";
  categories: HistoryCategory[];
  executedAt: string;
  durationMs: number;
  status: string;
  rowCount: number;
  errorMessage?: string | null;
}
export type HistorySummary = Omit<HistoryEntry, "sql" | "errorMessage"> & { sqlPreview: string };
export interface HistoryPage { items: HistorySummary[]; total: number; }

export interface CsvPreview {
  uploadId: string;
  name: string;
  delimiter: string;
  charset: string;
  headers: string[];
  rows: string[][];
}
