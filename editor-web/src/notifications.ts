import { computed, ref } from "vue";

export type NotificationPriority = "transient" | "normal" | "important";
export type NotificationTone = "success" | "info" | "warning" | "error" | "running" | "neutral";
export type NotificationTimeGroupId = "recent" | "earlier_today" | "yesterday" | "earlier";
export type UnreadNotificationSeverity = "error" | "warning" | "info";

export interface NotificationAction {
  label: string;
  onClick: () => void;
  closeOnClick?: boolean;
  removeOnClick?: boolean;
  variant?: "primary" | "default" | "danger";
  disabled?: boolean;
}

export interface NotificationProgress {
  percent: number;
  indeterminate?: boolean;
  metricLeft?: string;
  metricRight?: string;
}

export interface NotificationRecord {
  id: string;
  title?: string;
  badge?: string;
  message: string;
  detail?: string;
  footnote?: string;
  elapsedText?: string;
  progress?: NotificationProgress;
  dismissible?: boolean;
  pinnedActive?: boolean;
  tone: NotificationTone;
  priority: NotificationPriority;
  persist: boolean;
  read: boolean;
  toastVisible: boolean;
  createdAt: number;
  updatedAt: number;
  count: number;
  durationMs: number;
  action?: NotificationAction;
  onClick?: () => void;
  onDismiss?: () => void;
  dismissOnToastClose?: boolean;
  source: "event" | "status";
  statusSnapshot?: string;
}

export interface PushNotificationOptions {
  id?: string;
  title?: string;
  badge?: string;
  message: string;
  detail?: string;
  footnote?: string;
  elapsedText?: string;
  progress?: NotificationProgress;
  dismissible?: boolean;
  pinnedActive?: boolean;
  tone?: NotificationTone;
  priority?: NotificationPriority;
  persist?: boolean;
  read?: boolean;
  toast?: boolean;
  durationMs?: number;
  dedupeKey?: string;
  action?: NotificationAction;
  onClick?: () => void;
  onDismiss?: () => void;
  dismissOnToastClose?: boolean;
}

export type NotificationHelperOptions = Omit<PushNotificationOptions, "message" | "tone">;

export interface StatusNotificationInput {
  id: string;
  label?: string;
  title?: string;
  badge?: string;
  message: string;
  detail?: string;
  footnote?: string;
  elapsedText?: string;
  progress?: NotificationProgress;
  pinnedActive?: boolean;
  tone: NotificationTone;
  updatedAt?: number;
  priority?: NotificationPriority;
  read?: boolean;
  toast?: boolean;
  durationMs?: number;
  dismissible?: boolean;
  dismissOnToastClose?: boolean;
  action?: NotificationAction;
  onClick?: () => void;
  onDismiss?: () => void;
}

export interface NotificationTimeGroup {
  id: NotificationTimeGroupId;
  label: string;
  items: NotificationRecord[];
}

interface InternalNotificationRecord extends NotificationRecord {
  seq: number;
  dedupeKey?: string;
}

interface ToastTimerState {
  timerId?: ReturnType<typeof globalThis.setTimeout>;
  startedAt: number;
  remainingMs: number;
  paused: boolean;
}

const MAX_VISIBLE_TOASTS = 3;
const MAX_PERSISTED_EVENTS = 50;
const TRANSIENT_DURATION_MS = 3_000;
const NORMAL_DURATION_MS = 5_000;
const TRANSIENT_DEDUPE_WINDOW_MS = 2_500;
const PERSISTED_DEDUPE_WINDOW_MS = 10_000;
const RECENT_GROUP_WINDOW_MS = 5 * 60 * 1_000;

const TIME_GROUP_ORDER: ReadonlyArray<{ id: NotificationTimeGroupId; label: string }> = [
  { id: "recent", label: "刚刚" },
  { id: "earlier_today", label: "今天较早" },
  { id: "yesterday", label: "昨天" },
  { id: "earlier", label: "更早" }
];

const records = ref<InternalNotificationRecord[]>([]);
const drawerOpen = ref(false);
const toastTimers = new Map<string, ToastTimerState>();
const dismissedStatusSnapshots = new Map<string, string>();
const managedSyncIds = new Set<string>();
let idCounter = 0;
let seqCounter = 0;

