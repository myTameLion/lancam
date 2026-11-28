// 静态托管测试：提示页、index.html no-cache、SPA 回退、目录穿越、探测顺序（可注入）。

import { mkdtempSync, mkdirSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { afterEach, describe, expect, it } from 'vitest';
import { cleanupAll, registerCleanup, start } from './helpers.js';
import { pickWebDist, WEB_NOT_BUILT_HINT, webDistCandidates } from '../src/static.js';

afterEach(() => cleanupAll());

/** 建一个带 index.html 与资源的临时 web 产物目录 */
function makeWebDist(): { root: string; parent: string } {
  const parent = mkdtempSync(join(tmpdir(), 'lancam-web-'));
  const root = join(parent, 'dist');
  mkdirSync(root);
  writeFileSync(join(root, 'index.html'), '<html>lancam-home</html>');
  mkdirSync(join(root, 'assets'));
  writeFileSync(join(root, 'assets', 'app.js'), 'console.log("lancam");');
  registerCleanup(() => rmSync(parent, { recursive: true, force: true }));
  return { root, parent };
}

describe('静态托管', () => {
  it('web 未构建时 GET / 返回提示页（含构建命令）', async () => {
    const missing = join(tmpdir(), `lancam-missing-${Date.now()}-${Math.random().toString(36).slice(2)}`);
    const { http } = await start({ staticRoot: missing });
    const res = await fetch(`${http}/`);
    expect(res.status).toBe(200);
    const text = await res.text();
    expect(text).toContain(WEB_NOT_BUILT_HINT);
    expect(text).toContain('npm run build --workspace web');
  });

  it('托管 web 产物：GET / → index.html（no-cache），资源按类型下发', async () => {
    const { root } = makeWebDist();
    const { http } = await start({ staticRoot: root });
    const home = await fetch(`${http}/`);
    expect(home.status).toBe(200);
    expect(await home.text()).toContain('lancam-home');
    expect(home.headers.get('cache-control')).toBe('no-cache');
    expect(home.headers.get('content-type')).toContain('text/html');

    const js = await fetch(`${http}/assets/app.js`);
    expect(js.status).toBe(200);
    expect(await js.text()).toContain('lancam');
    expect(js.headers.get('content-type')).toContain('javascript');
  });

  it('未知非 /api 路径 SPA 回退 index.html（no-cache）', async () => {
    const { root } = makeWebDist();
    const { http } = await start({ staticRoot: root });
    const res = await fetch(`${http}/viewer/deep/route`);
    expect(res.status).toBe(200);
    expect(await res.text()).toContain('lancam-home');
    expect(res.headers.get('cache-control')).toBe('no-cache');
  });

  it('目录穿越被拒绝，不泄露产物目录外文件', async () => {
    const { root, parent } = makeWebDist();
    writeFileSync(join(parent, 'secret.txt'), 'top-secret');
    const { http } = await start({ staticRoot: root });
    // 编码斜杠穿越（../）→ 403（URL 解析器不归一化 %2f，防护逻辑真实生效；跨平台一致）
    const res = await fetch(`${http}/..%2fsecret.txt`);
    expect(res.status).toBe(403);
    // 编码反斜杠穿越（..\）：win32 上是分隔符 → 403；posix 上是合法文件名字符 → 落 SPA 回退不泄露
    const res5c = await fetch(`${http}/..%5csecret.txt`);
    if (process.platform === 'win32') {
      expect(res5c.status).toBe(403);
    } else {
      expect(res5c.status).toBe(200);
      expect(await res5c.text()).not.toContain('top-secret');
    }
    // %2e%2e 与未编码 /../ 均被 URL 解析器归一化为普通路径 → 落到 SPA 回退，同样不泄露内容
    for (const p of ['/%2e%2e/secret.txt', '/../secret.txt']) {
      const r = await fetch(`${http}${p}`);
      const text = await r.text();
      expect(text).not.toContain('top-secret');
      expect(text).toContain('lancam-home');
    }
  });

  it('静态路径上的非 GET → 405', async () => {
    const { root } = makeWebDist();
    const { http } = await start({ staticRoot: root });
    const res = await fetch(`${http}/`, { method: 'POST' });
    expect(res.status).toBe(405);
  });

  it('webDistCandidates 按契约顺序生成三个候选（dirname/cwd 可注入）', () => {
    const dirname = join('base', 'server', 'src');
    const cwd = join('elsewhere');
    const cands = webDistCandidates({ dirname, cwd });
    expect(cands).toEqual([
      join(dirname, '../../web/dist'),
      join(dirname, '../web/dist'),
      join(cwd, 'web/dist'),
    ]);
  });

  it('pickWebDist 取第一个存在的目录；文件与缺失不算', () => {
    const base = mkdtempSync(join(tmpdir(), 'lancam-probe-'));
    registerCleanup(() => rmSync(base, { recursive: true, force: true }));
    const a = join(base, 'a');
    const b = join(base, 'b');
    mkdirSync(a);
    mkdirSync(b);
    expect(pickWebDist([join(base, 'missing'), a, b])).toBe(a);
    expect(pickWebDist([join(base, 'm1'), join(base, 'm2')])).toBeNull();
    writeFileSync(join(base, 'notdir'), 'x');
    expect(pickWebDist([join(base, 'notdir')])).toBeNull();
  });
});
