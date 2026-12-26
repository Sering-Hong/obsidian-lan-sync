# 设计说明

## 目录结构

```
obsidian-lan-sync/
├─ build.ps1                    一键构建两端
├─ shared/ignore_vectors.json   忽略规则的测试用例，两端共用
├─ server/                      电脑端（Go）
│  ├─ main.go                   启动、托盘菜单、日志
│  ├─ config.go                 data/config.json 的读写
│  ├─ index.go                  内存清单：扫描、哈希、缓存
│  ├─ ignore.go                 忽略规则
│  ├─ watcher_windows.go        ReadDirectoryChangesW 递归监听
│  ├─ api.go                    ping / pair / manifest / file
│  ├─ pairing.go                一次性 4 位 PIN
│  ├─ tlscert.go                自签名证书
│  ├─ discovery.go              UDP 广播与应答
│  ├─ netif_windows.go          挑出真实网卡，排除虚拟机和代理网卡
│  ├─ win_windows.go            开机自启、防火墙、单实例、打开面板
│  ├─ panel.go, web/            本机控制面板
│  ├─ scripts/                  防火墙脚本
│  ├─ res/, assets/             exe 图标与版本信息
│  └─ *_test.go
└─ android/app/src/main/kotlin/com/modu/lansync/
   ├─ core/                     不依赖安卓界面，可在电脑上测试
   │  ├─ SyncEngine.kt          单向镜像
   │  ├─ ApiClient.kt           OkHttp + 证书指纹校验
   │  ├─ StateStore.kt          本地比对记录
   │  └─ IgnoreMatcher.kt, Discovery.kt, Protocol.kt
   ├─ sync/                     WorkManager、Wi-Fi 触发、开机恢复
   ├─ data/                     配置、文件夹检查
   └─ ui/                       Compose 界面
```

## 选型

| 部分 | 选择 | 理由 |
|---|---|---|
| 电脑端 | Go 1.27 | 单个 exe，约 9 MB，不依赖 Python 环境 |
| 面板 | 本机网页，用 Edge 应用窗口打开 | 不用带界面框架；只监听 127.0.0.1，网址带随机密钥 |
| 平板端 | Kotlin、Compose、Material 3、OkHttp 5、WorkManager 2.12 | targetSdk 停在 36：到 37 后访问局域网要多申请一项运行时权限 |

## 几个取舍

1. **接口走 HTTPS**。自签名证书，配对时平板记住指纹，之后只认这一张。原因是 token 能读整个库，在公用 Wi-Fi 上不能明文传。
2. **`/api/manifest` 附带忽略规则和读不了的文件**：`{id, vault, ignore, unreadable, files}`。平板需要忽略规则才知道哪些本地文件不能删；`unreadable` 是电脑上存在但被占用的文件，平板不得据此删除。
3. **修改时间不参与判断内容是否相同**。平板记录每个文件落盘时的大小、时间和哈希，三者没变就信记录，变了就重算 SHA-256。这样不依赖共享存储能否写入修改时间。
4. **大批删除要确认**。一次要删 30 个以上且超过三成时先停住。单纯改名或移动不算。

## 接口

| 接口 | 鉴权 | 说明 |
|---|---|---|
| `GET /api/ping` | 无 | `{app, device, version, id, state}` |
| `POST /api/pair` | PIN | 入参 `{pin, device_name, device_id}`，返回 `{token, id, device}` |
| `GET /api/manifest` | Bearer | 见上。索引未完成或库不存在时返回 503，绝不返回空清单 |
| `GET /api/file?path=` | Bearer | 流式下载，支持 Range。文件和清单对不上时返回 409 |

UDP 27126：电脑每 2 秒在每块真实网卡上广播一次；收到 `obsidian-lan-sync?` 时立即单播应答。

## 安全约定

- 下载先写 `.sync_tmp`，大小和 SHA-256 都对上才原子替换。途中断网，原文件不变。
- 全部下载完才删除多余文件；中断则不做这一步。唯一例外：文件和文件夹重名冲突时，挡路的旧文件会先删。
- 电脑端下载接口三道检查：路径必须规范、必须在清单里、只能经 `os.Root` 打开。不跟随符号链接和目录联接。
- 平板落盘前再查一次路径，不写出镜像文件夹。
- 镜像文件夹带标记文件 `.modu-mirror`。非空且没有标记的文件夹，用户确认前不会动。
- 全部设备共用一个 token，“解除”会让所有平板同时失效。
- 首次配对时，手动输入地址的方式没有指纹可核对，信任的是当时连上的那台电脑；自动发现和扫码会先核对指纹。

## 忽略规则

写在 `data/config.json` 的 `ignore` 里，是 `.gitignore` 的子集：`name` 匹配任意层级，中间带 `/` 从库根算起，结尾 `/` 只匹配文件夹，支持 `*` 和 `?`。改完重启程序。新增忽略后，平板上已有的对应文件会保留，不会被删。