function compareNewestFirst(left: InternalNotificationRecord, right: InternalNotificationRecord): number {
  return right.updatedAt - left.updatedAt || right.seq - left.seq;
}

export const notificationRecords = computed<NotificationRecord[]>(() =>
  [...records.value].sort(compareNewestFirst)
);

export const drawerNotifications = computed<NotificationRecord[]>(() =>
  records.value.filter((record) => record.persist).sort(compareNewestFirst)
);

export const activeDrawerNotifications = computed<NotificationRecord[]>(() =>
  drawerNotifications.value.filter((record) => Boolean(record.pinnedActive))
);

export const historyDrawerNotifications = computed<NotificationRecord[]>(() =>
  drawerNotifications.value.filter((record) => !record.pinnedActive)
);

export const visibleToastNotifications = computed<NotificationRecord[]>(() =>
  records.value.filter((record) => record.toastVisible).sort(compareNewestFirst).slice(0, MAX_VISIBLE_TOASTS)
);

export const unreadNotificationCount = computed<number>(() =>
  drawerNotifications.value.reduce((count, record) => count + (record.read ? 0 : 1), 0)
);

export const highestUnreadNotificationSeverity = computed<UnreadNotificationSeverity | null>(() => {
  let hasWarning = false;
  let hasInfo = false;
  for (const record of drawerNotifications.value) {
    if (record.read) continue;
    if (record.tone === "error") return "error";
    if (record.tone === "warning") hasWarning = true;
    else hasInfo = true;
  }
  if (hasWarning) return "warning";
  if (hasInfo) return "info";
  return null;
});

export const notificationDrawerOpen = computed<boolean>(() => drawerOpen.value);

function clearToastTimer(id: string): void {
  const timer = toastTimers.get(id);
  if (timer?.timerId !== undefined) globalThis.clearTimeout(timer.timerId);
  toastTimers.delete(id);
}

function clearAllToastTimers(): void {
  for (const timer of toastTimers.values()) {
    if (timer.timerId !== undefined) globalThis.clearTimeout(timer.timerId);
  }
  toastTimers.clear();
}

function expireToast(id: string): void {
  clearToastTimer(id);
  const current = records.value.find((record) => record.id === id);
  if (!current) return;
  if (!current.persist) {
    records.value = records.value.filter((record) => record.id !== id);
    return;
  }
  records.value = records.value.map((record) =>
    record.id === id ? { ...record, toastVisible: false } : record
  );
}

function scheduleToastTimer(id: string, durationMs: number): void {
  clearToastTimer(id);
  if (durationMs <= 0) return;
  if (drawerOpen.value) {
    toastTimers.set(id, {
      timerId: undefined,
      startedAt: Date.now(),
      remainingMs: durationMs,
      paused: true
    });
    return;
  }
  const timerId = globalThis.setTimeout(() => expireToast(id), durationMs);
  toastTimers.set(id, {
    timerId,
    startedAt: Date.now(),
    remainingMs: durationMs,
    paused: false
  });
}

export function pauseToastTimer(id: string): void {
  const state = toastTimers.get(id);
  if (!state || state.paused) return;
  if (state.timerId !== undefined) globalThis.clearTimeout(state.timerId);
  const elapsed = Math.max(0, Date.now() - state.startedAt);
  state.remainingMs = Math.max(0, state.remainingMs - elapsed);
  state.timerId = undefined;
  state.paused = true;
}

export function resumeToastTimer(id: string): void {
  const state = toastTimers.get(id);
  if (!state || !state.paused || drawerOpen.value) return;
  if (state.remainingMs <= 0) {
    expireToast(id);
    return;
  }
  state.paused = false;
  state.startedAt = Date.now();
  state.timerId = globalThis.setTimeout(() => expireToast(id), state.remainingMs);
}

export function setNotificationDrawerOpen(open: boolean): void {
  if (drawerOpen.value === open) return;
  drawerOpen.value = open;
  if (open) {
    for (const id of toastTimers.keys()) pauseToastTimer(id);
    return;
  }
  for (const record of records.value) {
    if (record.toastVisible) resumeToastTimer(record.id);
  }
}

