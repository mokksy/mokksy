/// <reference lib="esnext.disposable" preserve="true" />
import { spawn, type ChildProcess } from "node:child_process";
import { createInterface } from "node:readline";

/** A local `mokksy` process. Use `MokksyClient` to register stubs on it. */
export class MokksyServer {
  readonly baseUrl: string;
  #process: ChildProcess;

  private constructor(process: ChildProcess, baseUrl: string) {
    this.#process = process;
    this.baseUrl = baseUrl;
  }

  /** Launches the binary (`MOKKSY_BIN`, default `mokksy` on `PATH`) on an ephemeral port. */
  static async start(binary: string = process.env.MOKKSY_BIN ?? "mokksy"): Promise<MokksyServer> {
    const child = spawn(binary, ["--port", "0", "--exit-on-stdin-eof"], { stdio: ["pipe", "pipe", "inherit"] });
    const lines = createInterface({ input: child.stdout! });
    const line = await new Promise<string>((resolve, reject) => {
      child.once("error", reject);
      child.once("exit", () => reject(new Error("mokksy exited before listening")));
      lines.once("line", resolve);
    });
    if (!line.startsWith("MOKKSY_LISTENING ")) {
      child.kill();
      throw new Error(`Unexpected mokksy startup output: ${line}`);
    }
    child.removeAllListeners("exit");
    return new MokksyServer(child, line.slice("MOKKSY_LISTENING ".length).trim());
  }

  close(): void {
    this.#process.kill();
  }

  [Symbol.dispose](): void {
    this.close();
  }
}
