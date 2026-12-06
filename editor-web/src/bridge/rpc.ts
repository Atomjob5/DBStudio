import type { ConnectionImportPreview, ObjectDdlStreamEvent, ResultExportRequest, ResultExportTaskStartResponse,
  TransportState, WorkspaceOpenResponse, WorkspaceSummary } from "../types";

export interface RpcError { code: string; message: string; details?: unknown; requestId?: string; }
type EventListener = (payload: unknown) => void;
export type MockRequestHandler = (type: string, payload: Record<string, unknown>, emit: (type: string, payload: unknown) => void) => unknown | Promise<unknown>;

function clientId(): string {
  const stored = window.sessionStorage.getItem("dbstudio.clientId");
  if (stored) return stored;
  const created = crypto.randomUUID();
  window.sessionStorage.setItem("dbstudio.clientId", created);
  return created;
}

export class RpcClient {
  private static readonly PROBE_TIMEOUT_MS = 10_000;
  private readonly listeners = new Map<string, Set<EventListener>>();
  private readonly browserClientId = clientId();
  private readonly readyPromise: Promise<void>;
  private workspaceId = "";
  private socket?: WebSocket;
  private reconnectTimer?: number;
  private reconnectPromise?: Promise<void>;
  private probePromise?: Promise<void>;
  private probeResolve?: () => void;
  private probeReject?: (error: Error) => void;
  private probeDeadline?: number;
  private reconnectAttempt = 0;
  private socketSequence = 0;
  private currentState: TransportState;
  private readonly readyWaiters = new Set<{ resolve: () => void; reject: (error: Error) => void; timer: number }>();
  private closing = false;

  constructor(private readonly mock?: MockRequestHandler) {
    this.workspaceId = mock ? "mock-workspace" : "";
    this.currentState = mock ? "ready" : "connecting";
    this.readyPromise = mock ? Promise.resolve() : this.initializeAuthentication();
    if (!mock) {
      window.addEventListener("online", this.resumeHealthCheck);
      window.addEventListener("pageshow", this.resumeHealthCheck);
      document.addEventListener("visibilitychange", this.visibilityChanged);
    }
  }

  get transportState(): TransportState { return this.currentState; }
  get activeWorkspaceId(): string { return this.workspaceId; }
  get activeClientId(): string { return this.browserClientId; }
  ready(): Promise<void> { return this.readyPromise; }

  async listWorkspaces(): Promise<WorkspaceSummary[]> {
    await this.readyPromise;
    if (this.mock) return await this.mock("workspace.list", {}, this.emitBound) as WorkspaceSummary[];
    return this.fetchJson("/api/v1/workspaces", "GET");
  }

  async createWorkspace(name: string): Promise<WorkspaceSummary> {
    await this.readyPromise;
    if (this.mock) return await this.mock("workspace.create", { name }, this.emitBound) as WorkspaceSummary;
    return this.fetchJson("/api/v1/workspaces", "POST", { name });
  }

  async renameWorkspace(workspaceId: string, name: string): Promise<WorkspaceSummary> {
    if (this.mock) return await this.mock("workspace.rename", { workspaceId, name }, this.emitBound) as WorkspaceSummary;
    return this.fetchJson(`/api/v1/workspaces/${encodeURIComponent(workspaceId)}`, "PATCH", { name });
  }

  async deleteWorkspace(workspaceId: string): Promise<void> {
    if (this.mock) { await this.mock("workspace.delete", { workspaceId }, this.emitBound); return; }
    await this.fetchJson(`/api/v1/workspaces/${encodeURIComponent(workspaceId)}`, "DELETE");
  }

  async openWorkspace(workspaceId: string): Promise<WorkspaceOpenResponse> {
    await this.readyPromise;
    this.closing = false;
    this.workspaceId = workspaceId;
    this.setState("connecting");
    const response = this.mock
      ? await this.mock("workspace.open", { workspaceId, clientId: this.browserClientId }, this.emitBound) as WorkspaceOpenResponse
      : await this.fetchJson<WorkspaceOpenResponse>(`/api/v1/workspaces/${encodeURIComponent(workspaceId)}/open`,
        "POST", { clientId: this.browserClientId });
    if (!this.mock) await this.connectEvents();
    this.setState("ready");
    return response;
  }

  async resolveWorkspaceRecovery(decision: "restore" | "discard"): Promise<WorkspaceOpenResponse> {
    if (!this.workspaceId) throw new Error("尚未选择工作空间");
    if (this.mock) return await this.mock("workspace.recovery", { decision }, this.emitBound) as WorkspaceOpenResponse;
    return this.fetchJson(`/api/v1/workspaces/${encodeURIComponent(this.workspaceId)}/recovery`, "POST",
      { decision });
  }

