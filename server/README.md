# LanCam 信令服务器

**契约版本：1.0.0**（唯一事实来源：`shared/contracts/api.yaml`；变更记录见 `shared/CHANGELOG.md`）

Node.js ≥20 + TypeScript 5 + `ws@8` 的信令服务器，同进程托管 web 观众页构建产物（D-002），
配合 Android 发布者（libwebrtc）与浏览器观众完成 WebRTC P2P 信令（D-001，mesh 直连，媒体不经服务器）。

## 启动说明

```bash
# 开发态（tsx watch，自动探测 仓库 web/dist）
npm run dev --workspace server        # 或：cd server && npm run dev

# 构建与测试（在 server/ 目录内）
npm run build     # tsc 类型检查 + 产出 dist/
npm run test      # vitest，全部用 port 0 随机端口
npm run bundle    # esbuild 产出 dist-server/index.cjs（单文件，供 release/ 使用）

# 直接运行（PORT env 可覆盖，默认 8080）
PORT=8080 node dist-server/index.cjs
# 开发态直跑：cd server && npx tsx src/index.ts
```

启动后：

- Web 观众页：`http://<LAN IP>:8080/`（web 未构建时返回提示页 `web 未构建（npm run build --workspace web）`）
- WS 信令端点：`ws://<host>:<port>/ws`（仅接受该路径的升级请求）
- Android 发布者连接同一 WS 地址，hello 携带 6 位配对码

## HTTP 接口（契约摘要）

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/api/health` | `{ok, uptimeSec, pubCount, viewerCount, version}` |
| GET | `/api/info` | 房间/协议版本/在场发布者/局域网 IPv4 提示；**绝不下发配对码**（D-016） |
| POST | `/api/room` | `{action:"claim", code:"6位数字"}` 覆盖式 claim；非法回 400 `{ok:false}` |
| GET | 其余非 `/api`、非 `/ws` | 静态托管 web 产物，未知路径 SPA 回退 index.html；html no-cache |

配对码只存在进程内存，启动时未 claim；由观众页加载时生成并 claim（覆盖式，刷新即换码）。

## WS 信令（契约摘要）

- 握手：连接 5s 内必须 hello；配对码不符 → `error 1001` + close `4401`；`protoVersion≠1` → `1003` + `4403`；
  房间满（发布者 >8 / 观众 >4）→ `1004` + `4404`；hello 超时 → `1005` + `4400`。
- 在场广播：`publisher-joined/left` → 全房间除自己；`viewer-joined/left` → 仅发布者。
- 寻址转发：`watch/offer/answer/ice/control/control-ack` 按 api.yaml 的 fields_in/fields_out 改写
  （`publisherId→viewerId`、`to→from`）；寻址失败 → `error 1002`（不关闭连接）。
  观众重复 watch 同一发布者照常转发（= 请求重协商）。
- `stats` / `media-state`：仅发布者 → 全部观众，转发附加 `from`；发布者本地 1Hz 节流，服务端不节流。
- 未知 type 静默忽略（前向兼容）。
- 保活（D-015）：无应用层 ping/pong；服务端每 30s 发 WS 协议层 ping，60s 内无任何入站帧（含 pong）→ terminate；
  客户端凭 close 事件触发各自重连逻辑。

## 配置

| 环境变量 | 默认 | 说明 |
|---|---|---|
| `PORT` | `8080` | HTTP/WS 监听端口 |
| `LANCAM_LOG` | `info` | 日志级别：`debug` / `info` / `warn` / `error`（前缀 `[lancam]`） |

测试可注入参数：`startServer(port, { limits, helloTimeoutMs, keepaliveIntervalMs, keepaliveTimeoutMs, staticRoot, logLevel })`。

## 目录结构

```
server/
├── src/
│   ├── index.ts      # 入口：HTTP 路由、WS 升级、保活；startServer(port) 可被测试导入
│   ├── room.ts       # 房间状态机：hello 校验、在场广播、容量、claim
│   ├── relay.ts      # 消息寻址转发（to/from 改写、1002、stats/media-state）
│   ├── static.ts     # 静态托管与 SPA 回退（三处探测：tsx 开发态 / release bundle / cwd）
│   ├── constants.ts  # 契约常量（版本、上限、超时、正则）
│   └── logger.ts     # [lancam] 日志
├── tests/            # vitest（port 0 随机端口，无固定端口依赖）
├── dist/             # tsc 产物（构建检查用，gitignore）
└── dist-server/      # esbuild 单文件 bundle（release 流程输入，gitignore）
```

## 威胁模型（按"局域网可信"标注，D-016）

- `POST /api/room` 的 claim 是覆盖式且**无鉴权**：局域网内任意客户端可改写配对码（刷新页面即重新 claim 的设计使然）。
  该模型的信任边界为"局域网内无恶意用户"；跨不可信网络暴露本服务超出 v1.0 设计范围。
- 发布者侧的真实校验在 hello：配对码不符即拒绝（1001/4401），配对码不出现在任何 GET 响应里。
- WS 消息无鉴权（hello 通过后即信任）；单条消息上限 1 MiB，防误用不防攻击。

## 契约实现备注（与 shared/contracts 的对应关系）

- `welcome.publishers` 不含自己；`viewerCount` 为注册后的房间快照（含自己）。
- hello 字段形状非法（role/id/name）契约未定义专门码：本实现回 `error 1002` 且不关闭连接，
  连接由 5s hello 超时兜底关闭（1005/4400）；`name>64` 按"≤64 字符"契约截断而非拒绝。
- 同 id 重复 hello（旧连接仍在线）契约未定义：本实现按"断线重连复用 id"语义，新连接接管旧连接，
  并按顺序广播 `left(disconnect)` → `joined`，观众据此自动重新 watch。
- `error-codes.md` 中 1002 的"未 watch 即 offer"子句：api.yaml validation 仅要求 to/from 指向在线对端，
  本实现按 api.yaml 只做在线 + 角色校验，不维护 watch 状态表（避免破坏重协商流程）。
