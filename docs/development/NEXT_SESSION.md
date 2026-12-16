# 会议记录开发交接

最后更新于 2026-12-16 21:12（北京时间）。HEAD 为 0.4.7 扫码页修复提交（`fix(android): ignore favicon 404 in portal diagnostics`），其下 `720c0bf` 提交了 UI 重构与 0.4.4–0.4.6 候选，`96e6d94` 是 0.4.3 交接文档；本地领先 `origin/main` 17 个提交，尚未推送。工作区干净；线上 Android 仍是 0.4.3，手机安装的是本地候选 0.4.7。

协作约定：用户允许并行分工、旧录音本地测试；以同一台小米主手机采集并提醒，超级岛暂缓；不要读取网页凭据，不要把私人录音/逐字稿上传外部模型；交接中不记录凭据或私人内容。

## 当前状态（先看这里）

| 项目 | 状态 |
|---|---|
| 线上 Android | **0.4.3 / versionCode 13**，2026-12-16 01:12 通过现有更新服务发布 |
| 手机 | **0.4.7 本地修复候选已安装**：21:09:52 通过 ADB 覆盖安装，保留应用数据；型号 2510DRK44C，纯 `arm64-v8a`。尚未复测扫码页 404 是否消失 |
| 服务器更新服务 | `latest.json` = 0.4.3、versionCode 13；APK 31,855,384 字节 |
| 服务器后端 | **未随本次更新**：代码和数据库沿用 2026-12-15 10:59 的 0.4.0 部署 |
| 本机回归 | Android 83 项 JVM 测试全部通过；Python 250 通过、1 跳过 |
| Linux 微信补采 | `meeting-wechat` / `meeting-wechat-inbox` active，登录与真实通知仍未验证 |
| 工作区 | 干净；UI 重构与 `720c0bf`、0.4.7 修复提交均在本地；候选 APK 在 `tmp/`，未发布 |

## Android 与 Windows UI 重构（当前源码含 0.4.6 本地诊断修复候选，未发布）

- 视觉采用暖纸白、墨绿、陶土橙与灰紫提示色。大标题、录音波形和分组留白形成识别度，同时保留清晰导航与常用操作。
- Android 端重做录音、笔记、待办、设置、配对、诊断与课表页面。课表有学期进度、七日切换、单日课程卡片、空课日与冲突提示。用户可从设置进入导入，再按周和日期查看。
- 教务扫码页重整操作栏、提示、状态和网页容器，支持页面横向滚动与缩放，并显示加载、HTTP、网络和证书错误。现有学校域名限制与手动识别逻辑保留。用户截图里的二维码白字遮挡仍待确认，尚未在真机打开学校页面验证是否来自网页渲染。
- Windows Gradio 工作台重做录音导入和学期课表导入布局，保留原有事件绑定、隐私提示与本机编辑逻辑。浏览器中载入虚构课表示例后展开为 39 次上课日期，18 周内的空周与冲突结果均有显示。未确认导出，也未写入真实课表。Gradio 6.30.0 页面生成 166 个组件、54 个事件绑定。
- Android JVM 80 项通过，Python 回归 `250 passed, 1 skipped`，Release 构建成功。`COURSE_UI_PREVIEW=false`，设备预览只在 QA 构建中开启，候选包未混入合成课表入口。当前手机已安装 0.4.5 / versionCode 15，未清除应用数据。
- 候选 APK 位于 `tmp/meeting-notes-0.4.4-ui-redesign-candidate.apk`，与 `android/app/build/outputs/apk/release/app-release.apk` 字节一致。SHA-256 为 `DAC169204BAE1C61FB5171D602A0101BF11D02FEB6FCD48C6BF0CFE34C552C0F`。签名校验通过，证书 SHA-256 与 0.4.3 相同，为 `2665753b688608fd885b4aee2b9175e61a564bdad49b8004f72dd183a1487f49`。线上仍为 0.4.3。
- 真机课表预览截图为 `tmp/course-ui-preview.png`，只包含合成课程数据。
- 真机检查读取了录音首页与合成课表截图。ADB 读取屏幕正常，但 `adb shell input tap` 被系统拒绝，报 `INJECT_EVENTS` 权限不足，因此没能点进设置或教务扫码页。二维码覆盖问题、课表页实际点击路径和各页面滚动细节仍须真机交互验证。桌面浏览器的可访问性树与样例展开流程已检查，浏览器截图接口未能取得图像，桌面视觉细节仍可继续人工检查。
- 主要源码位于 `android/app/src/main/java/com/meetingnotes/app/ui/`、`android/app/src/main/java/com/meetingnotes/app/course/AcademicPortalDialog.kt`、`SemesterScreen.kt`、`SemesterCalendar.kt`，以及 `app/webui.py`、`app/semester_ui.py`。

