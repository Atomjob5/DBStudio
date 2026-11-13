import { describe, expect, it } from "vitest";
import { developmentMockRequest } from "./mock";
import type { WorkspaceOpenResponse, WorkspaceSummary } from "../types";

describe("development mock workspaces", () => {
  it("creates, opens, renames and deletes a workspace with usable file bootstrap data", async () => {
    const emit = () => undefined;
    const workspace = await developmentMockRequest("workspace.create", { name: "回归空间" }, emit) as WorkspaceSummary;
    expect(workspace).toMatchObject({ name: "回归空间", state: "available", recoveryState: "none" });
    expect(await developmentMockRequest("workspace.list", {}, emit)).toContainEqual(workspace);
    const opened = await developmentMockRequest("workspace.open", { workspaceId: workspace.id }, emit) as WorkspaceOpenResponse;
    expect(opened.workspaceId).toBe(workspace.id);
    expect(opened.editors).toEqual([]);
    expect(await developmentMockRequest("files.folderColors", {}, emit)).toEqual([]);
    expect(await developmentMockRequest("workspace.rename", { workspaceId: workspace.id, name: "新名称" }, emit))
      .toMatchObject({ id: workspace.id, name: "新名称" });
    await developmentMockRequest("workspace.delete", { workspaceId: workspace.id }, emit);
    expect(await developmentMockRequest("workspace.list", {}, emit)).toEqual([]);
  });
});
