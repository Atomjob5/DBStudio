import packageJson from "../package.json";
import { resolveHelpVersion } from "./helpCatalog";

export const CURRENT_APP_VERSION: string = packageJson.version;
export const VERSION_LAST_SEEN_KEY = "dbstudio.release-notes.last-seen-version";
const LEGACY_SEEN_PREFIX = "dbstudio.release-notes.seen.";

export interface UpgradeNotice {
  version: string;
  previousVersion: string;
  helpVersion: string;
}

export function compareReleaseVersions(left: string, right: string): number {
  const leftParts = left.replace(/^v/i, "").split(".").map((part) => Number.parseInt(part, 10) || 0);
  const rightParts = right.replace(/^v/i, "").split(".").map((part) => Number.parseInt(part, 10) || 0);
  for (let index = 0; index < 3; index += 1) {
    const difference = (leftParts[index] ?? 0) - (rightParts[index] ?? 0);
    if (difference !== 0) return difference;
  }
  return 0;
}

function highestLegacySeenVersion(): string | undefined {
  try {
    const storage = window.localStorage;
    let highest: string | undefined;
    for (let index = 0; index < storage.length; index += 1) {
      const key = storage.key(index);
      if (!key?.startsWith(LEGACY_SEEN_PREFIX)) continue;
      if (storage.getItem(key) !== "1") continue;
      const version = key.slice(LEGACY_SEEN_PREFIX.length);
      if (!/^v\d+\.\d+\.\d+$/.test(version)) continue;
      const normalized = version.slice(1);
      if (!highest || compareReleaseVersions(normalized, highest) > 0) highest = normalized;
    }
    return highest;
  } catch {
    return undefined;
  }
}

export function getLastSeenVersion(): string | undefined {
  try {
    const direct = window.localStorage.getItem(VERSION_LAST_SEEN_KEY)?.trim();
    if (direct) return direct.replace(/^v/i, "");
    return highestLegacySeenVersion();
  } catch {
    return undefined;
  }
}

export function markVersionSeen(version: string = CURRENT_APP_VERSION): void {
  const normalized = version.replace(/^v/i, "").trim();
  if (!normalized) return;
  try {
    window.localStorage.setItem(VERSION_LAST_SEEN_KEY, normalized);
  } catch {
    // Privacy mode, disabled storage, and quota/security errors must not stop startup.
  }
}

/**
 * Returns an upgrade notice only when an existing user moves to a newer version.
 * Fresh installations silently record the current version without interrupting startup.
 */
export function resolveUpgradeNotice(currentVersion: string = CURRENT_APP_VERSION): UpgradeNotice | undefined {
  const normalizedCurrent = currentVersion.replace(/^v/i, "").trim();
  if (!normalizedCurrent) return undefined;
  const previousVersion = getLastSeenVersion();
  if (!previousVersion) {
    markVersionSeen(normalizedCurrent);
    return undefined;
  }
  if (compareReleaseVersions(normalizedCurrent, previousVersion) <= 0) return undefined;
  return {
    version: normalizedCurrent,
    previousVersion,
    helpVersion: resolveHelpVersion(normalizedCurrent)
  };
}