  async closeWorkspace(): Promise<void> {
    const id = this.workspaceId;
    this.closing = true;
    this.socketSequence++;
    const socket = this.socket; this.socket = undefined;
    if (socket && socket.readyState < WebSocket.CLOSING) socket.close(1000, "workspace closed");
    if (id && !this.mock) await this.fetchJson(`/api/v1/workspaces/${encodeURIComponent(id)}/close`, "POST", {});
    this.workspaceId = ""; this.closing = false; this.setState("offline");
  }

  async finalizeWorkspace(): Promise<void> {
    if (!this.workspaceId) return;
    if (this.mock) { await this.mock("workspace.finalize", {}, this.emitBound); return; }
    await this.fetchJson(`/api/v1/workspaces/${encodeURIComponent(this.workspaceId)}/finalize`, "POST", {});
  }

  dispose(): void {
    this.closing = true;
    if (this.reconnectTimer !== undefined) window.clearTimeout(this.reconnectTimer);
    this.reconnectTimer = undefined; this.socketSequence++;
    const socket = this.socket; this.socket = undefined;
    if (socket && socket.readyState < WebSocket.CLOSING) socket.close(1000, "client disposed");
    window.removeEventListener("online", this.resumeHealthCheck);
    window.removeEventListener("pageshow", this.resumeHealthCheck);
    document.removeEventListener("visibilitychange", this.visibilityChanged);
    const error = new Error("事件通道已关闭"); this.rejectProbe(error);
    for (const waiter of this.readyWaiters) { window.clearTimeout(waiter.timer); waiter.reject(error); }
    this.readyWaiters.clear(); this.setState("offline");
  }

  async ensureOperational(timeoutMs = 30_000): Promise<void> {
    await this.readyPromise;
    if (this.mock) return;
    if (!this.workspaceId) throw new Error("尚未选择工作空间");
    if (this.currentState === "ready") {
      try { await this.probe(); return; } catch { /* reconnect below */ }
    }
    this.startReconnect(); await this.waitUntilReady(timeoutMs); await this.probe();
  }

  async request<T>(type: string, payload: unknown = {}, timeoutMs = 30_000, signal?: AbortSignal): Promise<T> {
    await this.readyPromise;
    const body = (payload ?? {}) as Record<string, unknown>;
    if (this.mock) return await this.mock(type, body, this.emitBound) as T;
    const route = this.route(type, body);
    try {
      const result = await this.fetchJson<T>(route.path, route.method, route.body, timeoutMs, true, false, signal);
      return result;
    } catch (error) {
      const code = (error as RpcError).code;
      if ((code === "WORKSPACE_NOT_OPEN" || code === "EVENT_CHANNEL_REQUIRED") && this.workspaceId) this.startReconnect();
      throw error;
    }
  }

  async streamObjectDdl(payload: Record<string, unknown>, onEvent: (event: ObjectDdlStreamEvent) => void,
                        signal?: AbortSignal): Promise<void> {
    await this.readyPromise;
    if (this.mock) {
      const result = await this.mock("metadata.objectDdlStream", payload, this.emitBound) as
        { events?: ObjectDdlStreamEvent[] } | ObjectDdlStreamEvent[];
      const events = Array.isArray(result) ? result : result.events ?? [];
      for (const event of events) { if (signal?.aborted) throw new DOMException("Aborted", "AbortError"); onEvent(event); }
      return;
    }
    if (!this.workspaceId) throw new Error("尚未选择工作空间");
    const response = await fetch(`/api/v1/workspaces/${this.workspaceId}/metadata/object-ddl-stream`, {
      method: "POST", credentials: "same-origin", cache: "no-store", signal,
      headers: { "Content-Type": "application/json", "X-DBStudio-Client-Id": this.browserClientId },
      body: JSON.stringify(payload),
    });
    if (!response.ok || !response.body) {
      const failure = await response.json().catch(() => ({})) as RpcError;
      throw Object.assign(new Error(failure.message || `对象 DDL 请求失败（${response.status}）`), failure);
    }
    const reader = response.body.getReader(); const decoder = new TextDecoder(); let pending = "";
    while (true) {
      const { value, done } = await reader.read();
      pending += decoder.decode(value, { stream: !done });
      const lines = pending.split("\n"); pending = lines.pop() ?? "";
      for (const line of lines) if (line.trim()) onEvent(JSON.parse(line) as ObjectDdlStreamEvent);
      if (done) break;
    }
    if (pending.trim()) onEvent(JSON.parse(pending) as ObjectDdlStreamEvent);
  }

  on(type: string, listener: EventListener): () => void {
    const group = this.listeners.get(type) ?? new Set<EventListener>();
    group.add(listener); this.listeners.set(type, group); return () => group.delete(listener);
  }

  async uploadCsv(file: File): Promise<{ uploadId: string; name: string; delimiter: string }> {
    await this.ensureOperational();
    const data = new FormData(); data.append("file", file, file.name);
    return this.fetchJson(`/api/v1/workspaces/${this.workspaceId}/csv/uploads`, "POST", data, 120_000);
  }

