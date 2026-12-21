# 教务网页提取回归

在项目根目录运行以下命令。

    node android/app/src/test/js/academic_portal.test.cjs

需要 Node.js 和已安装的 Chromium 浏览器。脚本默认使用 Windows 下的 Google Chrome，也可以通过环境变量指定其他 Chrome 或 Edge 可执行文件。

    $env:CHROME_BIN = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe'
    node android/app/src/test/js/academic_portal.test.cjs

测试只使用 Node.js 内置模块，不需要安装 npm 依赖。运行时直接加载生产 academic_portal.js，在独立临时浏览器配置中验证三十组合成 DOM。覆盖列表及合并单元格、七日网格、常见学校课程卡片、同源 iframe、自动切列表、自动查询、隐藏内容排除、来源校验和脚本异常。

明确钟点回归覆盖节次单元格旁的时间、独立起止列、时间范围列和课程卡片的时间标签。全角数字及标点会规范化；不同来源时间冲突、合并单元格仅提供部分时间或含输入控件时，不猜测课程钟点，保留节次供后续核对。

学校列表回归包含实际使用的「课表信息」表头、换行的「节次」表头、星期及节次 rowspan、多个 p/span 字段与「周数：第9周」。同时验证同日同节的不同课程行全部保留、一个单元格内的多个课程详情不丢失，以及跨行复用的同一详情单元格只读一次。所有课程和人员名称均为合成内容。

HTML 变体另覆盖独立 thead/tbody、rowspan=0、隐藏课程行和嵌套布局表格。异常注入用例验证列表、网格、表格行、待筛选样式和扫描阶段的诊断。诊断只返回固定阶段名称 errorPhase 与标准异常类型 errorName，不返回异常消息、调用栈、页面正文或 URL。

原型兼容回归模拟学校实际替换的 Array.prototype.some/filter，回调参数按索引、元素的顺序传入，同时模拟始终返回 true 的 every。生产提取器使用局部 for 循环实现判断和过滤，不修改学校的任何原型。回归验证列表、待筛选及其他课程标记和网格字段仍完整可读。

如需回放历史提取脚本，可设置 ACADEMIC_PORTAL_SCRIPT 为本机脚本路径。测试仍在隔离浏览器中执行，不覆盖生产文件。

页面与浏览器配置保存在系统临时目录中，完成后自动删除。测试不访问学校账号，不加载私人课程，也不使用正在运行的浏览器配置。JVM 接收、超时和重试测试位于 AcademicPortalTest.kt，由 Gradle 单元测试任务运行。