function enforceToastCapacity(): void {
  const visible = records.value.filter((record) => record.toastVisible).sort(compareNewestFirst);
  if (visible.length <= MAX_VISIBLE_TOASTS) return;
  const overflow = visible.slice(MAX_VISIBLE_TOASTS);
  const removeIds = new Set<string>();
  const hideIds = new Set<string>();
  for (const item of overflow) {
    clearToastTimer(item.id);
    if (!item.persist) removeIds.add(item.id);
    else hideIds.add(item.id);
  }
  records.value = records.value
    .filter((record) => !removeIds.has(record.id))
    .map((record) => (hideIds.has(record.id) ? { ...record, toastVisible: false } : record));
}

function enforcePersistedEventCap(): void {
  const persistedEvents = records.value.filter((record) => record.persist && record.source === "event");
  if (persistedEvents.length <= MAX_PERSISTED_EVENTS) return;
  const toRemoveCount = persistedEvents.length - MAX_PERSISTED_EVENTS;
  const readOldest = persistedEvents
    .filter((record) => record.read)
    .sort((left, right) => compareNewestFirst(right, left));
  const unreadOldest = persistedEvents
    .filter((record) => !record.read)
    .sort((left, right) => compareNewestFirst(right, left));
  const evictionIds = new Set(
    [...readOldest, ...unreadOldest].slice(0, toRemoveCount).map((record) => record.id)
  );
  for (const id of evictionIds) clearToastTimer(id);
  records.value = records.value.filter((record) => !evictionIds.has(record.id));
}

function defaultPriority(options: PushNotificationOptions, tone: NotificationTone): NotificationPriority {
  if (options.priority) return options.priority;
  if (tone === "error" || options.action || options.onClick) return "important";
  if (tone === "warning") return "normal";
  return "transient";
}

function defaultDurationMs(priority: NotificationPriority, explicit?: number): number {
  if (explicit !== undefined) return explicit;
  if (priority === "important") return 0;
  if (priority === "normal") return NORMAL_DURATION_MS;
  return TRANSIENT_DURATION_MS;
}

function defaultPersist(priority: NotificationPriority, options: PushNotificationOptions): boolean {
  if (options.persist !== undefined) return options.persist;
  if (priority === "transient") return Boolean(options.action || options.onClick);
  return true;
}

function defaultRead(priority: NotificationPriority, options: PushNotificationOptions): boolean {
  if (options.read !== undefined) return options.read;
  if (priority === "transient") return !(options.action || options.onClick);
  return false;
}

function nextId(): string {
  idCounter += 1;
  return `notif-${idCounter}`;
}

function push(options: PushNotificationOptions): string {
  const tone: NotificationTone = options.tone ?? "info";
  const priority = defaultPriority(options, tone);
  const persist = defaultPersist(priority, options);
  const read = defaultRead(priority, options);
  const toastVisible = options.toast ?? true;
  const durationMs = defaultDurationMs(priority, options.durationMs);
  const now = Date.now();
  const dedupeKey = options.dedupeKey ?? (options.title ? `${tone}|${options.title}|${options.message}` : `${tone}||${options.message}`);

  if (!persist && toastVisible && !options.id) {
    const duplicate = records.value.find((record) =>
      record.source === "event"
      && !record.persist
      && record.toastVisible
      && record.dedupeKey === dedupeKey
      && now - record.updatedAt <= TRANSIENT_DEDUPE_WINDOW_MS
    );
    if (duplicate) {
      seqCounter += 1;
      const merged: InternalNotificationRecord = {
        ...duplicate,
        count: duplicate.count + 1,
        updatedAt: now,
        seq: seqCounter,
        durationMs,
        action: options.action ?? duplicate.action,
        onClick: options.onClick ?? duplicate.onClick,
        onDismiss: options.onDismiss ?? duplicate.onDismiss
      };
      records.value = records.value.map((record) => (record.id === duplicate.id ? merged : record));
      scheduleToastTimer(duplicate.id, durationMs);
      return duplicate.id;
    }
  }

  if (persist && !options.id) {
    const duplicate = records.value.find((record) =>
      record.source === "event"
      && record.persist
      && record.dedupeKey === dedupeKey
      && now - record.updatedAt <= PERSISTED_DEDUPE_WINDOW_MS
    );
    if (duplicate) {
      seqCounter += 1;
      const nextToastVisible = toastVisible || duplicate.toastVisible;
      const merged: InternalNotificationRecord = {
        ...duplicate,
        count: duplicate.count + 1,
        updatedAt: now,
        seq: seqCounter,
        read,
        toastVisible: nextToastVisible,
        durationMs,
        detail: options.detail ?? duplicate.detail,
        footnote: options.footnote ?? duplicate.footnote,
        action: options.action ?? duplicate.action,
        onClick: options.onClick ?? duplicate.onClick,
        onDismiss: options.onDismiss ?? duplicate.onDismiss
      };
      records.value = records.value.map((record) => (record.id === duplicate.id ? merged : record));
      if (nextToastVisible) {
        scheduleToastTimer(duplicate.id, durationMs);
        enforceToastCapacity();
      }
      return duplicate.id;
    }
  }

  const id = options.id ?? nextId();
  const existing = records.value.find((record) => record.id === id);
  seqCounter += 1;
  const record: InternalNotificationRecord = {
    id,
    title: options.title,
    badge: options.badge,
    message: options.message,
    detail: options.detail,
    footnote: options.footnote,
    elapsedText: options.elapsedText,
    progress: options.progress,
    dismissible: options.dismissible ?? true,
    pinnedActive: options.pinnedActive ?? false,
    tone,
    priority,
    persist,
    read,
    toastVisible,
    createdAt: existing?.createdAt ?? now,
    updatedAt: now,
    count: existing ? existing.count + 1 : 1,
    durationMs,
    action: options.action,
    onClick: options.onClick,
    onDismiss: options.onDismiss,
    dismissOnToastClose: options.dismissOnToastClose,
    source: "event",
    dedupeKey,
    seq: seqCounter
  };

  records.value = [...records.value.filter((item) => item.id !== id), record];
  enforcePersistedEventCap();
  if (toastVisible) {
    scheduleToastTimer(id, durationMs);
    enforceToastCapacity();
  } else {
    clearToastTimer(id);
  }
  return id;
}