  async uploadResultLargeValue(editorId: string, executionId: string, resultIndex: number,
                               columnIndex: number, file: File): Promise<{ token: string; size: number }> {
    await this.ensureOperational();
    if (this.mock) return await this.mock("query.uploadLargeValue",
      { editorId, executionId, resultIndex, columnIndex, file }, this.emitBound) as { token: string; size: number };
    const data = new FormData(); data.append("file", file, file.name);
    const query = new URLSearchParams({ executionId, columnIndex: String(columnIndex) });
    return this.fetchJson(`/api/v1/workspaces/${this.workspaceId}/editors/${encodeURIComponent(editorId)}`
      + `/results/${resultIndex}/large-values?${query}`, "POST", data, 120_000);
  }

  async cloneResultLargeValues(editorId: string, executionId: string, resultIndex: number,
                               sources: Array<{ cloneId: string; columnIndex: number;
                                 source: { kind: "row"; rowId: string }
                                   | { kind: "draft"; token: string } }>):
    Promise<{ values: Array<{ cloneId: string; columnIndex: number; token: string;
      size: number; typeFamily: string }> }> {
    return await this.request("query.cloneLargeValues", {
      editorId, executionId, resultIndex, sources
    }, 120_000);
  }

  async downloadResultLargeValue(editorId: string, executionId: string, resultIndex: number,
                                 rowId: string, columnIndex: number, filename: string): Promise<void> {
    await this.ensureOperational();
    if (this.mock) { await this.mock("query.downloadLargeValue",
      { editorId, executionId, resultIndex, rowId, columnIndex }, this.emitBound); return; }
    const query = new URLSearchParams({ executionId });
    const blob = await this.fetchBlob(`/api/v1/workspaces/${this.workspaceId}/editors/${encodeURIComponent(editorId)}`
      + `/results/${resultIndex}/large-values/${encodeURIComponent(rowId)}/${columnIndex}?${query}`, "GET", undefined, 120_000);
    downloadBlob(blob, filename);
  }

  async readResultLargeValue(editorId: string, executionId: string, resultIndex: number,
                             rowId: string, columnIndex: number): Promise<Blob> {
    await this.ensureOperational();
    if (this.mock) return await this.mock("query.readLargeValue",
      { editorId, executionId, resultIndex, rowId, columnIndex }, this.emitBound) as Blob;
    const query = new URLSearchParams({ executionId });
    return this.fetchBlob(`/api/v1/workspaces/${this.workspaceId}/editors/${encodeURIComponent(editorId)}`
      + `/results/${resultIndex}/large-values/${encodeURIComponent(rowId)}/${columnIndex}?${query}`,
    "GET", undefined, 120_000);
  }

  async deleteResultLargeValueDraft(editorId: string, executionId: string, resultIndex: number,
                                    columnIndex: number, token: string): Promise<void> {
    await this.ensureOperational();
    if (this.mock) { await this.mock("query.deleteLargeValueDraft",
      { editorId, executionId, resultIndex, columnIndex, token }, this.emitBound); return; }
    const query = new URLSearchParams({ executionId, columnIndex: String(columnIndex) });
    await this.fetchJson(`/api/v1/workspaces/${this.workspaceId}/editors/${encodeURIComponent(editorId)}`
      + `/results/${resultIndex}/large-value-drafts/${encodeURIComponent(token)}?${query}`, "DELETE");
  }

  async previewConnectionWorkbook(file: File, credentialsFile?: File): Promise<ConnectionImportPreview> {
    await this.ensureOperational();
    if (this.mock) {
      return await this.mock("connection.import.preview", { file, credentialsFile }, this.emitBound) as ConnectionImportPreview;
    }
    const data = new FormData(); data.append("file", file, file.name);
    if (credentialsFile) data.append("credentialsFile", credentialsFile, credentialsFile.name);
    return this.fetchJson(`/api/v1/workspaces/${this.workspaceId}/connection-imports/preview`,
      "POST", data, 120_000);
  }

  async downloadConnectionTemplate(): Promise<void> {
    await this.ensureOperational();
    if (this.mock) {
      await this.mock("connection.import.template", {}, this.emitBound); return;
    }
    const blob = await this.fetchBlob("/api/v1/connections/import-template", "GET");
    downloadBlob(blob, "dbstudio-connection-template.xlsx");
  }

  async exportConnections(scope: "all" | "selected", profileIds: string[]): Promise<void> {
    await this.ensureOperational();
    if (this.mock) {
      await this.mock("connection.export", { scope, profileIds }, this.emitBound); return;
    }
    const blob = await this.fetchBlob(`/api/v1/workspaces/${this.workspaceId}/connection-exports`,
      "POST", { scope, profileIds }, 120_000);
    downloadBlob(blob, `dbstudio-connections-${new Date().toISOString().slice(0, 10)}.xlsx`);
  }

