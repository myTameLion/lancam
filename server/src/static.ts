// 静态托管：托管 web 构建产物（SPA），未知非 /api、非 /ws 路径回退 index.html。
// 契约来源：shared/contracts/api.yaml http.static。

import fs from 'node:fs';
import type { IncomingMessage, ServerResponse } from 'node:http';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { log } from './logger.js';

const MIME: Record<string, string> = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.mjs': 'text/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.json': 'application/json; charset=utf-8',
  '.map': 'application/json; charset=utf-8',
  '.txt': 'text/plain; charset=utf-8',
  '.svg': 'image/svg+xml',
  '.png': 'image/png',
  '.jpg': 'image/jpeg',
  '.jpeg': 'image/jpeg',
  '.gif': 'image/gif',
  '.webp': 'image/webp',
  '.ico': 'image/x-icon',
  '.woff': 'font/woff',
  '.woff2': 'font/woff2',
  '.ttf': 'font/ttf',
  '.wasm': 'application/wasm',
};

/** web 未构建时的提示页文案（含构建命令） */
export const WEB_NOT_BUILT_HINT = 'web 未构建（npm run build --workspace web）';

/**
 * 运行目录推断：兼容 ESM（tsx 开发态 / tsc 产物）与 esbuild CJS bundle。
 * bundle 中 __dirname 由 Node CJS 包装器原生提供；ESM 下经 import.meta.url 推导。
 */
function currentDir(): string {
  // typeof 守卫：ESM 运行时 __dirname 未定义，typeof 不抛错
  if (typeof __dirname !== 'undefined') return __dirname;
  return path.dirname(fileURLToPath(import.meta.url));
}

export interface WebDistProbeDeps {
  /** 覆盖运行目录推断（测试注入用） */
  dirname?: string;
  /** 覆盖 process.cwd()（测试注入用） */
  cwd?: string;
}

/** 按契约顺序生成探测候选（取第一个存在者） */
export function webDistCandidates(deps: WebDistProbeDeps = {}): string[] {
  const dir = deps.dirname ?? currentDir();
  const cwd = deps.cwd ?? process.cwd();
  return [
    path.join(dir, '../../web/dist'), // tsx 开发态：server/src → 仓库 web/dist
    path.join(dir, '../web/dist'), // esbuild bundle：release/server → release/web/dist
    path.join(cwd, 'web/dist'), // 兜底：以启动 cwd 探测
  ];
}

/** 依次探测，返回第一个存在的目录；全部不存在返回 null */
export function pickWebDist(candidates: string[]): string | null {
  for (const c of candidates) {
    try {
      if (fs.statSync(c).isDirectory()) return c;
    } catch {
      // 不存在则继续探测
    }
  }
  return null;
}

/** 默认探测（按契约顺序） */
export function resolveWebDist(deps: WebDistProbeDeps = {}): string | null {
  return pickWebDist(webDistCandidates(deps));
}

function statOrNull(p: string): fs.Stats | null {
  try {
    return fs.statSync(p);
  } catch {
    return null;
  }
}

function serveFile(res: ServerResponse, filePath: string, status = 200): void {
  fs.promises
    .readFile(filePath)
    .then((data) => {
      const ext = path.extname(filePath).toLowerCase();
      const headers: Record<string, string> = { 'Content-Type': MIME[ext] ?? 'application/octet-stream' };
      // 契约：html no-cache（SPA 入口不缓存，保证发布后刷新即生效）
      if (ext === '.html') headers['Cache-Control'] = 'no-cache';
      res.writeHead(status, headers);
      res.end(data);
    })
    .catch(() => {
      // stat 与 readFile 之间文件被删除等竞态
      res.writeHead(404, { 'Content-Type': 'text/plain; charset=utf-8' });
      res.end('Not Found');
    });
}

/** 提示页：web 构建产物目录不存在时对 GET / 与 SPA 回退返回 */
function serveHintPage(res: ServerResponse): void {
  res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8', 'Cache-Control': 'no-cache' });
  res.end(
    `<!doctype html><html lang="zh-CN"><head><meta charset="utf-8"><title>LanCam</title></head>` +
      `<body><h1>LanCam 信令服务器</h1><p>${WEB_NOT_BUILT_HINT}</p></body></html>`,
  );
}

/**
 * 创建静态请求处理器。
 * @param opts.overrideRoot 强制指定 web 产物根目录（测试注入用；undefined 时按契约顺序探测）
 */
export function createStaticHandler(
  opts: { overrideRoot?: string } = {},
): (req: IncomingMessage, res: ServerResponse, pathname: string) => void {
  return function handleStatic(req, res, pathname) {
    if (req.method !== 'GET') {
      res.writeHead(405, { 'Content-Type': 'text/plain; charset=utf-8' });
      res.end('Method Not Allowed');
      return;
    }
    const root = opts.overrideRoot !== undefined ? pickWebDist([opts.overrideRoot]) : resolveWebDist();
    if (root === null) {
      log.debug('web 构建产物目录不存在，返回提示页');
      serveHintPage(res);
      return;
    }

    let decoded: string;
    try {
      decoded = decodeURIComponent(pathname);
    } catch {
      res.writeHead(400, { 'Content-Type': 'text/plain; charset=utf-8' });
      res.end('Bad Request');
      return;
    }
    if (decoded.includes('\0')) {
      res.writeHead(400, { 'Content-Type': 'text/plain; charset=utf-8' });
      res.end('Bad Request');
      return;
    }

    // 去掉开头的 / 后再 resolve：避免 "/x" 被 path.resolve 当作绝对路径替换掉 root
    const filePath = path.resolve(root, decoded.replace(/^\/+/, ''));
    // 目录穿越防护：解析结果必须仍在产物根目录内
    if (filePath !== root && !filePath.startsWith(root + path.sep)) {
      log.warn(`拒绝路径穿越请求：${pathname}`);
      res.writeHead(403, { 'Content-Type': 'text/plain; charset=utf-8' });
      res.end('Forbidden');
      return;
    }

    const stat = statOrNull(filePath);
    let target: string | null = null;
    if (stat?.isFile()) {
      target = filePath;
    } else if (stat?.isDirectory()) {
      // 目录 → 其中的 index.html
      const idx = path.join(filePath, 'index.html');
      if (statOrNull(idx)?.isFile()) target = idx;
    }
    if (target) {
      serveFile(res, target);
      return;
    }

    // SPA 回退（契约：未知路径回退 index.html）；无产物 index.html 时回提示页
    const rootIndex = path.join(root, 'index.html');
    if (statOrNull(rootIndex)?.isFile()) serveFile(res, rootIndex);
    else serveHintPage(res);
  };
}