function buildStatusSnapshot(tone: NotificationTone, title: string | undefined, message: string,
                             pinnedActive?: boolean): string {
  return `${tone}|${pinnedActive ? "1" : "0"}|${title ?? ""}|${message}`;
}

function resolveStatusPolicy(input: StatusNotificationInput) {
  const tone = input.tone;
  if (input.id === "system:session") {
    return {
      priority: input.priority ?? (tone === "error" ? "important" : "normal"),
      read: input.read ?? (tone !== "error"),
      toastVisible: input.toast ?? false,
      durationMs: input.durationMs ?? 0,
      dismissOnToastClose: input.dismissOnToastClose ?? false
    };
  }
  if (input.id === "system:transaction") {
    return {
      priority: input.priority ?? "normal",
      read: input.read ?? true,
      toastVisible: input.toast ?? false,
      durationMs: input.durationMs ?? 0,
      dismissOnToastClose: input.dismissOnToastClose ?? false
    };
  }
  if (input.id === "system:upgrade") {
    return {
      priority: input.priority ?? "important",
      read: input.read ?? false,
      toastVisible: input.toast ?? true,
      durationMs: input.durationMs ?? 0,
      dismissOnToastClose: input.dismissOnToastClose ?? true
    };
  }
  if (tone === "error") {
    return {
      priority: input.priority ?? "important",
      read: input.read ?? false,
      toastVisible: input.toast ?? true,
      durationMs: input.durationMs ?? 0,
      dismissOnToastClose: input.dismissOnToastClose ?? false
    };
  }
  return {
    priority: input.priority ?? "normal",
    read: input.read ?? true,
    toastVisible: input.toast ?? false,
    durationMs: input.durationMs ?? 0,
    dismissOnToastClose: input.dismissOnToastClose ?? false
  };
}

