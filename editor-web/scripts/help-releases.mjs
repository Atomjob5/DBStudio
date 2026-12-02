// Run npm run help:releases after tagging a release or adding a feature commit.
import { execFileSync } from "node:child_process";
import { existsSync, readFileSync, writeFileSync } from "node:fs";
const git = (...args) => execFileSync("git", args, { encoding: "utf8" }).trim();
const catalog = readFileSync(new URL("../src/helpCatalog.ts", import.meta.url), "utf8");
const pkg = JSON.parse(readFileSync(new URL("../package.json", import.meta.url), "utf8"));
const source = new URL("../src/helpReleases.json", import.meta.url);
const compareVersions = (left, right) => {
  const leftParts = left.split(".").map(Number);
  const rightParts = right.split(".").map(Number);
  for (let i = 0; i < 3; i += 1) {
    const diff = (leftParts[i] ?? 0) - (rightParts[i] ?? 0);
    if (diff !== 0) return diff;
  }
  return 0;
};
const commits = new Set(Array.from(catalog.matchAll(/(?:topic\("[^"]+", |added\()"([a-f0-9]{7,40})"/g), match => match[1]));
// Release archives and shallow CI checkouts use the bundled snapshot.
const building = process.argv.includes("--build");
if (building && !existsSync(new URL("../../.git", import.meta.url))) process.exit(0);
const shallow = git("rev-parse", "--is-shallow-repository") === "true";
const tags = git("tag", "--merged", "HEAD", "--sort=version:refname").split("\n")
  .filter(tag => /^v\d+\.\d+\.\d+$/.test(tag));
if (building && (shallow || !tags.length)) process.exit(0);
if (!tags.length || !commits.size || shallow) {
  throw new Error("Generate help releases from a complete checkout with release tags and feature commits.");
}
const latestTag = tags.at(-1);
const [major, minor, patch] = latestTag.slice(1).split(".").map(Number);
const pkgVersion = typeof pkg.version === "string" ? pkg.version.trim() : "";
const pending = /^\d+\.\d+\.\d+$/.test(pkgVersion) && compareVersions(pkgVersion, latestTag.slice(1)) > 0
  ? `v${pkgVersion}`
  : `v${major}.${minor}.${patch + 1}`;
const firstRelease = {};
for (const commit of [...commits].sort()) {
  git("merge-base", "--is-ancestor", commit, "HEAD");
  const containing = new Set(git("tag", "--contains", commit).split("\n"));
  firstRelease[commit] = tags.find(tag => containing.has(tag)) ?? null;
}
const output = JSON.stringify({ tags, pending, firstRelease }, null, 2) + "\n";
if (process.argv.includes("--check")) {
  if (readFileSync(source, "utf8") !== output) throw new Error("Refresh the help release manifest with npm run help:releases.");
} else if (!existsSync(source) || readFileSync(source, "utf8") !== output) {
  writeFileSync(source, output);
}
