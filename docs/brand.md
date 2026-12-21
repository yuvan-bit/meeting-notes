# 聆序 · Lingxu

记录，让日常有序。

「聆」代表聆听、捕捉与记录，「序」代表把声音、笔记、课程和行动整理成可继续的日常。中文产品名为 **聆序**，英文为 **Lingxu**；英文眉题可使用 LINGXU，桌面工作台名称为「聆序 · 个人工作台」。

![聆序视觉](../assets/brand/lingxu-brand-sheet.png)

图形由两片舒展的纸页和一角暖金构成，中间保留清晰的书脊留白。左页沉静、右页明亮：一页收拢，一页展开。图形不包含文字，便于在托盘、圆形桌面图标与系统主题图标中辨认。

| 用途 | 色值 |
| --- | --- |
| 主色 / 墨绿 | `#163C35` |
| 图标上沿 | `#245046` |
| 图标下沿 | `#102F2B` |
| 纸页 / 暖白 | `#F5F1E8` |
| 左页 / 灰绿 | `#BACBBE` |
| 折角 / 香槟金 | `#D5B57A` |

## 素材与重建

- 可编辑源：`assets/brand/lingxu.svg`（原创路径，108 × 108 坐标）。
- 桌面与网页：`assets/app_icon.png`（1024 × 1024，透明圆角），`assets/app.ico`（含 16–256 px 的 10 个尺寸）。
- Android：`drawable/ic_brand_mark.xml` 用于配对和设置；`ic_launcher_foreground.xml` / `ic_launcher_background.xml` 用于自适应桌面图标；`ic_launcher_monochrome.xml` 用于系统主题着色。`mipmap-anydpi-v26` 与 `v33` 分别提供普通和主题版本，圆形入口同步。
- 视觉说明图：`assets/brand/lingxu-brand-sheet.png`。图中字体取自运行机器的系统字体，不作为商标字形或应用依赖分发。
- 重建桌面素材：`.venv/Scripts/python.exe tools/render_brand_assets.py`，仅依赖项目已有 Pillow。Android 原生矢量与 SVG 使用同一组图形坐标和配色；修改标记时需同步三份矢量，单色版保留纸页轮廓与书脊。

应用内不要给彩色标记施加单色 tint。Android 前景保持在中心安全范围内，四周留足遮罩与动画空间；不要把中文名称缩进桌面图标。

本轮更新可见品牌、图标和快捷方式；包名、签名、数据路径、旧导出协议、任务与互斥标识保持兼容。历史版本与技术文档中的原项目名保留，避免混淆已有安装和记录。