function upsertStatus(input: StatusNotificationInput): void {
  const title = input.title ?? input.label;
  const snapshot = buildStatusSnapshot(input.tone, title, input.message, input.pinnedActive);
  if (dismissedStatusSnapshots.get(input.id) === snapshot) return;

  const existing = records.value.find((record) => record.id === input.id);
  const samePhase = existing && existing.source === "status"
    && existing.tone === input.tone
    && Boolean(existing.pinnedActive) === Boolean(input.pinnedActive);
  if (existing && existing.source === "status" && (existing.statusSnapshot === snapshot || (samePhase && input.pinnedActive))) {
    records.value = records.value.map((record) =>
      record.id === input.id
        ? {
            ...record,
            title,
            badge: input.badge,
            message: input.message,
            detail: input.detail,
            footnote: input.footnote,
            elapsedText: input.elapsedText,
            progress: input.progress,
            dismissible: input.dismissible ?? record.dismissible,
            pinnedActive: input.pinnedActive ?? record.pinnedActive,
            action: input.action,
            onClick: input.onClick,
            onDismiss: input.onDismiss,
            dismissOnToastClose: input.dismissOnToastClose ?? record.dismissOnToastClose,
            statusSnapshot: snapshot,
            updatedAt: input.updatedAt ?? Date.now()
          }
        : record
    );
    return;
  }

  dismissedStatusSnapshots.delete(input.id);
  const policy = resolveStatusPolicy(input);
  const now = Date.now();
  seqCounter += 1;
  const next: InternalNotificationRecord = {
    id: input.id,
    title,
    badge: input.badge,
    message: input.message,
    detail: input.detail,
    footnote: input.footnote,
    elapsedText: input.elapsedText,
    progress: input.progress,
    dismissible: input.dismissible ?? true,
    pinnedActive: input.pinnedActive ?? false,
    tone: input.tone,
    priority: policy.priority,
    persist: true,
    read: policy.read,
    toastVisible: policy.toastVisible,
    createdAt: existing?.createdAt ?? now,
    updatedAt: input.updatedAt ?? now,
    count: 1,
    durationMs: policy.durationMs,
    action: input.action,
    onClick: input.onClick,
    onDismiss: input.onDismiss,
    dismissOnToastClose: policy.dismissOnToastClose,
    source: "status",
    statusSnapshot: snapshot,
    seq: seqCounter
  };

  records.value = [...records.value.filter((record) => record.id !== input.id), next];
  if (next.toastVisible) {
    scheduleToastTimer(next.id, next.durationMs);
    enforceToastCapacity();
  } else {
    clearToastTimer(next.id);
  }
}

function syncStatuses(inputs: readonly StatusNotificationInput[]): void {
  const nextIds = new Set(inputs.map((item) => item.id));
  for (const prevId of managedSyncIds) {
    if (!nextIds.has(prevId)) {
      removeNotificationById(prevId);
      dismissedStatusSnapshots.delete(prevId);
    }
  }
  managedSyncIds.clear();
  for (const item of inputs) {
    managedSyncIds.add(item.id);
    upsertStatus(item);
  }
}

export function removeNotificationById(id: string): void {
  clearToastTimer(id);
  managedSyncIds.delete(id);
  dismissedStatusSnapshots.delete(id);
  records.value = records.value.filter((record) => record.id !== id);
}

export function dismissNotificationToast(id: string): void {
  clearToastTimer(id);
  const current = records.value.find((record) => record.id === id);
  if (!current) return;
  if (!current.persist || current.dismissOnToastClose) {
    if (current.source === "status" && current.statusSnapshot !== undefined) {
      dismissedStatusSnapshots.set(current.id, current.statusSnapshot);
    }
    records.value = records.value.filter((record) => record.id !== id);
    if (current.dismissOnToastClose) current.onDismiss?.();
    return;
  }
  records.value = records.value.map((record) =>
    record.id === id ? { ...record, toastVisible: false, read: true } : record
  );
}

export function dismissNotification(id: string): void {
  clearToastTimer(id);
  const current = records.value.find((record) => record.id === id);
  if (!current) return;
  if (current.source === "status" && current.statusSnapshot !== undefined) {
    dismissedStatusSnapshots.set(current.id, current.statusSnapshot);
  }
  records.value = records.value.filter((record) => record.id !== id);
  current.onDismiss?.();
}

export function markNotificationRead(id: string): void {
  const current = records.value.find((record) => record.id === id);
  if (!current || current.read) return;
  records.value = records.value.map((record) =>
    record.id === id ? { ...record, read: true } : record
  );
}

export function markAllNotificationsRead(): void {
  clearAllToastTimers();
  records.value = records.value
    .filter((record) => record.persist)
    .map((record) => ({ ...record, read: true, toastVisible: false }));
}

