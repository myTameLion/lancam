# 数据/文件格式契约（契约 1.1.0）

v1.0 无服务端持久化（进程内存即房间状态，重启即清空）。

## 发布者端本地缓存：`last_connection.json`（App filesDir）

```json
{ "host": "192.168.1.20", "port": 8080, "code": "123456", "publisherId": "uuid-v4", "savedAt": "ISO8601" }
```

- `publisherId` 必须持久化并在重连时复用（契约 api.yaml id 规则）；
- `code` 仅作填充提示，hello 失败 1001 后由用户重新获取。

## 发布产物布局：`release/`（入库，D-013）

```
release/
├── server/index.cjs      # esbuild 单文件 bundle（含 ws），node release/server/index.cjs 即启动
├── web/dist/…            # vite 构建产物
└── manifest.json         # { version, builtAt, commit }
```

根目录 `start-web.ps1` / `start-web.cmd` 调用 `node release/server/index.cjs`，无需 node_modules。

## 环境变量（server 启动）

| 变量 | 默认 | 说明 |
|---|---|---|
| LAN CAM 端口 `PORT` | 8080 | HTTP+WS 同端口 |
| `LANCAM_LOG` | info | debug/info/warn/error |