## 2026-12-16 企微扫码页二次修复（0.4.4 versionCode 14 本地候选，未发布）

- 新截图仍显示学校 CAS 登录页内的企微二维码被裁切，并有白色状态字覆盖。确认 CAS 页面将扫码 iframe 固定为 189×290 CSS 像素；网页同时存在跨域企微扫码页的状态遮罩。应用无法访问或删除跨域页面里的文字。
- `AcademicPortalDialog.kt` 现仅在 `cas.hbc.edu.cn` 主页面注入样式，将外层 `#qrcodeIframe` 调整为自适应宽度与 360–460 CSS 像素高度，并观察 CAS 页面重建该 iframe 的情况。顶部按钮在 CAS 页面显示为「刷新二维码」，底部状态提示也给出刷新指引。此改动意在解决外框裁切并让用户可重新获取二维码，扫码流程仍须实机确认。
- `:app:testDebugUnitTest :app:assembleRelease` 全部成功，80 项 JVM 测试通过，release lint 通过。候选包 `tmp/meeting-notes-0.4.4-cas-frame-fix.apk`，versionCode 14 / versionName 0.4.4，SHA-256 `C7834524463C0F27C89CD5AE379108AE0284D83FFB48E0B5F510DA13D9F6BF8F`。签名证书 SHA-256 为 `2665753b688608fd885b4aee2b9175e61a564bdad49b8004f72dd183a1487f49`，与 0.4.3 相同。
- 该候选包已通过 `adb install -r` 覆盖安装到连接手机，未清除应用数据；线上更新服务仍保持 0.4.3，未发布 APK。ADB 输入注入此前返回 `INJECT_EVENTS` 权限不足，尚未能在手机上打开 CAS 页观察新 iframe 布局，也未扫码或读取课表数据。

## 2026-12-16 用户复测后的扫码页纠正（0.4.4 versionCode 14 本地候选，未发布）

- 用户 19:40 左右的新截图显示二维码区域宽度增大，但可见高度仍不变。此前把 iframe 从学校原设 189px 加宽到 360px，却没有解除 iframe 原有 `scrolling="no"`，因此造成扫码图变大、裁切仍在。撤回该宽度放大是本轮纠正，先前“固定 iframe 是根因”的结论不完整。
- 只读取 CAS 登录父页公开结构/样式，没有请求、输出或记录企微 iframe 的地址、查询参数或二维码内容。确认 iframe 节点有 `scrolling="no"`；登录页使用 `.login-page` 的 overflow 裁切样式和居中、最大高度登录容器。新注入仅在 CAS 主页面放开登录卡片/页面高度限制、允许页面与 iframe 上下滚动，将二维码宽度限制到 240 CSS px、高度提高到最多 520 CSS px，并观察 iframe 尺寸/类名/scrolling 属性变动以重新应用布局。二维码文字遮罩未作移除，因其显示状态/来源仍未真机确认。
- Android JVM 80 项测试通过，Release 构建与 lint 通过，JS 布局脚本语法和关键规则检查通过。候选包 `tmp/meeting-notes-0.4.4-cas-scroll-fix.apk`，versionCode 14 / versionName 0.4.4，SHA-256 `35F136218E2AC49F3433B50C28A7B9147E7AE1B2F4F9363D0157C8952E19F911`，签名证书与线上 0.4.3 相同。已于 `19:50:57` 用 `adb install -r` 覆盖安装，保留应用数据；没有发布线上。
- 尚未对这版进行真机扫码页视觉确认。ADB `input tap` 报 `INJECT_EVENTS` 权限不足，不能代替用户点开课程入口；需手机上重新打开教务网页，确认完整二维码四角/边距、上下滚动和扫码识别。二维码不得解码，不提交凭据。