  async saveEditorDraft(editorId: string, payload: Record<string, unknown>, keepalive = false): Promise<void> {
    if (!this.workspaceId) return;
    if (this.mock) { await this.mock("editor.draft", { ...payload, editorId }, this.emitBound); return; }
    await this.fetchJson(`/api/v1/workspaces/${this.workspaceId}/editors/${encodeURIComponent(editorId)}/draft`,
      "PUT", payload, 30_000, true, keepalive);
  }

  async startResultExportTask(request: ResultExportRequest): Promise<ResultExportTaskStartResponse> {
    await this.ensureOperational();
    if (this.mock) {
      const mocked = await this.mock("result.export", { ...request }, this.emitBound) as Partial<ResultExportTaskStartResponse> | undefined;
      const multi = (request.targets?.length ?? 1) > 1;
      const excelWorkbookCount = request.format === "excel" && request.targets?.length
        ? new Set(request.targets.map((item) => item.workbookIndex ?? 0)).size
        : 1;
      const prefix = request.scope === "full"
        ? (multi ? "dbstudio-full-results" : "dbstudio-full-result")
        : (multi ? "dbstudio-results" : "dbstudio-result");
      const extension = (multi && request.format === "csv") || excelWorkbookCount > 1
        ? "zip"
        : request.format === "excel" ? "xlsx" : request.format === "sql" ? "sql" : "csv";
      return {
        taskId: mocked?.taskId || `mock-export-${Date.now()}`,
        filename: mocked?.filename || `${prefix}.${extension}`,
        format: request.format,
        scope: request.scope,
        connectionName: mocked?.connectionName || "",
        targetCount: request.targets?.length ?? 1,
        startedAt: Date.now()
      };
    }
    const body = { ...request, clientId: this.browserClientId };
    return this.fetchJson<ResultExportTaskStartResponse>(
      `/api/v1/workspaces/${this.workspaceId}/result-exports/tasks`, "POST", body, 30_000
    );
  }

  async cancelResultExportTask(taskId: string): Promise<{ taskId: string; cancelled: boolean }> {
    await this.ensureOperational();
    if (this.mock) {
      await this.mock("result.exportCancel", { taskId }, this.emitBound);
      return { taskId, cancelled: true };
    }
    return this.fetchJson<{ taskId: string; cancelled: boolean }>(
      `/api/v1/workspaces/${this.workspaceId}/result-exports/tasks/${encodeURIComponent(taskId)}`,
      "DELETE", undefined, 15_000
    );
  }

  triggerExportFileDownload(downloadUrl: string, filename: string): void {
    if (this.mock) return;
    const separator = downloadUrl.includes("?") ? "&" : "?";
    const url = `${downloadUrl}${separator}clientId=${encodeURIComponent(this.browserClientId)}`;
    const anchor = document.createElement("a");
    anchor.href = url;
    anchor.download = filename;
    anchor.style.display = "none";
    document.body.append(anchor);
    anchor.click();
    anchor.remove();
  }

  async downloadResultExport(request: ResultExportRequest): Promise<void> {
    await this.ensureOperational();
    if (this.mock) {
      await this.mock("result.export", { ...request }, this.emitBound);
      return;
    }
    const body = { ...request, clientId: this.browserClientId };
    const { blob, filename } = await this.fetchBlobWithDisposition(
      `/api/v1/workspaces/${this.workspaceId}/result-exports`, "POST", body, 120_000
    );
    const multi = (request.targets?.length ?? 1) > 1;
    const excelWorkbookCount = request.format === "excel" && request.targets?.length
      ? new Set(request.targets.map((item) => item.workbookIndex ?? 0)).size
      : 1;
    const prefix = request.scope === "full"
      ? (multi ? "dbstudio-full-results" : "dbstudio-full-result")
      : (multi ? "dbstudio-results" : "dbstudio-result");
    const extension = (multi && request.format === "csv") || excelWorkbookCount > 1
      ? "zip"
      : request.format === "excel" ? "xlsx" : request.format === "sql" ? "sql" : "csv";
    downloadBlob(blob, filename || `${prefix}.${extension}`);
  }

