# 聆序 iPhone 端（SwiftUI 原生）

仅 iPhone 的 iOS 客户端，面向 iOS 17+，竖屏、仅 `TARGETED_DEVICE_FAMILY = 1`，不包含 iPad / Mac（Catalyst）形态，也不依赖 Mac 端任何程序。服务端沿用仓库现有的 Python API（`https://lingxuapp.asia/meeting`）。

> 版本：`0.1.0 (1)`，Bundle ID 占位为 `com.meetingnotes.app.ios`（可在 Xcode 或构建参数里改成你自己的）。

## 重要：当前状态

- 本源码已在 GitHub Actions 的 `macos-15` 运行器上用 `xcodebuild` 验证：`.github/workflows/ios-build.yml` 在推送到 `main` 时自动编译 iOS 模拟器目标，并归档产出**未签名 `.ipa`**发布到滚动预发布 Release。
- **未签名 `.ipa` 下载地址**：<https://github.com/yuvan-bit/meeting-notes/releases/download/ios-unsigned/LingXu-unsigned.ipa>（随每次 `main` 构建覆盖更新，需用 Sideloadly / AltStore 以 Apple ID 自签后安装；免费账号签名约 7 天过期）。
- 仍**未在真机上运行验证**：签名、描述文件、Keychain、麦克风与相册权限等真机行为都未测试，遇到问题把 Xcode 或 Sideloadly 的报错贴出来即可逐条修。

## 云端构建（GitHub Actions）

`.github/workflows/ios-build.yml` 在推送到 `main`（改动涉及 `ios/**`、工作流或 `.github/scripts/**`）或手动触发时运行两个作业，均不签名、不需要任何证书：

- `simulator-build`：`macos-15` 上 `xcodebuild -project ios/LingXu.xcodeproj -scheme LingXu -configuration Debug -sdk iphonesimulator -destination 'generic/platform=iOS Simulator' CODE_SIGNING_ALLOWED=NO build`，只做编译校验。
- `unsigned-ipa`：`xcodebuild archive -configuration Release -sdk iphoneos -destination 'generic/platform=iOS' CODE_SIGNING_ALLOWED=NO` 归档，取 `Products/Applications/LingXu.app` 打成 `Payload/` 结构 zip 即 `LingXu-unsigned.ipa`，上传为 workflow artifact，并覆盖上传到 tag 为 `ios-unsigned` 的预发布 Release（含 `.sha256`）。
- 任一作业失败时，会用 `GITHUB_TOKEN` 调用 `.github/scripts/report-ios-failure.py` 自动创建或评论 Issue（`iOS 模拟器编译失败（main）` / `iOS 未签名包构建失败（main）`），内含提交号、运行链接与去重后的 `error:` 行；模拟器作业恢复通过后会自动关闭对应 Issue。
- 工作流日志下载需要仓库管理员权限；匿名可读的是运行结论、Issue 与 Release 资源。
- 公开仓库 Actions 免费；若改成私有仓库，macOS 运行分钟按 10 倍计入免费额度（2000 分钟/月）。单次两个作业合计约 2~4 分钟。

## 已实现（首个可运行版本）

| 模块 | 说明 |
| --- | --- |
| 登录 / 邀请注册 | 与 Android 相同流程：`账号会话` → `申请手机配对码` → `pair` 换取设备 token → `logout` 结束账号会话；设备 token 存 Keychain |
| 今日页 | 日期 / 问候语 / 右上角个人主页入口（显示头像，无头像回退昵称首字）/ 今日简报 / 下一条待办 / 快捷入口 |
| 录音 | `AVAudioRecorder` 录制单声道 16 kHz AAC `.m4a`（与 Android 一致），支持暂停 / 继续 / 停止保存；配置了后台音频，可在后台继续录 |
| 上传 | 与 Android 相同的分片续传：`POST /recordings` → `GET chunks` → 逐片 `PUT`（`X-Chunk-SHA256`，失败重试）→ `complete`；本地记录与进度持久化，启动时自动恢复未完成上传 |
| 笔记 | 列表（搜索 / 会议·课程筛选 / 加载更多）/ 详情（摘要 + 整理稿 Markdown 轻量渲染）/ 上传完成后自动刷新 |
| 待办 | 待办 / 已完成分组，勾选完成、恢复、删除，新建待办（标题 + 备注） |
| 我的 | 头像选择本地图片 → 拖动 / 双指缩放 / 滑杆缩放自由裁切 → 512px JPEG 上传；`PhotosPicker` 选图；昵称修改；退出登录；资料与头像缓存 |
| 我的（续） | 头像或昵称保存后通过共享 `AppModel` 立即同步到今日页右上角入口 |

未做（Android 有而 iPhone 0.1.0 尚无，按优先级后续补）：

- 课程表 / 学期、教务门户 WebView、导入课表
- 聊天通知采集（Android 专属能力）、聊天问答 / 知识面板
- 本地 OCR / ONNX 离线模型、离线转写队列
- 个人同步、学期发布、应用内更新检查
- 笔记附件下载、笔记 AI 追问、分享
- 后台长时上传（目前退出 App 后上传会暂停，回到前台自动续传）
- 录音自动标题中的课程名匹配（目前只生成 `yyyy-MM-dd HH:mm`）

## 在 Mac 上构建与安装

### 方式一：Xcode 图形界面（推荐首次使用）