## 2026-12-16 用户复测显示扫码区空白（20:10 候选，未发布）

- 用户 20:02 截图显示 CAS 登录卡片和企微扫码/账号登录切换条可见，但二维码区域全白。截图拍于 20:10 安装 0.4.4 诊断版之前，不能作为新版本复测结果。
- 后续源码复核发现当时交接所称“撤回 `.login-page` / `.login-container` 改写”与实际源码不符：CAS 样式仍调整了 `#qcodepc`、`.login-page`、`.login-container`。目前保留这些布局样式等待诊断结果，不据截图断言它们就是空白根因。
- Android JVM 80 项测试通过，Release 构建与 lint 通过，布局及诊断 JavaScript 语法检查通过。候选 `tmp/meeting-notes-0.4.4-cas-frame-diagnostics.apk`，versionCode 14 / versionName 0.4.4，SHA-256 `10489742A68E226E9BAD71249C81431DB3B0DC0AE2D329DF91CA8EEFB42B2125`，签名证书仍与线上 0.4.3 相同。于 20:10:16 覆盖安装，未清除数据、未发布。
- 当时需先用 0.4.4 复测；该版本随后被 0.4.5 覆盖。ADB `input tap` 仍受 `INJECT_EVENTS` 限制。不要解码二维码或提交凭据。

## 2026-12-16 企微扫码页诊断版（0.4.5 versionCode 15，本地候选，未发布）

- `AcademicPortalDialog.kt` 的 CAS 父页诊断新增 iframe 可见性、矩形尺寸、视口/祖先裁切、样式注入情况与滚动属性。父页面加载后立即、700ms、1800ms 进行有限重测，并用页面代次丢弃过期回调。不会读取子文档、URL、页面文字、二维码或凭据。
- 被拦截的子框架跳转、嵌入页网络/HTTP/证书错误会显示通用状态，不公开目标地址。状态条还报告当前 WebView 的第三方 Cookie 开关，本次没有更改 Cookie 策略。
- `:app:testDebugUnitTest :app:assembleRelease` 成功，80 项 JVM 测试通过，Release lint 通过。两段注入 JavaScript 通过 Node 语法检查，`git diff --check` 通过。
- 候选包 `tmp/meeting-notes-0.4.5-cas-frame-diagnostics.apk`，versionCode 15 / versionName 0.4.5，大小 31,907,804 字节，SHA-256 `DFD485C94D3F701F198EBD5629B25D292BE21D88D017E1B2696892CB0E9C55D5`。签名证书与线上 0.4.3 相同（SHA-256 `2665753b688608fd885b4aee2b9175e61a564bdad49b8004f72dd183a1487f49`）。已用 `adb install -r` 安装到手机，保留应用数据，未发布。
- 尚未在 0.4.5 上打开扫码页。需用户重新打开教务入口后复测并提供底部状态与扫码区截图。不要解码二维码、读取或提交凭据。

## 2026-12-16 企微扫码框高度修复候选（0.4.6 versionCode 16，未发布）