  private async initializeAuthentication(): Promise<void> {
    const fragment = new URLSearchParams(window.location.hash.replace(/^#/, ""));
    const token = fragment.get("token");
    if (token) {
      await this.fetchJson("/api/v1/auth/exchange", "POST", { token }, 15_000, false);
      window.history.replaceState(null, "", `${window.location.pathname}${window.location.search}`);
    }
    this.setState("offline");
  }

  private connectEvents(): Promise<void> {
    return new Promise((resolve, reject) => {
      const sequence = ++this.socketSequence;
      const protocol = window.location.protocol === "https:" ? "wss" : "ws";
      const socket = new WebSocket(`${protocol}://${window.location.host}/api/v1/events?workspaceId=${encodeURIComponent(this.workspaceId)}&clientId=${encodeURIComponent(this.browserClientId)}`);
      const previous = this.socket; this.socket = socket;
      if (previous && previous !== socket && previous.readyState < WebSocket.CLOSING) previous.close(1000, "replaced");
      let opened = false, settled = false;
      const fail = (error: Error): void => { if (!settled) { settled = true; reject(error); } };
      const timer = window.setTimeout(() => {
        if (sequence !== this.socketSequence) return;
        fail(new Error("事件连接就绪超时"));
        if (socket.readyState < WebSocket.CLOSING) socket.close(4000, "ready timeout");
      }, 10_000);
      socket.onopen = () => { opened = true; };
      socket.onmessage = (event) => {
        if (sequence !== this.socketSequence) return;
        try {
          const message = JSON.parse(String(event.data)) as { version: number; type: string; payload?: unknown };
          if (message.version !== 1 || !message.type) return;
          if (message.type === "workspace.ready" && !settled) {
            settled = true; window.clearTimeout(timer); this.reconnectAttempt = 0; resolve();
          }
          if (message.type === "workspace.pong") this.resolveProbe();
          this.emit(message.type, message.payload);
        } catch { /* malformed local event */ }
      };
      socket.onerror = () => { /* close owns retry */ };
      socket.onclose = () => {
        window.clearTimeout(timer);
        if (sequence !== this.socketSequence) return;
        this.socket = undefined; this.rejectProbe(new Error("事件通道已断开"));
        if (!opened || !settled) fail(new Error("事件连接建立失败"));
        if (!this.closing && this.workspaceId) this.startReconnect();
      };
    });
  }

  private startReconnect(): void {
    if (this.closing || !this.workspaceId || this.reconnectTimer !== undefined || this.reconnectPromise) return;
    this.setState("reconnecting");
    const delay = Math.min(5_000, 250 * 2 ** this.reconnectAttempt++);
    this.reconnectTimer = window.setTimeout(() => {
      this.reconnectTimer = undefined;
      this.reconnectPromise = this.reconnect().finally(() => { this.reconnectPromise = undefined; });
      void this.reconnectPromise.catch(() => this.startReconnect());
    }, delay);
  }

  private async reconnect(): Promise<void> {
    const id = this.workspaceId;
    await this.fetchJson(`/api/v1/workspaces/${encodeURIComponent(id)}/open`, "POST", {
      clientId: this.browserClientId, reconnect: true
    });
    if (id !== this.workspaceId) return;
    await this.connectEvents(); this.setState("ready");
  }

  private probe(): Promise<void> {
    if (this.mock) return Promise.resolve();
    if (this.probePromise) return this.probePromise;
    const socket = this.socket;
    if (!socket || socket.readyState !== WebSocket.OPEN) return Promise.reject(new Error("事件通道尚未连接"));
    this.probePromise = new Promise<void>((resolve, reject) => {
      this.probeResolve = resolve; this.probeReject = reject;
      this.probeDeadline = window.setTimeout(() => {
        this.probeDeadline = undefined; this.rejectProbe(new Error("事件通道心跳超时"));
        if (socket === this.socket && socket.readyState < WebSocket.CLOSING) socket.close(4002, "probe timeout");
      }, RpcClient.PROBE_TIMEOUT_MS);
      try { socket.send("ping"); } catch { this.rejectProbe(new Error("事件通道心跳发送失败")); }
    }).finally(() => { this.probePromise = undefined; });
    return this.probePromise;
  }

  private resolveProbe(): void {
    if (this.probeDeadline !== undefined) window.clearTimeout(this.probeDeadline);
    this.probeDeadline = undefined;
    const resolve = this.probeResolve; this.probeResolve = undefined; this.probeReject = undefined; resolve?.();
  }
  private rejectProbe(error: Error): void {
    if (this.probeDeadline !== undefined) window.clearTimeout(this.probeDeadline);
    this.probeDeadline = undefined;
    const reject = this.probeReject; this.probeResolve = undefined; this.probeReject = undefined; reject?.(error);
  }
  private waitUntilReady(timeoutMs: number): Promise<void> {
    if (this.currentState === "ready") return Promise.resolve();
    return new Promise<void>((resolve, reject) => {
      const waiter = { resolve, reject, timer: 0 };
      waiter.timer = window.setTimeout(() => {
        this.readyWaiters.delete(waiter); this.setState("offline"); reject(new Error("等待事件通道恢复超时"));
      }, timeoutMs); this.readyWaiters.add(waiter);
    });
  }
  private setState(state: TransportState): void {
    if (this.currentState === state) return;
    this.currentState = state; this.emit("transport.state", { state });
    if (state !== "ready") return;
    for (const waiter of this.readyWaiters) { window.clearTimeout(waiter.timer); waiter.resolve(); }
    this.readyWaiters.clear();
  }
  private readonly resumeHealthCheck = (): void => {
    if (document.visibilityState === "hidden" || this.mock || !this.workspaceId) return;
    void this.ensureOperational().catch(() => this.startReconnect());
  };
  private readonly visibilityChanged = (): void => {
    if (document.visibilityState !== "hidden") this.resumeHealthCheck();
  };
  private readonly emitBound = (type: string, payload: unknown): void => this.emit(type, payload);
  private emit(type: string, payload: unknown): void {
    this.listeners.get(type)?.forEach((listener) => listener(payload));
    this.listeners.get("*")?.forEach((listener) => listener({ version: 1, type, payload }));
  }

  private route(type: string, body: Record<string, unknown>): { path: string; method: string; body?: unknown } {
    if (!this.workspaceId && ![
      "settings.get", "settings.update",
      "history.list", "history.search", "history.detail", "history.filters", "history.delete", "history.clear",
      "mcp.config.get", "mcp.config.update", "mcp.token.reveal", "mcp.token.rotate",
      "mcp.sessions.list", "mcp.sessions.remove", "mcp.sessions.clear"
    ].includes(type)) {
      throw new Error("尚未选择工作空间");
    }
    const ws = `/api/v1/workspaces/${this.workspaceId}`;
    const editorId = encodeURIComponent(String(body.editorId ?? ""));
    if (type.startsWith("files.")) {
      const operation = type.slice(6);
      if (!["folderColors", "setFolderColor", "directoryRoots", "browseDirectories", "browseFiles", "validateRoot", "roots", "recent", "configure", "remove", "list", "read", "save", "create", "trash", "move", "tasks", "resume"].includes(operation)) throw new Error("未知文件操作");
      return { path: `${ws}/files/${operation}`, method: "POST", body };
    }
    switch (type) {
      case "app.bootstrap": return { path: `/api/v1/bootstrap?workspaceId=${this.workspaceId}`, method: "GET" };
      case "connection.test": return { path: "/api/v1/connections/test", method: "POST", body };
      case "connection.catalog": return { path: "/api/v1/connections/catalog", method: "GET" };
      case "connection.system.create": return { path: "/api/v1/connection-systems", method: "POST", body };
      case "connection.system.update": return { path: `/api/v1/connection-systems/${encodeURIComponent(String(body.id ?? ""))}`, method: "PUT", body };
      case "connection.system.delete": return { path: `/api/v1/connection-systems/${encodeURIComponent(String(body.id ?? ""))}`, method: "DELETE" };
      case "connection.environment.create": return { path: "/api/v1/connection-environments", method: "POST", body };
      case "connection.environment.update": return { path: `/api/v1/connection-environments/${encodeURIComponent(String(body.id ?? ""))}`, method: "PUT", body };
      case "connection.environment.delete": return { path: `/api/v1/connection-environments/${encodeURIComponent(String(body.id ?? ""))}`, method: "DELETE" };
      case "connection.profile.create": return { path: `${ws}/connection-profiles`, method: "POST", body };
      case "connection.profile.update": return { path: `${ws}/connection-profiles/${encodeURIComponent(String(body.id ?? ""))}`, method: "PUT", body };
      case "connection.profile.move": return { path: `${ws}/connection-profiles/${encodeURIComponent(String(body.id ?? ""))}/location`, method: "PUT", body };
      case "connection.profile.clone": return { path: `${ws}/connection-profiles/${encodeURIComponent(String(body.id ?? ""))}/clone`, method: "POST" };
      case "connection.profile.delete": return { path: `${ws}/connection-profiles/${encodeURIComponent(String(body.id ?? ""))}`, method: "DELETE" };
      case "connection.import.commit": return { path: `${ws}/connection-imports`, method: "POST", body };
      case "metadata.children": return { path: `${ws}/metadata/children`, method: "POST", body };
      case "metadata.completionNamespaces": return { path: `${ws}/metadata/completion-namespaces`, method: "POST", body };
      case "metadata.completionSnapshot": return { path: `${ws}/metadata/completion-snapshot`, method: "POST", body };
      case "metadata.definition": return { path: `${ws}/metadata/definition`, method: "POST", body };
      case "metadata.objectSection": return { path: `${ws}/metadata/object-section`, method: "POST", body };
      case "metadata.generateQuery": return { path: `${ws}/metadata/query`, method: "POST", body };
      case "editor.create": return { path: `${ws}/editors`, method: "POST", body };
      case "editor.bind": return { path: `${ws}/editors/${editorId}/connection`, method: "PUT", body };
      case "editor.unbind": return { path: `${ws}/editors/${editorId}/connection?transactionAction=${encodeURIComponent(String(body.transactionAction ?? ""))}`, method: "DELETE" };
      case "editor.close": return { path: `${ws}/editors/${editorId}/close`, method: "POST", body };
      case "editor.draft": return { path: `${ws}/editors/${editorId}/draft`, method: "PUT", body };
      case "query.execute": return { path: `${ws}/editors/${editorId}/executions`, method: "POST", body };
      case "query.explain": return { path: `${ws}/editors/${editorId}/explain`, method: "POST", body };
      case "query.closeResult": return {
        path: `${ws}/editors/${editorId}/executions/${encodeURIComponent(String(body.executionId ?? ""))}`,
        method: "DELETE", body: undefined
      };
      case "query.fetchRows": return { path: `${ws}/editors/${editorId}/results/${encodeURIComponent(String(body.resultIndex ?? 0))}/page`, method: "POST", body };
      case "query.loadAll": return { path: `${ws}/editors/${editorId}/results/${encodeURIComponent(String(body.resultIndex ?? 0))}/load-all`, method: "POST", body };
      case "query.applyChanges": return {
        path: `${ws}/editors/${editorId}/results/${encodeURIComponent(String(body.resultIndex ?? 0))}/changes`,
        method: "POST", body
      };
      case "query.previewChanges": return {
        path: `${ws}/editors/${editorId}/results/${encodeURIComponent(String(body.resultIndex ?? 0))}/changes/preview`,
        method: "POST", body
      };
      case "query.cloneLargeValues": return {
        path: `${ws}/editors/${editorId}/results/${encodeURIComponent(String(body.resultIndex ?? 0))}/large-value-clones`,
        method: "POST", body
      };
      case "query.cancel": {
        const executionId = String(body.executionId ?? "");
        if (!executionId) throw new Error("尚未取得当前执行编号");
        const suffix = body.force ? "?force=true" : "";
        return { path: `${ws}/executions/${encodeURIComponent(executionId)}${suffix}`, method: "DELETE" };
      }
      case "jvm.metrics": return { path: "/api/v1/jvm/metrics", method: "GET" };
      case "jvm.gc": return { path: "/api/v1/jvm/gc", method: "POST", body: {} };
      case "jdbc.connections.list": return { path: "/api/v1/jdbc-connections", method: "GET" };
      case "jdbc.connections.executions": return {
        path: `/api/v1/jdbc-connections/${encodeURIComponent(String(body.slotId ?? ""))}/executions`, method: "GET"
      };
      case "jdbc.connections.execution": return {
        path: `/api/v1/jdbc-connections/${encodeURIComponent(String(body.slotId ?? ""))}/executions/${encodeURIComponent(String(body.executionId ?? ""))}`,
        method: "GET"
      };
      case "jdbc.connections.probe": return {
        path: `/api/v1/jdbc-connections/${encodeURIComponent(String(body.slotId ?? ""))}/probe`,
        method: "POST", body: { stateVersion: body.stateVersion }
      };
      case "jdbc.connections.abort": return {
        path: `/api/v1/jdbc-connections/${encodeURIComponent(String(body.slotId ?? ""))}/abort`,
        method: "POST", body: { stateVersion: body.stateVersion }
      };
      case "jdbc.connections.cleanup": return { path: "/api/v1/jdbc-connections/expired", method: "DELETE" };
      case "transaction.commit": return { path: `${ws}/editors/${editorId}/transaction/commit`, method: "POST", body: {} };
      case "transaction.rollback": return { path: `${ws}/editors/${editorId}/transaction/rollback`, method: "POST", body: {} };
      case "sql.format": return { path: `${ws}/sql/format`, method: "POST", body };
      case "sql.compact": return { path: `${ws}/sql/compact`, method: "POST", body };
      case "sql.diagnostics": return { path: `${ws}/sql/diagnostics`, method: "POST", body };
      case "sql.complete": return { path: `${ws}/sql/completions?prefix=${encodeURIComponent(String(body.prefix ?? ""))}&editorId=${editorId}`, method: "GET" };
      case "history.search": {
        const params = new URLSearchParams();
        for (const key of ["keyword", "category", "status", "from", "to", "systemId", "environmentId", "profileId", "sortBy", "sortDir", "page", "pageSize"]) {
          if (body[key] != null && body[key] !== "") params.set(key, String(body[key]));
        }
        return { path: `/api/v1/history/search?${params}`, method: "GET" };
      }
      case "history.detail": return { path: `/api/v1/history/${encodeURIComponent(String(body.id))}`, method: "GET" };
      case "history.delete": return { path: `/api/v1/history/${encodeURIComponent(String(body.id))}`, method: "DELETE" };
      case "history.clear": return { path: "/api/v1/history", method: "DELETE" };
      case "history.filters": return { path: "/api/v1/history/filters", method: "GET" };
      case "history.list": return { path: `/api/v1/history?limit=${encodeURIComponent(String(body.limit ?? 200))}`, method: "GET" };
      case "settings.get": return { path: "/api/v1/settings", method: "GET" };
      case "settings.update": return { path: "/api/v1/settings", method: "PUT", body };
      case "mcp.config.get": return { path: "/api/v1/mcp/config", method: "GET" };
      case "mcp.config.update": return { path: "/api/v1/mcp/config", method: "PUT", body };
      case "mcp.token.reveal": return { path: "/api/v1/mcp/token/reveal", method: "POST", body: {} };
      case "mcp.token.rotate": return { path: "/api/v1/mcp/token/rotate", method: "POST", body: {} };
      case "mcp.sessions.list": return { path: "/api/v1/mcp/sessions", method: "GET" };
      case "mcp.sessions.remove": return {
        path: `/api/v1/mcp/sessions/${encodeURIComponent(String(body.sessionId ?? ""))}`, method: "DELETE"
      };
      case "mcp.sessions.clear": return { path: "/api/v1/mcp/sessions", method: "DELETE" };
      case "mcp.editorContextReply": return { path: `${ws}/mcp/editor-context`, method: "POST", body };
      case "mcp.editorOpenReply": return { path: `${ws}/mcp/editor-open-result`, method: "POST", body };
      case "csv.preview": return { path: `${ws}/csv/preview`, method: "POST", body };
      case "csv.import": return { path: `${ws}/csv/imports`, method: "POST", body };
      case "app.closeDecision": return body.allow
        ? { path: "/api/v1/shutdown", method: "POST", body: {} }
        : { path: `${ws}/open`, method: "POST", body: { clientId: this.browserClientId } };
      default: throw new Error(`尚未实现的本地 API：${type}`);
    }
  }

  private async fetchJson<T>(path: string, method: string, body?: unknown, timeoutMs = 30_000,
                             _authenticated = true, keepalive = false, externalSignal?: AbortSignal): Promise<T> {
    if (externalSignal?.aborted) throw new DOMException("Aborted", "AbortError");
    const controller = new AbortController();
    let timedOut = false;
    const timer = window.setTimeout(() => { timedOut = true; controller.abort(); }, timeoutMs);
    const onExternalAbort = (): void => controller.abort();
    externalSignal?.addEventListener("abort", onExternalAbort, { once: true });
    try {
      const multipart = body instanceof FormData;
      const headers: Record<string, string> = {};
      if (!multipart && body !== undefined) headers["Content-Type"] = "application/json";
      if (this.workspaceId) headers["X-DBStudio-Client-Id"] = this.browserClientId;
      const response = await fetch(path, { method, credentials: "same-origin", cache: "no-store", headers, keepalive,
        body: method === "GET" || body === undefined ? undefined : multipart ? body : JSON.stringify(body), signal: controller.signal });
      const data = response.status === 204 ? {} : await response.json().catch(() => ({}));
      if (!response.ok) {
        const failure = data as RpcError;
        const error = new Error(failure.message || `本地 API 请求失败（${response.status}）`);
        Object.assign(error, { code: failure.code, details: failure.details, requestId: failure.requestId }); throw error;
      }
      return data as T;
    } catch (error) {
      if (error instanceof DOMException && error.name === "AbortError") {
        if (timedOut && !externalSignal?.aborted) throw new Error(`请求超时：${path}`);
        throw error;
      }
      throw error;
    } finally {
      window.clearTimeout(timer);
      externalSignal?.removeEventListener("abort", onExternalAbort);
    }
  }

  private async fetchBlob(path: string, method: string, body?: unknown, timeoutMs = 30_000): Promise<Blob> {
    const result = await this.fetchBlobWithDisposition(path, method, body, timeoutMs);
    return result.blob;
  }

  private async fetchBlobWithDisposition(path: string, method: string, body?: unknown,
                                         timeoutMs = 30_000): Promise<{ blob: Blob; filename?: string }> {
    const controller = new AbortController(); const timer = window.setTimeout(() => controller.abort(), timeoutMs);
    try {
      const headers: Record<string, string> = {};
      if (body !== undefined) headers["Content-Type"] = "application/json";
      if (this.workspaceId) headers["X-DBStudio-Client-Id"] = this.browserClientId;
      const response = await fetch(path, { method, credentials: "same-origin", cache: "no-store", headers,
        body: method === "GET" || body === undefined ? undefined : JSON.stringify(body), signal: controller.signal });
      if (!response.ok) {
        const failure = await response.json().catch(() => ({})) as RpcError;
        const error = new Error(failure.message || `本地 API 请求失败（${response.status}）`);
        Object.assign(error, { code: failure.code, details: failure.details, requestId: failure.requestId });
        throw error;
      }
      const disposition = response.headers.get("content-disposition") || "";
      const matched = disposition.match(/filename="?([^";]+)"?/i);
      return { blob: await response.blob(), filename: matched?.[1]?.trim() || undefined };
    } catch (error) {
      if (error instanceof DOMException && error.name === "AbortError") throw new Error(`请求超时：${path}`);
      throw error;
    } finally { window.clearTimeout(timer); }
  }
}

function downloadBlob(blob: Blob, filename: string): void {
  const url = URL.createObjectURL(blob);
  const anchor = document.createElement("a");
  anchor.href = url; anchor.download = filename; anchor.style.display = "none";
  document.body.append(anchor); anchor.click(); anchor.remove();
  window.setTimeout(() => URL.revokeObjectURL(url), 0);
}

let mockHandler: MockRequestHandler | undefined;
if (import.meta.env.DEV && new URLSearchParams(window.location.search).has("mock")) {
  const module = await import("./mock"); mockHandler = module.developmentMockRequest;
}
if (import.meta.env.MODE === "test" && !mockHandler) mockHandler = async () => ({});
export const rpc = new RpcClient(mockHandler);