1. 把仓库里的 `ios/` 目录拷到 Mac。
2. 双击打开 `ios/LingXu.xcodeproj`。
3. 选中 `LingXu` target → **Signing & Capabilities**：
   - 勾选 **Automatically manage signing**；
   - **Team** 选择你的 Apple ID / 开发者团队；
   - 把 **Bundle Identifier** 改成你账号下唯一的值（例如 `asia.lingxuapp.ios`）。
4. 连接 iPhone（需在手机上信任电脑并开启开发者模式：设置 → 隐私与安全性 → 开发者模式），选择该设备后点 **Run**。免费 Apple ID 签名 7 天有效。
5. 出安装包：**Product → Archive** → 在 Organizer 中选择分发方式：
   - **Development**：导出 `.ipa`，用 Xcode / Apple Configurator 安装到已登记的设备；
   - **Ad Hoc**：需要付费开发者账号并登记设备 UDID；
   - **App Store Connect / TestFlight**：需要付费开发者账号与 App Store Connect 记录，上传后通过 TestFlight 安装（长期使用最省事）。
6. 首次在真机录音时，系统会弹出麦克风权限，请选择“允许”。

### 方式二：命令行一键归档导出

在 Mac 上执行（脚本会先 `archive`，再 `-exportArchive` 导出 `.ipa`）：

```bash
cd ios
chmod +x build-ipa.sh
TEAM_ID=你的TeamID ./build-ipa.sh
# 产物：ios/build/ipa/*.ipa
```

- Xcode 16+ 若提示 `method` 无效，改用 `METHOD=debug`（开发签名）或 `METHOD=release-testing`（TestFlight）/ `METHOD=app-store-connect`。
- 免费 Apple ID 在命令行归档时，建议先在 Xcode 里给该项目手动选一次 Team 并成功 Run 过一次，确保描述文件已生成。

### 安装到 iPhone

- **数据线**：`xcrun devicectl device install app --device <设备ID> build/ipa/LingXu.ipa`（Xcode 15+），或用 Apple Configurator / Xcode Devices 窗口拖入；
- **TestFlight**：适合给多台手机、长期使用；
- 未签名的 `.ipa` 无法直接安装，必须经过你的签名流程。

## 首次登录

与 Android 正式版一致：使用已注册账号的邮箱 + 密码登录，登录成功后 App 会自动向服务器申请一次性配对码并把这台 iPhone 绑定到该账号（一台手机绑定一个账号，重新登录保留原资料归属）。Debug 构建在登录页展开“开发连接选项”，可修改服务器地址与设备名称。

## 目录结构

```
ios/
├── LingXu.xcodeproj/          # 手写的 Xcode 工程（objectVersion 56，兼容 Xcode 14+）
├── LingXu-Info.plist          # 仅 iPhone、竖屏、麦克风权限、后台音频
├── build-ipa.sh               # macOS 归档 + 导出 ipa 脚本
└── LingXu/
    ├── LingXuApp.swift        # @main，根视图切换登录 / 主界面
    ├── AppModel.swift         # 会话、登录配对、资料 / 头像缓存、未授权处理
    ├── Theme.swift            # 纸墨色板、卡片 / 输入框样式、头像圆
    ├── Core/
    │   ├── APIClient.swift    # 所有服务端接口（URLSession async/await）
    │   ├── Models.swift       # 服务端 DTO（snake_case 自动转换）
    │   ├── KeychainStore.swift
    │   ├── SessionStore.swift
    │   ├── LocalRecordingStore.swift
    │   ├── AudioRecorder.swift
    │   ├── UploadManager.swift
    │   ├── RecordingTitle.swift
    │   ├── DateText.swift
    │   └── ImageSupport.swift
    └── Features/
        ├── LoginView.swift
        ├── MainTabView.swift
        ├── TodayView.swift
        ├── RecordView.swift
        ├── NotesView.swift
        ├── NoteDetailView.swift
        ├── MarkdownLiteView.swift
        ├── TodosView.swift
        ├── ProfileView.swift
        └── AvatarCropView.swift
```

## 接口对照（便于排查）

| 功能 | 请求 |
| --- | --- |
| 登录 | `POST /api/v1/accounts/login` |
| 申请注册验证码 | `POST /api/v1/accounts/registration-codes`（202） |
| 注册 | `POST /api/v1/accounts/register` |
| 申请手机配对码 | `POST /api/v1/accounts/pairing-codes`（账号会话 Bearer） |
| 换取设备 token | `POST /api/v1/pair` |
| 结束账号会话 | `POST /api/v1/accounts/logout` |
| 个人资料 | `GET/PUT /api/v1/accounts/profile` |
| 头像上传 / 删除 / 读取 | `PUT/DELETE /api/v1/accounts/profile/avatar`、`GET /api/v1/images/{id}?thumbnail=true` |
| 今日简报 | `GET /api/v1/briefings/latest` |
| 笔记 | `GET /api/v1/notes`、`GET /api/v1/notes/{job_id}` |
| 待办 | `GET/POST /api/v1/todos`、`POST .../{id}/complete|reopen`、`DELETE .../{id}` |
| 录音分片上传 | `POST /api/v1/recordings`、`GET .../{id}/chunks`、`PUT .../{id}/chunks/{idx}`、`POST .../{id}/complete` |

## 后续建议

1. 先在你的 Mac 上编译一次，把报错（如有）发我，我按 Xcode 实际编译结果修正到可运行。
2. 跑通录音 → 自动上传 → 笔记详情 → 待办 → 头像裁切同步这条主链路后，再按上表补齐课程表、离线缓存、后台续传等 Android 已有能力。