- 用户 20:41 左右提供的 0.4.5 截图显示诊断为 `扫码框 189×0 CSS px`，可见且无裁切，样式注入已应用。由此确认当前白屏首先是 iframe 实际高度为 0；单有 CSS 样式节点并没有令 WebView 中的 iframe 获得高度。`加载事件 0` 可能是监听器安装晚于首次加载，不能据此断定子页没有加载。
- `AcademicPortalDialog.kt` 对 CAS 页面 iframe 增加幂等的行内 `!important` 高度写入，并按视口设置 360–520 CSS px 高度，诊断同时回报计算高度。保留 189 CSS px 扫码宽度和既有跨域隐私边界。
- `:app:testDebugUnitTest :app:assembleRelease` 成功，80 项 JVM 测试通过，release lint 通过；两段注入 JavaScript 语法检查及 `git diff --check` 通过。
- 候选包 `tmp/meeting-notes-0.4.6-cas-frame-height-fix.apk`，versionCode 16 / versionName 0.4.6，31,908,124 字节，SHA-256 `0722F37CCD24B68FB698441996C94B469BEF9E9A06A7AF290EAEF5AD1E3B1586`。签名证书 SHA-256 与线上 0.4.3 相同，为 `2665753b688608fd885b4aee2b9175e61a564bdad49b8004f72dd183a1487f49`。
- 20:50 通过 `adb install -r` 覆盖安装到设备，系统确认 versionCode 16 / versionName 0.4.6，应用数据保留；未发布线上。安装前检查 AudioFlinger 无活动录音客户端。
- **尚未完成真机复测**：更新安装后需重新进入教务扫码页，再检查底部计算高度是否大于 0、二维码区域是否显示。`adb shell input tap` 仍被系统 `INJECT_EVENTS` 权限拒绝，不能替用户点开页面。未读取二维码、iframe URL、网页凭据或正文。

## 2026-12-16 扫码页 favicon 404 误报修复（0.4.7 versionCode 17，本地候选，未发布）

- 用户 21:03 截图显示二维码已可见，但底部状态为「嵌入登录页面资源返回 HTTP 404，可能影响二维码显示。」只读核对 CAS 父页资源（Edge/Playwright 只记录失败资源的域名和路径，不读取二维码）：页面 CSS/JS/图片/字体均返回 200，`https://cas.hbc.edu.cn/favicon.ico` 返回 404。Chromium WebView 会自动请求 favicon.ico，因此该 404 来自浏览器图标请求，不是登录页主体或扫码 iframe 失败。
- `AcademicPortalDialog.kt` 新增 `isIgnorableLoginResource`：忽略 `favicon.ico` / `favicon.png` / `favicon.svg`、`apple-touch-icon*` 与 `.map` 的 `onReceivedError` / `onReceivedHttpError`；仅用于 CAS 页面的资源诊断，主框架、脚本、样式等错误仍显示。域名白名单、手动识别、跨域内容不读取等边界未改。新增 `AcademicPortalTest` 3 项，JVM 共 83 项通过。
- `:app:testDebugUnitTest :app:assembleRelease` 成功（`tmp/build-047.log`），release lint 通过。候选包 `tmp/meeting-notes-0.4.7-favicon-404-fix.apk`，versionCode 17 / versionName 0.4.7，31,909,332 字节，SHA-256 `c935242f82a460b3eb458a25e63bfa7eecdfcf7f17e43938a0dd3c782b699745`；签名证书 SHA-256 与线上 0.4.3 相同，为 `2665753b688608fd885b4aee2b9175e61a564bdad49b8004f72dd183a1487f49`。
- 21:09:52 通过 `adb install -r` 覆盖安装，应用数据保留；安装后系统确认 0.4.7 / versionCode 17，并已启动主界面；线上更新服务仍为 0.4.3，未发布。
- 仍未复测：需在手机上重新进入教务入口，确认底部 404 提示消失并显示扫码框诊断；二维码中心白色文字遮罩在用户截图中仍可见。桌面以 189×460 iframe 验证企微扫码页时布局为标题、二维码和两行提示，没有该遮罩；该遮罩可能是跨域页面在扫码、过期或加载状态下的动态提示，本轮未读取或改动跨域内容，需真机扫码确认是否影响登录。若仍显示 404，则说明是其他子资源，需要记录其 host/path（不记录 query、二维码或凭据）再判断。临时诊断脚本在 `tmp/probe-cas*.py`，仅输出失败资源的 host/path。

