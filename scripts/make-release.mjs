#!/usr/bin/env node
// 生成 release/ 目录（D-013）：server 单文件 bundle + web 构建产物 + manifest
// 前置：server 有 "bundle" 脚本（esbuild 产出 dist-server/index.cjs），web 有 "build" 脚本（vite 产出 dist/）
import { execSync } from "node:child_process";
import { cpSync, mkdirSync, writeFileSync, rmSync, existsSync } from "node:fs";
import { join, dirname } from "node:path";
import { fileURLToPath } from "node:url";

const root = join(dirname(fileURLToPath(import.meta.url)), "..");
const release = join(root, "release");
let sharedVersion = "v1.0.0";
try {
  sharedVersion = String(execSync("git describe --tags --always --dirty", { cwd: root, encoding: "utf8" })).trim() || sharedVersion;
} catch {
  // shallow clone（CI）拿不到 tags 时用回退版本号
}

console.log("[release] bundle server...");
execSync("npm run bundle --workspace server", { cwd: root, stdio: "inherit" });
console.log("[release] build web...");
execSync("npm run build --workspace web", { cwd: root, stdio: "inherit" });

rmSync(release, { recursive: true, force: true });
mkdirSync(join(release, "server"), { recursive: true });
mkdirSync(join(release, "web"), { recursive: true });

const serverBundle = join(root, "server", "dist-server", "index.cjs");
const webDist = join(root, "web", "dist");
if (!existsSync(serverBundle)) throw new Error("server/dist-server/index.cjs 不存在（bundle 脚本未产出？）");
if (!existsSync(webDist)) throw new Error("web/dist 不存在（build 未产出？）");

cpSync(serverBundle, join(release, "server", "index.cjs"));
cpSync(webDist, join(release, "web", "dist"), { recursive: true });

const manifest = {
  version: sharedVersion,
  builtAt: new Date().toISOString(),
  layout: { server: "release/server/index.cjs", web: "release/web/dist" },
};
writeFileSync(join(release, "manifest.json"), JSON.stringify(manifest, null, 2) + "\n");
console.log("[release] 完成 → release/  (node release/server/index.cjs 即可启动)");
