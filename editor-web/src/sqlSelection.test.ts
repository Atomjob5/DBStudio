import { describe, expect, it } from "vitest";
import { toInClause } from "./sqlSelection";

describe("toInClause", () => {
  it.each([
    ["A\nB", "IN ('A', 'B')"],
    ["A\r\nB\rC", "IN ('A', 'B', 'C')"],
    ["  A \n\n\tB\t\n  ", "IN ('A', 'B')"],
    ["001\n-2\n3.5", "IN ('001', '-2', '3.5')"],
    ["O'Reilly\n'quoted'", "IN ('O''Reilly', '''quoted''')"],
    ["B\nA\nB", "IN ('B', 'A', 'B')"],
    ["A,B\nC", "IN ('A,B', 'C')"],
    ["中文值", "IN ('中文值')"],
  ])("converts %j to %j", (input, expected) => {
    expect(toInClause(input)).toBe(expected);
  });

  it.each(["", " \t ", "\r\n \n\t\r"])("ignores empty input %j", (input) => {
    expect(toInClause(input)).toBeUndefined();
  });
});