export function clearAllNotifications(): void {
  const kept: InternalNotificationRecord[] = [];
  const cleared: InternalNotificationRecord[] = [];
  for (const record of records.value) {
    if (record.pinnedActive || record.dismissible === false) {
      kept.push(record);
    } else {
      cleared.push(record);
    }
  }
  for (const record of cleared) {
    clearToastTimer(record.id);
  }
  records.value = kept;
  for (const record of cleared) {
    if (record.source === "status" && record.statusSnapshot !== undefined) {
      dismissedStatusSnapshots.set(record.id, record.statusSnapshot);
    }
    record.onDismiss?.();
  }
}

export function getNotificationTimeGroup(timestamp: number, now = Date.now()): NotificationTimeGroupId {
  if (now - timestamp < RECENT_GROUP_WINDOW_MS) return "recent";
  const current = new Date(now);
  const startOfToday = new Date(current.getFullYear(), current.getMonth(), current.getDate()).getTime();
  if (timestamp >= startOfToday) return "earlier_today";
  const startOfYesterday = new Date(current.getFullYear(), current.getMonth(), current.getDate() - 1).getTime();
  if (timestamp >= startOfYesterday) return "yesterday";
  return "earlier";
}

export function groupNotificationsByTime(
  items: readonly NotificationRecord[],
  now = Date.now()
): NotificationTimeGroup[] {
  const buckets: Record<NotificationTimeGroupId, NotificationRecord[]> = {
    recent: [],
    earlier_today: [],
    yesterday: [],
    earlier: []
  };
  const sorted = [...items].sort((left, right) => {
    if (right.updatedAt !== left.updatedAt) return right.updatedAt - left.updatedAt;
    const leftSeq = (left as Partial<InternalNotificationRecord>).seq ?? 0;
    const rightSeq = (right as Partial<InternalNotificationRecord>).seq ?? 0;
    return rightSeq - leftSeq;
  });
  for (const item of sorted) {
    buckets[getNotificationTimeGroup(item.updatedAt, now)].push(item);
  }
  return TIME_GROUP_ORDER
    .map((group) => ({ id: group.id, label: group.label, items: buckets[group.id] }))
    .filter((group) => group.items.length > 0);
}

export function formatNotificationTime(timestamp: number, now = Date.now()): string {
  const diff = Math.max(0, now - timestamp);
  if (diff < 60_000) return "刚刚";
  if (diff < 60 * 60_000) return `${Math.floor(diff / 60_000)} 分钟前`;
  const target = new Date(timestamp);
  const current = new Date(now);
  const hh = String(target.getHours()).padStart(2, "0");
  const mm = String(target.getMinutes()).padStart(2, "0");
  const hm = `${hh}:${mm}`;
  const startOfToday = new Date(current.getFullYear(), current.getMonth(), current.getDate()).getTime();
  if (timestamp >= startOfToday) return hm;
  const startOfYesterday = new Date(current.getFullYear(), current.getMonth(), current.getDate() - 1).getTime();
  if (timestamp >= startOfYesterday) return `昨天 ${hm}`;
  const month = String(target.getMonth() + 1).padStart(2, "0");
  const day = String(target.getDate()).padStart(2, "0");
  if (target.getFullYear() === current.getFullYear()) return `${month}/${day} ${hm}`;
  return `${target.getFullYear()}/${month}/${day}`;
}

export function resetNotifications(): void {
  clearAllToastTimers();
  records.value = [];
  drawerOpen.value = false;
  dismissedStatusSnapshots.clear();
  managedSyncIds.clear();
  idCounter = 0;
  seqCounter = 0;
}

export const notify = {
  success(message: string, options: NotificationHelperOptions = {}): string {
    return push({ ...options, message, tone: "success" });
  },
  info(message: string, options: NotificationHelperOptions = {}): string {
    return push({ ...options, message, tone: "info" });
  },
  warning(message: string, options: NotificationHelperOptions = {}): string {
    return push({ ...options, message, tone: "warning" });
  },
  error(message: string, options: NotificationHelperOptions = {}): string {
    return push({ ...options, message, tone: "error" });
  },
  toastWarning(message: string, options: NotificationHelperOptions = {}): string {
    return push({ priority: "normal", persist: false, durationMs: NORMAL_DURATION_MS, ...options, message, tone: "warning" });
  },
  toastError(message: string, options: NotificationHelperOptions = {}): string {
    return push({ priority: "normal", persist: false, durationMs: NORMAL_DURATION_MS, ...options, message, tone: "error" });
  },
  push,
  upsertStatus,
  syncStatuses,
  remove: removeNotificationById
};
