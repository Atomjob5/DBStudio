import { afterEach, beforeEach, describe, expect, it } from "vitest";
import {
  compareReleaseVersions,
  CURRENT_APP_VERSION,
  getLastSeenVersion,
  markVersionSeen,
  resolveUpgradeNotice,
  VERSION_LAST_SEEN_KEY
} from "./versionNotice";

const originalStorageDescriptor = Object.getOwnPropertyDescriptor(window, "localStorage");

function restoreStorage(): void {
  if (originalStorageDescriptor) Object.defineProperty(window, "localStorage", originalStorageDescriptor);
  else delete (window as unknown as { localStorage?: Storage }).localStorage;
}

describe("version upgrade notice", () => {
  beforeEach(() => {
    Object.defineProperty(window, "localStorage", { configurable: true, value: window.sessionStorage });
    window.localStorage.clear();
  });

  afterEach(() => restoreStorage());

  it("compares semantic versions numerically", () => {
    expect(compareReleaseVersions("1.10.0", "1.3.0")).toBeGreaterThan(0);
    expect(compareReleaseVersions("1.5.6", "1.5.5")).toBeGreaterThan(0);
    expect(compareReleaseVersions("1.5.4", "1.5.3")).toBeGreaterThan(0);
    expect(compareReleaseVersions("1.5.3", "1.5.2")).toBeGreaterThan(0);
    expect(compareReleaseVersions("1.5.2", "1.5.1")).toBeGreaterThan(0);
    expect(compareReleaseVersions("1.5.1", "1.5.0")).toBeGreaterThan(0);
    expect(compareReleaseVersions("v1.5.0", "1.5.0")).toBe(0);
    expect(compareReleaseVersions("1.4.9", "1.5.0")).toBeLessThan(0);
  });

  it("silently records the current version on a fresh installation without showing a notice", () => {
    expect(resolveUpgradeNotice("1.5.0")).toBeUndefined();
    expect(window.localStorage.getItem(VERSION_LAST_SEEN_KEY)).toBe("1.5.0");
    expect(getLastSeenVersion()).toBe("1.5.0");
  });

  it("returns an upgrade notice when upgrading from an older version and clears it once marked seen", () => {
    window.localStorage.setItem(VERSION_LAST_SEEN_KEY, "1.1.1");
    expect(resolveUpgradeNotice("1.5.0")).toEqual({
      version: "1.5.0",
      previousVersion: "1.1.1",
      helpVersion: "v1.5.0"
    });

    markVersionSeen("1.5.0");
    expect(window.localStorage.getItem(VERSION_LAST_SEEN_KEY)).toBe("1.5.0");
    expect(resolveUpgradeNotice("1.5.0")).toBeUndefined();

    expect(resolveUpgradeNotice("1.5.1")).toEqual({
      version: "1.5.1",
      previousVersion: "1.5.0",
      helpVersion: "v1.5.1"
    });

    markVersionSeen("1.5.1");
    expect(resolveUpgradeNotice("1.5.6")).toEqual({
      version: "1.5.6",
      previousVersion: "1.5.1",
      helpVersion: "v1.5.6"
    });
  });

  it("migrates legacy per-version release notes markers cleanly", () => {
    window.localStorage.setItem("dbstudio.release-notes.seen.v1.1.0", "1");
    window.localStorage.setItem("dbstudio.release-notes.seen.v1.1.1", "1");

    expect(getLastSeenVersion()).toBe("1.1.1");
    expect(resolveUpgradeNotice("1.5.0")).toEqual({
      version: "1.5.0",
      previousVersion: "1.1.1",
      helpVersion: "v1.5.0"
    });

    window.localStorage.setItem("dbstudio.release-notes.seen.v1.5.0", "1");
    expect(resolveUpgradeNotice("1.5.0")).toBeUndefined();
  });

  it("falls back to empty helpVersion when the upgraded version has no catalog entries yet", () => {
    window.localStorage.setItem(VERSION_LAST_SEEN_KEY, CURRENT_APP_VERSION);
    expect(resolveUpgradeNotice("9.9.0")).toEqual({
      version: "9.9.0",
      previousVersion: CURRENT_APP_VERSION,
      helpVersion: ""
    });
  });

  it("does not throw or show a notice when localStorage is unavailable", () => {
    Object.defineProperty(window, "localStorage", {
      configurable: true,
      get() { throw new Error("storage disabled"); }
    });

    expect(resolveUpgradeNotice("1.5.0")).toBeUndefined();
    expect(() => markVersionSeen("1.5.0")).not.toThrow();
  });
});