## Android 0.4.3（历史发布记录）

- 发布：`dist/会议记录-0.4.3-release.apk`，31,855,384 字节，SHA-256 `bcd0a33bec44aec757af03cf7048edc371423b3dcfad899f5675a1ad84dfe7bf`；签名与 0.4.2 相同（证书 SHA-256 `2665753b688608fd885b4aee2b9175e61a564bdad49b8004f72dd183a1487f49`）。发布脚本 `tmp/release043-publish.sh`，0.4.2 的 APK 与 `latest.json` 备份在 `/var/lib/meeting-notes/backups/pre-043-20261216/` 并已校验。
- 课表导入四入口：教务网页、课表截图、教务文件、粘贴课程列表。
  - **企微扫码登录教务系统**：应用内 WebView 打开学校教务页（当前写死湖北商贸学院 `jwxt.hbc.edu.cn`，仅允许 `*.hbc.edu.cn` 与企微扫码域名，禁止明文/跨站跳转）。用户自行用企微扫码或学校账号登录；进入个人课表、选学期、切到「列表」后手动点「识别导课」，只在该时刻读取当前页表格；不保存登录资料。JS 提取有 512 KB、400 行上限；红色斜体待筛选课程会提示核对或删除。
  - **识别课表长截图**：本机 PP-OCRv4 mobile + ONNX Runtime，模型在 `android/app/src/main/assets/ocr/`（约 10.6 MB），完全离线。长图按 384 像素条带分段解码，按表格线推断星期/节次/周次，处理合并单元格、缺失分隔线、同节次多门课、单双周/不连续周段、拼接断行；结果写入可编辑文字框，识别失败提示对照原图裁剪。此前对示例原图（约 1156×15290）的回放结果为 24 条排课记录 → 展开 126 次课，其中一处星期缺失、一处标题被拼接截断，导入预览会提示核对。
  - **按节次导入**：课程明细支持「节次」列；勾选「按节次填写学校作息」后从第 1 节起逐行填 `08:00-08:45`。识别结果只有节次时会自动展开作息填写框。校验范围 1~53 周、每节起止递增、节次与显式起止时间一致、单双周与周次一致、最多 5000 次课。
  - 预览：显示有课周数、首末周、时间重叠提示；「返回修改」保留刚才的识别/粘贴内容与作息，「放弃预览」丢弃本次预览，原有已保存课表在确认前不变。
- 记住：合并单元格、缺线、多课程同节、断行等仍可能识别错，**识别结果和学校作息必须真机核对**；页面结构或学校教务系统变化也可能让网页识别失效。
- 包体：onnxruntime 自带 4 种 ABI，全量约 63 MB；`defaultConfig` 增加 `ndk.abiFilters = ["arm64-v8a"]` 后降到 31.9 MB。若要支持 32 位设备或 x86 模拟器需先移除该限制。

### 本次已验证

- Android：13 个测试类、75 项 JVM 测试全部通过（`tmp/build-043.log`），含 OCR 离线识别、真实长截图回放、节次导入。aapt2 确认包名 `com.meetingnotes.app`、versionCode 13、versionName 0.4.3；apksigner 确认签名与 0.4.2 一致。
- Python：`250 passed, 1 skipped`（`tmp/regression-043.log`）。
- 发布后经 `https://meeting-server.taile31a22.ts.net` 实际读取 `/api/v1/app/latest` 得到 0.4.3，完整下载 APK 并核对 SHA-256 一致；`/health` ok。`meeting-notes`、`meeting-wechat`、`meeting-wechat-inbox`、`napcat` 均 active、NRestarts=0，未重启、未改配置。
- 手机：ADB 只读确认 0.4.2 于 01:20 更新到 0.4.3（版本名与 versionCode 均 13）。01:45 查看 Tailscale 时 `redmi-k90` 显示 offline（上次约 01:20），应用如需联网先确认手机 Tailscale 在线。
- 0.4.3 阶段真机交互回归曾因手机离线未开始。当前设备已重新连入 ADB，安装的是未发布的 0.4.6 本地候选版；本轮仍受 `input tap` 权限限制，扫码页交互未完成。

