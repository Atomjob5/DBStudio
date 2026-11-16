import { spawn } from "node:child_process";
import { existsSync, mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const root = resolve(dirname(fileURLToPath(import.meta.url)), "../..");
const jar = join(root, "server-app/target/dbstudio-server.jar");
if (!existsSync(jar)) {
  throw new Error("请先在仓库根目录运行 ./mvnw -pl server-app -am package -DskipTests");
}
const directory = mkdtempSync(join(tmpdir(), "dbstudio-shortcut-e2e-"));
const java = process.env.JAVA_HOME ? join(process.env.JAVA_HOME, "bin/java") : "java";
const server = spawn(java, [
  `-Ddbstudio.log.dir=${join(directory, "logs")}`,
  "-jar", jar,
  "--server.address=127.0.0.1", "--server.port=4174",
  `--dbstudio.data-directory=${directory}`,
  "--dbstudio.open-browser=false", "--dbstudio.local-access-token.enabled=false"
], { stdio: "inherit" });

function stop(signal) {
  server.kill(signal);
  setTimeout(() => server.kill("SIGKILL"), 5_000).unref();
}
process.once("SIGINT", () => stop("SIGINT"));
process.once("SIGTERM", () => stop("SIGTERM"));
server.once("error", error => {
  console.error(error);
  rmSync(directory, { recursive: true, force: true });
  process.exit(1);
});
server.once("exit", (code, signal) => {
  rmSync(directory, { recursive: true, force: true });
  process.exit(signal ? 0 : code ?? 1);
});
