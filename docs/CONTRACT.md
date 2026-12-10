# WebMCP 内部契约

本文件是三层（Rust 内核 / Kotlin 桥 / Compose UI）之间唯一的接口约定。改动任何一侧都必须同步本文件。

## 1. 分层职责

| 层 | 语言 | 职责 |
| --- | --- | --- |
| `core/` | Rust | JSON-RPC 2.0 编解码、MCP 协议状态机（initialize / tools/list / tools/call / ping）、工具目录与参数校验、HTTP/1.1 服务端、认证、会话、统计。**不碰 Android API**。 |
| `app/`（mcp 包） | Kotlin | 实现每个工具的真实行为（WebView、存储、Intent），向 Rust 领取任务并回填结果。 |
| `app/`（ui 包） | Kotlin + Compose | 浏览器界面、标签页、设置、MCP 控制面板。 |

Rust 是协议与工具目录的唯一真源（single source of truth）：工具名、描述、inputSchema 全部定义在 `core/src/registry.rs`，
构建时导出为 `app/src/main/assets/mcp/tools.json`，Kotlin 侧的处理器映射表必须与该文件完全一致（有单测守护）。

## 2. 线程与调用方向

Rust 服务端监听 `127.0.0.1:<port>`。收到 `tools/call` 时**不**反调 JVM（避免 AttachCurrentThread 与类加载器问题），
而是投递到队列，由 Kotlin 侧一个专用线程轮询执行：

```
HTTP 请求线程 ──enqueue(tool,args)──▶ 队列 ──poll──▶ Kotlin 主线程执行 ──complete(id,result)──▶ 唤醒 HTTP 线程
```

* 单次执行超时 60s，超时返回 JSON-RPC `-32000`。
* Kotlin 串行执行（同一时刻只跑一个工具），避免并发操作 WebView。

## 3. JNI 接口

Kotlin: `object McpNative`（`com.webmcp.browser.mcp.McpNative`，全部为 `external fun`，即 static native）。

| Kotlin 签名 | 返回 | 说明 |
| --- | --- | --- |
| `nativeVersion(): String` | `"0.1.0"` | 内核版本 |
| `nativeStart(port: Int, token: String, bindAddr: String): String` | status JSON | 启动；`token` 为空表示不鉴权；`port=0` 取随机端口 |
| `nativeStop(): String` | status JSON | 停止并关闭监听 |
| `nativeStatus(): String` | status JSON | 运行状态与计数 |
| `nativePoll(timeoutMs: Long): String` | 任务 JSON 或 `""` | 阻塞等待一个待执行工具 |
| `nativeComplete(id: Long, resultJson: String): Boolean` | 是否被接受 | 回填结果 |
| `nativeToolsJson(): String` | 目录 JSON | 与 assets 内容一致，供交叉校验 |

任务 JSON：`{"id":123,"tool":"browser_navigate","arguments":{...}}`
结果 JSON：`{"ok":true,"result":<MCP CallToolResult>}` 或 `{"ok":false,"error":{"code":-32602,"message":"..."}}`

status JSON：
```json
{"running":true,"port":8931,"bind":"127.0.0.1","authRequired":true,
 "protocolVersion":"2025-06-18","toolCount":33,"version":"0.1.0",
 "uptimeMs":1234,"requests":5,"toolCalls":2,"errors":0,"pending":0}
```

## 4. HTTP 端点

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/mcp`（别名 `/`） | JSON-RPC 入口，`Content-Type: application/json`；通知返回 202；initialize 响应带 `Mcp-Session-Id` |
| GET | `/mcp` | 405（本服务不提供 SSE 推送，`Capabilities.tools.listChanged=false`） |
| DELETE | `/mcp` | 200，结束会话（无状态实现，仅语义应答） |
| GET | `/health` | 存活与计数 |
| GET | `/tools` | 工具目录（便于调试） |
| OPTIONS | `*` | CORS 预检 |

鉴权：`Authorization: Bearer <token>`。token 非空时除 `/health` 外全部校验。
服务只绑定回环地址，token 在 App 内首次启动随机生成（32 hex），面板可查看/重置/清空。

## 5. 工具执行结果

`tools/call` 返回标准 `CallToolResult`：

```json
{"content":[{"type":"text","text":"..."}],"structuredContent":{...},"isError":false}
```

* 成功时 `content[0].text` 为人类可读摘要，`structuredContent` 为机读数据。
* 失败时 `isError:true` 且 `content[0].text` 为错误说明（协议层不报错，便于模型自我纠正）。
* 参数错误（缺字段、类型不符）走 JSON-RPC `-32602`。

## 6. 设置键（settings_get / settings_set）

`searchEngine`(string: `duckduckgo|google|bing|baidu|startpage|custom`)、`customSearchUrl`(string with `%s`)、
`homePage`(string)、`javascript`(bool)、`images`(bool)、`desktopMode`(bool)、`nightMode`(bool)、`nightModeFollowSystem`(bool)、
`textZoom`(int 50..200)、`adblock`(bool)、`doNotTrack`(bool)、`saveHistory`(bool)、`incognito`(bool)、`readerMode`(bool)、
`userAgent`(string, 空=默认)、`autoFill`(bool)。