### 尚未验证（真机功能）

ADB 输入注入被系统限制，因此 0.4.6/0.4.7 扫码页与各页面点击路径还没有真机交互复测。0.4.7 仍需确认底部 404 提示是否消失；教务网页二维码中心白字遮挡、企微扫码登录、列表结构与提取结果也未确认。课表导入后的保存/重开、深色模式、大字体布局及取消对话框后的编辑保留行为需继续实测。长截图 OCR 的真实识别质量（合并单元格、缺失分隔线、同节次多门课、单双周、拼接断行、超长图耗时/内存）仍须核对。旧功能（通知采集、离线重试、提醒、小组件）在 0.4.3 上也未做真机回归。

## 服务器与部署现状

- 更新服务只替换了 `/var/lib/meeting-notes/app/latest.apk` 与 `latest.json`，元数据为 0.4.3；发布暂存目录 `/opt/meeting-notes/.release-043-20261216/`。
- 后端代码与线上只差一处：本地 `server/routers/agent_chat.py` 多只读接口 `GET /api/v1/agent/chat/review`，线上仍返回 404；手机 0.4.3 不调用它。其余 `server/` 文件哈希与线上一致。`deploy/install-server.sh` 本地与线上不同（补采相关），均未部署。
- 发布后端前先备份 `server/` 与数据库副本到 `/var/lib/meeting-notes/backups/pre-<版本>-<日期>/`，验证后再重启 `meeting-notes`；注意长连接退出可能需要 90 秒才会被 systemd 终止（0.4.0 发布时出现过）。参考 `deploy/tasks/002-deploy-control-plane.md` 与 `tmp/release042-publish.sh`/`tmp/release043-publish.sh`。
- SSH 管理程序：`C:\Users\asus\Downloads\AI恋人\deploy\harness`（`node ssh.mjs exec|runfile|put`）；多行脚本写成 UTF-8 无 BOM、LF。交接不记录任何账号密码或配对码。
- Linux 微信补采（2026-12-15 部署）：官方 Linux 微信 4.1.13.29 + 自写桌面通知接收；`meeting-wechat` 私有 Xvfb/D-Bus（内存回收 440 MiB、硬上限 600 MiB、CPU 0.8 核），`meeting-wechat-inbox` 走 Unix socket、白名单、内存上限 100 MiB；未新增公网端口。只接收桌面通知，约 40 秒去重，只写「待确认」，手机不会立即弹窗。登录入口为项目根目录 `服务器微信登录.bat`（需用户手机扫码），`health.json` 登录字段固定 `unverified`，真实登录与通知覆盖待测。曾只读采样：2 核/1736 MiB，微信服务约 262 MiB，CPU 空闲 98–100%，未 OOM；登录后峰值未知。

## 已知问题与风险（下次开工前可复核）

