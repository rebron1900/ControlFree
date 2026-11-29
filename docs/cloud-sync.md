# 云端同步（单向）

ControlFree 可以把本机最近 7 天的 App 使用会话上传到你自己的 ActivityWatch 云接收端。
它**只上行**：不上传待办/笔记，不拉取云端数据，也不会回写本机任何设置。

## 与 ActivityWatch 的关系

采用官方 Android watcher（`ActivityWatch/aw-android`）的约定，而不是桌面窗口 watcher 的约定：

| 项 | 取值 |
|---|---|
| bucket id | `aw-watcher-android_<设备ID>` |
| bucket type | `currentwindow`（`aw-watcher-window` 是桌面 watcher/client 名，不是 type） |
| client | `controlfree-android` |
| hostname | 设备 ID |
| 事件 data | `app`（应用显示名）、`package`（包名）、`classname`（当前无 Activity 类名，暂用包名） |
| 事件时长 | 会话真实时长（秒） |

这样 aw-webui 会按 Android 时间线展示，不要求同时存在 `aw-watcher-afk` 桶；如果用
`aw-watcher-window_*`，会被当成桌面窗口数据，缺少 AFK 桶时页面会提示 requires aw-watcher-afk。
官方 aw-android 也使用带 duration 的会话事件，并在会话未结束时反复上报同一开始时间，
接收端按开始时间+数据合并；ControlFree 用稳定事件 ID + 递增 revision 达到同样效果。

## 服务端契约

```
POST {base_url}/v1/batches
X-AW-Device: {device_id}
Authorization: Bearer {token}
Content-Type: application/json
```

```json
{
  "protocol": 1,
  "epoch": "<每次安装稳定，设备 ID 变更时轮换>",
  "batch_id": "<每次请求唯一>",
  "buckets": [{
    "id": "aw-watcher-android_<device_id>",
    "metadata": {
      "type": "currentwindow",
      "client": "controlfree-android",
      "hostname": "<device_id>"
    },
    "events": [{
      "id": 123456789,
      "revision": 91,
      "event": {
        "timestamp": "2026-11-29T10:00:00+08:00",
        "duration": 90,
        "data": {
          "app": "示例应用",
          "package": "com.example.app",
          "classname": "com.example.app"
        }
      }
    }]
  }]
}
```

- `id` = `SHA-256(package|startMillis|label)` 的低 63 位。同一段会话在每次同步中 ID 稳定；App 改名会生成新 ID。
- `revision` = `1 + 会话整秒时长`。会话继续变长时 revision 单调递增；重复上报完全相同的内容时 revision 与摘要都不变，接收端按幂等处理。
- 每次最多 1000 条事件，超出后拆成多个批次。

## 自动登记（无需逐台加设备）

接收端支持两种模式：

**A. 自动登记（推荐个人内网/Tailscale）**

在接收端配置里加：

```json
{
  "auto_enroll": true,
  "devices_path": "/home/<user>/.awcs-local/receiver/devices.json"
}
```

`devices_path` 可省略，默认是 `<data_dir>/devices.json`。开启后：

- 手机第一次带 32 位以上 token 上报时，接收端自动把 token 的 SHA-256 写进
  `devices.json`（0600），并接受该批数据；
- 重启后从该文件恢复，不需要重新登记；
- 配置里的 `devices` 仍然有效，优先级高于文件。

安全边界：`auto_enroll` 是“首次请求即信任”，只应在受信任的内网、Tailscale 或反向代理后面开启；
不要把带自动登记的 8443 直接暴露到公网。撤销设备时从 `devices.json` 删除对应条目并重启。

**B. 手动登记（原有方式）**

在 `devices` 里加设备，用 `digest-token` 生成摘要：

```bash
printf '%s' "$TOKEN" | python -m aw_cloud_sync.service digest-token
```

App 端这两种模式都兼容：token 留空时自动生成一个 43 位本机凭证（自动登记模式使用）；
手动登记时把服务端生成的 token 粘贴进去。

## App 设置

“我的 → 云同步”：

| 项 | 说明 |
|---|---|
| 云服务地址 | 接收端根地址，例如 `http://192.168.1.20:8443` 或 `https://aw.example.com`；不要带 `/v1/batches` |
| 设备 ID | 自动生成，可改成与接收端一致的名称；不能包含下划线 |
| 接收端 token | 留空自动生成；手动登记时粘贴服务端 token，保存在 Android KeyStore 加密存储里 |
| 上传周期 | 15 分钟 / 1 小时 / 6 小时 / 24 小时 |
| 仅 Wi-Fi 上传 | 打开后移动网络下跳过 |

保存后立即同步一次；周期任务由 WorkManager 负责，重启手机后会自动恢复。

## 注意

- 接收端默认监听 `127.0.0.1:8443`。手机要访问，需要让接收端监听局域网地址，或通过 Tailscale/反向代理等你的现有通道。
- Android 默认禁止明文 HTTP 传输；本 fork 已打开 `usesCleartextTraffic` 以支持内网接收端。若接收端能上 HTTPS，优先使用 HTTPS。
- 读取使用记录需要系统的“使用情况访问”权限；未授权时同步会显示相应错误，不会上传空数据。
- 同步窗口是最近 7 天（`UsageStatsRepository` 的统计窗口）。手机长期离线超过 7 天时，更早的日期不会被补传。
- App 分类依赖接收端 settings 里的规则匹配 `data.app`（应用显示名）。中文应用名需要在分类规则里自行添加，否则会落到 Uncategorized。
- 接收端按 `(device, epoch, bucket, event_id)` 保存最新 revision；同一个 event ID 换 epoch 重发会被当成另一条事件，因此不要手工重置 epoch。
