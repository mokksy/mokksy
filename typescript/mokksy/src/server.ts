/// <reference lib="esnext.disposable" preserve="true" />
import { spawn, type ChildProcess } from "node:child_process";
import { createInterface } from "node:readline";
import { existsSync } from "node:fs";
import { fileURLToPath } from "node:url";

function bundledBinary(): string {
  const os = ({ linux: "linux", darwin: "macos", win32: "windows" } as Record<string, string>)[process.platform];
  const arch = ({ x64: "x86_64", arm64: "aarch64" } as Record<string, string>)[process.arch];
  const path = fileURLToPath(new URL(`../binaries/${os}-${arch}/mokksy${process.platform === "win32" ? ".exe" : ""}`, import.meta.url));
  return existsSync(path) ? path : "mokksy";
}

// kill alone leaves a wrapper's child holding the pipes; closing them gives it stdin EOF and frees Node's handles
function abort(child: ChildProcess): void {
  child.kill();
  child.stdin?.destroy();
  child.stdout?.destroy();
}

/** A local `mokksy` process. Use `MokksyClient` to register stubs on it. */
export class MokksyServer {
  readonly baseUrl: string;
  #process: ChildProcess;

  private constructor(process: ChildProcess, baseUrl: string) {
    this.#process = process;
    this.baseUrl = baseUrl;
  }

  /** Launches the binary (`MOKKSY_BIN`, bundled binary, or `mokksy` on `PATH`) on an ephemeral port. */
  static async start(binary: string = process.env.MOKKSY_BIN ?? bundledBinary()): Promise<MokksyServer> {
    // [CLIENT-13]
    const child = spawn(binary, ["--port", "0", "--exit-on-stdin-eof"], { stdio: ["pipe", "pipe", "inherit"] });
    const lines = createInterface({ input: child.stdout! });
    let timer: NodeJS.Timeout | undefined;
    const line = await new Promise<string>((resolve, reject) => {
      timer = setTimeout(() => {
        abort(child);
        reject(new Error("mokksy did not report a listening address within 30s"));
      }, 30_000);
      child.once("error", reject);
      child.once("exit", () => reject(new Error("mokksy exited before listening")));
      lines.once("line", (l) => resolve(l));
    }).finally(() => clearTimeout(timer));
    if (!line.startsWith("MOKKSY_LISTENING ")) {
      abort(child);
      throw new Error(`Unexpected mokksy startup output: ${line}`);
    }
    child.removeAllListeners("exit");
    return new MokksyServer(child, line.slice("MOKKSY_LISTENING ".length).trim());
  }

  /** Lets the Node process exit while the server runs; the server stops with it (stdin EOF). */
  unref(): void {
    this.#process.unref();
    (this.#process.stdin as { unref?: () => void } | null)?.unref?.();
    (this.#process.stdout as { unref?: () => void } | null)?.unref?.();
  }

  /**
   * Stops the process and resolves once it has exited; `SIGKILL` follows if it is still running after 5 s. The first
   * kill happens before this returns.
   */
  close(): Promise<void> {
    const child = this.#process;
    const exited = child.exitCode !== null || child.signalCode !== null
      ? Promise.resolve()
      : new Promise<void>((resolve) => {
        const force = setTimeout(() => child.kill("SIGKILL"), 5_000).unref(); // the child keeps the loop alive, not this
        child.once("exit", () => {
          clearTimeout(force);
          resolve();
        });
      });
    child.ref(); // an unref'ed (shared) server must keep the event loop alive until it has exited
    abort(child);
    return exited;
  }

  [Symbol.asyncDispose](): Promise<void> {
    return this.close();
  }
}