1. 消息采集不能保证 100%：微信无系统通知、隐藏正文、图片/语音、免打扰群、合并通知都可能漏；Linux/Windows 补采也只覆盖部分。
2. 服务端去重风险（规划时复现）：同一会话跨天相同文字、或同文不同时间（如「今天 15:00 前交…」与「16:00 前…」）可能被误合并，是否在 0.4.x 修复需跑对应复现测试。
3. 三套存储并存：CaptureBuffer（SQLite）、TodoStore（AtomicFile/JSON）、Reminders（SharedPreferences）；规划迁到统一 Room；离线 409 冲突目前可能清除待同步操作。
4. 提醒模型依赖「截止前 15 分钟/稍后 10 分钟/早上 8:30」；只有日期没有时间的事项可能没有独立闹钟，需要区分发生/截止/准备/出发/提醒时间。
5. 身份与上下文判断仍以关键词/正则为主；群昵称、角色、组别、省略上下文、改期/取消识别仍不足。
6. 手机 USB 安装独立测试包曾返回 `INSTALL_FAILED_USER_RESTRICTED`；本次 0.4.3 是应用内更新安装。独立回放包（`-PisolatedReplay=true`）真机验证仍需允许 USB 安装。
7. 教务网页导入写死了学校与页面；教务小程序与企微日程可能是两套系统；学校真实页面/字段、扫码流程、合并单元格均待真机验证。
8. 企微智能机器人、企微日程读取、电脑微信窗口补采、网页 AI 交叉核对均仅有合成/本地测试或待授权验证；Windows 微信补采为实验功能，默认关闭。
9. ASR：约 103 分钟录音解码全零；两个 90 秒片段双引擎分歧 52.44% / 58.24%（无人工真值）；9B 本地总结能力差，默认走人工网页 AI 流程。
10. APK 仅 arm64-v8a；OCR 模型与 onnxruntime 使安装包固定约 31.9 MB。

## 下一步建议

1. **复测 0.4.7 扫码页**：在手机上重新打开教务网页，确认底部是否仍显示 404；正常应显示 iframe 高度诊断（如 189×460 CSS px）。再确认二维码白字遮罩是否影响扫码、企微扫码登录和列表提取。若仍有资源错误，记录失败资源的 host/path（不带 query）再判断；若只是白字遮罩且扫码正常，可保留现状或再评估跨域状态页。ADB 输入注入报 `INJECT_EVENTS` 权限不足，无法由主代理代点。
2. 继续检查笔记、待办、设置、配对和不同字体/深色模式下的布局。若可行，补充桌面 Gradio 页面截图的人工视觉复核。本机候选 APK 已在手机安装，测试前不要清除应用数据。
3. 视需要部署服务端只读接口 `GET /api/v1/agent/chat/review`（先备份 server 与数据库，重启后验证 `/health` 与接口 404→200；手机不依赖）。
4. Linux 微信 `服务器微信登录.bat` 扫码登录，观察 24–72 小时内存与通知覆盖；补掉线健康监控和「服务器→手机即时提醒」前先做双端对照统计。
5. 按 [路线图](../personal-assistant-roadmap.md) 推进：统一 Room、离线冲突保护、身份/会话上下文/任务关联、提醒时间模型；ASR 评测（Qwen3-ASR 1.7B/0.6B、Qwen3-ForcedAligner、专业词库、低置信复核）；网页 AI 自动化前先人工验证。
6. 不要 reset 工作区、不要丢弃已有数据；后续发布前确认手机未在录音，并保护应用包与原始记录。

## 常用命令

```powershell
# Python 回归（项目 .venv）
$env:NO_PROXY = 'localhost,127.0.0.1,::1'
& .venv/Scripts/python.exe -B -m pytest -q -p no:cacheprovider tests server/tests --tb=short

# Android：X: 映射到项目根（中文路径直接跑 Gradle 会失败）
$d = 'C:/Users/asus/Downloads/tools'
$env:JAVA_HOME = "$d/jdk-17.0.20.1+1"
$env:ANDROID_HOME = "$d/android-sdk"
Set-Location X:/android
& "$d/gradle-8.9/bin/gradle.bat" :app:testDebugUnitTest :app:assembleRelease --console=plain --max-workers 2 '-Pkotlin.incremental=false'
```

