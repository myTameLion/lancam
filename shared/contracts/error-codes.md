# 统一错误码表（契约 1.0.0）

来源列：`server` = 服务端下发 `{type:"error", code, message}`；`client` = 端内产生，经 UI/回调暴露，不经信令传输。

| 码 | 来源 | 含义 | 客户端处置 |
|---|---|---|---|
| 1001 | server | 配对码错误（hello.code ≠ 房间码） | 手机端：提示重新扫码/输入；不自动重试 |
| 1002 | server | 寻址错误（to/from 不存在、角色不符、未 watch 即 offer 等） | 忽略该条并刷新本地房间状态；不关闭连接 |
| 1003 | server | 协议版本不匹配（protoVersion ≠ 1） | 提示升级，不重试；WS 以 4403 关闭 |
| 1004 | server | 房间容量已满（发布者 >8 或观众 >4） | 提示满员；不重试；WS 以 4404 关闭 |
| 1005 | server | hello 超时（连接 5s 内未发 hello） | —；WS 以 4400 关闭 |
| 2001 | client(web/sdk) | 媒体协商失败（createAnswer/setRemoteDescription 异常） | 关闭该 PC，自动重新 watch 一次；再失败则停止并报错 |
| 2002 | client(web) | ICE/连接失败（connectionState failed 或 ICE 断开） | 横幅提示"疑似路由器 AP 隔离或 UDP 被拦截"，给自检指引，指数退避重试 |
| 3001 | client(sdk) | 请求档位不被设备支持 | 回落默认 1080p30 并回 control-ack ok=false |
| 3002 | client(sdk) | 相机不可用（被占用/权限缺失） | 提示检查权限与其他相机 App |
| 3003 | client(sdk) | 编码器初始化失败 | 回落更低档位；连续失败则进入 ERROR 态 |