- Gradle 需要读写 `~/.gradle`（native-platform、缓存）；若在 DSH 沙箱中报 `Failed to load native library 'native-platform.dll'`，需在可访问用户目录的模式下运行。不要并行跑 Gradle 和 GPU 推理（曾耗尽内存）。
- 发布 APK 流程：递增 `versionCode/versionName` → 构建并验证版本/签名 → 复制为 `dist/会议记录-<版本>-release.apk` → 备份线上 `latest.apk`/`latest.json` → 上传到 `/opt/meeting-notes/.release-<版本>-<日期>/release.apk` → 参考 `tmp/release043-publish.sh` 执行 `publish-apk` 并校验 `/api/v1/app/latest`、`/api/v1/app/apk?v=<code>`、`/health`。写入 `latest.json` 不需要重启服务。
- 外部验证地址：`https://meeting-server.taile31a22.ts.net`（仅在 Tailscale 内可达）。

## 关键文件

- 交接：本文件；协作文档 `AGENTS.md`；路线图 `docs/personal-assistant-roadmap.md`。
- 使用说明：`docs/wechat-review.md`（补采、课表四入口）、`docs/phone-reminders.md`、`docs/web-summary.md`、`docs/asr-evaluation.md`。
- 0.4.3 课表代码：`android/app/src/main/java/com/meetingnotes/app/course/`（`AcademicImportDialog`、`AcademicPortalDialog`、`AcademicScreenshotOcr`、`AcademicTextRecognizer`、`AcademicGrid`、`AcademicCourseCells`、`SemesterScreen` 等）；模型与许可证 `android/app/src/main/assets/ocr/`。
- 测试：`android/app/src/test/java/com/meetingnotes/app/course/AcademicScreenshotTest.kt` 等；最近日志 `tmp/build-043.log`、`tmp/regression-043.log`、`tmp/release043-publish.sh`、`tmp/ocr-real4.log`。
- 发布包：`dist/会议记录-0.4.3-release.apk`（0.4.0~0.4.2 同级保留，均在 `.gitignore` 中未入库）。
- 服务器：代码 `/opt/meeting-notes`，数据 `/var/lib/meeting-notes`，应用更新目录 `/var/lib/meeting-notes/app`，备份 `/var/lib/meeting-notes/backups/`。

## 历史发布记录

- **0.4.2（2026-12-15 19:47）**：versionCode 12，12,296,802 字节，SHA-256 `ec74bfa5…6f96ef`，71 项 JVM 测试通过；手机整学期课表导入（xlsx/csv/tsv/txt/ics、粘贴、系统日历），备份 `/var/lib/meeting-notes/backups/pre-042-20261215/`。
- **0.4.1（仅本地构建）**：versionCode 11，SHA-256 `BE97CAEF…6BB95`，57 项 JVM 测试；`LocalCheckWorker` + `CaptureBufferState.localPending`（入队与待识别 ID 同事务、启动/重连恢复、离线重试、同会话顺序、待识别项不被上传清除）、通知前文解析、选文补录（ShareActivity）、系统日历读取；独立回放包因 USB 安装受限未执行。
- **0.4.0（生产）**：versionCode 10，SHA-256 `62E4DC3B…1F740`；SQLiteOpenHelper 事务队列、AtomicFile 待办、重连回补、诊断、身份配置、离线规则、闹钟、下一件事和小组件；服务端新增来源编号、手机/电脑待办合并与手改/已关闭保护、`supports_phone_actions`。
- **2026-12-15 10:59 控制面发布**：备份 `/var/lib/meeting-notes/backups/pre-040-20261215/`（server.tar.gz、meeting.db、retry.db、preview.db、旧 latest.apk/json，均校验）；数据库副本连续迁移两次通过；线上检查 31 条笔记、34 条录音、34 个任务、21 条待办原字段未变；首次校验曾把过期缓存计入持久数据触发回滚；旧进程等待连接关闭 90 秒后被 systemd 终止。经 Tailscale 验证下载包逐字节一致。Koishi 当时 inactive，NapCat 与 Tailscale 正常。
- **更早**：转写默认 FunASR、备用 faster-whisper；转写与 AI 总结解耦，默认保存逐字稿，网页 AI 人工提交/导回，本地 Ollama 可选；详情见 `docs/asr-evaluation.md`、`docs/web-summary.md` 与 Git 历史。
