# FrameMark（框印）

[框印官网](https://yhy145635.cc.cd/) · [下载与扫码](https://yhy145635.cc.cd/#download) · [RC60 / RC61 迁移](https://yhy145635.cc.cd/#migrate) · [官网分享海报](docs/releases/FrameMark-site.png)

给照片加上相机风格的边框与参数水印 —— 本地处理，Windows 与 Android 共用一套边框与排版。

FrameMark 把照片装进「相机边框」：厂商字标、机型 / 曝光参数 / 拍摄时间按模板排版，可再叠加自定义文字、图片水印与 Logo，导出 JPEG / PNG / WebP。照片、工程与预设都只留在本机，不上传。

[![License MITNC-1.0](https://img.shields.io/badge/license-MITNC--1.0-31634F)](LICENSE)
![Release](https://img.shields.io/github/v/release/RobertYang145635/framemark?color=31634F)

- **平台**：Windows x64 安装包、Android arm64（8.0+）
- **边框**：7 个内容分类、187 款边框，另有无边框模式（厂商 / 文字 / 白边 / 卡片 / 印象 / 色彩 / 简约）
- **工作流**：批量、预设、裁切、图片水印、Logo；Ultra HDR 增益图（源文件带增益图时）
- **技术**：Compose Multiplatform + Kotlin 界面，Rust 渲染与导出
- **许可** [MITNC-1.0（MIT + NO CLAUDE）](LICENSE)

## 下载 0.9.2 正式版

**Android RC60、RC61 请先保留旧版，覆盖安装 RC62 迁移版，并保存本机备份。** 在 0.9.2 正式版的「设置 → 备份与迁移」中选择 ZIP，核对后再切换。检查照片、预设、水印和批量记录都完整后，再决定是否卸载迁移版。[查看迁移步骤](docs/releases/0.9.0-rc62.md)

| 平台 | 安装包直链 | 备用线路 | GitHub | 扫码 |
| --- | --- | --- | --- | --- |
| Android 8.0+ · ARM64 | [下载 APK](https://gh-proxy.org/https://github.com/RobertYang145635/framemark/releases/download/v0.9.2/FrameMark-0.9.2-arm64.apk) | [备用 APK](https://gh-proxy.com/https://github.com/RobertYang145635/framemark/releases/download/v0.9.2/FrameMark-0.9.2-arm64.apk) | [原始 APK](https://github.com/RobertYang145635/framemark/releases/download/v0.9.2/FrameMark-0.9.2-arm64.apk) | [二维码](docs/releases/0.9.2-android.png) |
| Windows x64 | [下载 MSI](https://gh-proxy.org/https://github.com/RobertYang145635/framemark/releases/download/v0.9.2/FrameMark-0.9.2-win64.msi) | [备用 MSI](https://gh-proxy.com/https://github.com/RobertYang145635/framemark/releases/download/v0.9.2/FrameMark-0.9.2-win64.msi) | [原始 MSI](https://github.com/RobertYang145635/framemark/releases/download/v0.9.2/FrameMark-0.9.2-win64.msi) | [二维码](docs/releases/0.9.2-windows.png) |
| Android RC60 / RC61 迁移专用 | [下载 APK](https://gh-proxy.org/https://github.com/RobertYang145635/framemark/releases/download/v0.9.0-rc62/FrameMark-0.9.0-rc62-arm64.apk) | [备用 APK](https://gh-proxy.com/https://github.com/RobertYang145635/framemark/releases/download/v0.9.0-rc62/FrameMark-0.9.0-rc62-arm64.apk) | [原始 APK](https://github.com/RobertYang145635/framemark/releases/download/v0.9.0-rc62/FrameMark-0.9.0-rc62-arm64.apk) | [二维码](docs/releases/0.9.0-rc62-android.png) |

0.9.1 用户请手动下载上方正式版安装包，本次可直接覆盖升级。Windows 用户先退出旧版，再运行 MSI。下载直链和备用线路均使用第三方镜像。文件 SHA-256 见 [0.9.2 更新说明](docs/releases/0.9.2.md) 和 [RC62 迁移说明](docs/releases/0.9.0-rc62.md)。[历史版本](https://github.com/RobertYang145635/framemark/releases)

Windows 和 Android 共享部分模型、布局与文字代码；Windows 通过子进程绘制/编码，Android 通过 JNI 原生库调用，成片一致性需要分别验证。

## 无边框与记录管理

选择「无边框 · 只加水印」可保留原图比例。自由画布支持无边、白边和玻璃三种模式。重新选择无边框会保留现有图层与水印。无边框是独立的编辑模式，原有自由画布工程和预设仍能打开。

手机上直接拖动水印可以移动，拉动角点可以等比缩放，也可以先按住水印再用双指缩放。点空白处取消选择。在空白处用双指缩放照片视图。重叠时点画布上的图层名称轮选，双击文字可以改字。调整完成后，拖动或滑块操作各可一步撤销。

Windows 自由画布的操作方式如下。

- 在右栏添加文字、透明 PNG 或品牌字标。首张 PNG 作为独立图片水印，可更换或应用到全部。继续添加的图片成为自由图层。
- 在照片上直接拖动水印，拉动四个角点等比缩放。九宫格用于快速定位，拖动时按住 Alt 暂时关闭吸附。
- 单击选中，点击空白取消选择。重叠时可按住 Ctrl 点击轮选，也可从图层列表指定要编辑的对象。
- 双击文字或选中后按 Enter 改字。在照片下方输入，Enter 确认，Esc 取消。方向键按原图像素微调，按住 Shift 每次移动 10 像素。
- Delete 删除所选对象，Ctrl+Z 撤销，Ctrl+Y 重做。拖动和滑块调整各在松开后记录一步。画布的操作历史只在当前照片的本次画布编辑中保留。

批量列表中的「移出」和导出队列的「移除」分别管理候选照片与任务。清除已结束记录会保留待导出任务、原图及成片。手机首页移除最近编辑记录会隐藏入口，工程内仍保留照片和设计。

## 当前范围

- `ui/`：共享模型、界面及 Windows/Android 平台适配。
- `engine/e2b/`、`engine/e4-hand/`、`engine/e5/stream-proto/`：Windows IR、手写绘制与导出 worker。
- `bridge/android*`：Android IR、手写与导出原生库。
- `engine/data/`、`contracts/`：卡库、控件和渲染数据契约。
- `scripts/native/`：仓库内构建入口、固定工具版本、来源校验与隔离运行时打包。
- `legacy-web/`：冻结的 Electron/Capacitor 历史实现（原 `src/`、`capacitor.config.json`、`electron.vite.config.ts` 已整体移入），仅用于功能与历史行为对照，不参与产品与构建；原生构建原先从 `src/` 读取的三份控件 JSON 现位于 `bridge/desktop/controls-data/`。

## 构建

先按 [原生构建说明](scripts/native/README.md) 配置工具和校验过的 Skia 归档路径，再执行：

```powershell
.\build-native.cmd --dry-run
.\build-native.cmd
.\build-native.cmd --release --release-qa
```

构建入口不安装或发布应用。`--release-qa` 生成独立包名、debug 签名、关闭验收 Intent 的本地验证包，不能作为正式发行包。必需构建或门禁失败/跳过时返回非零；`--skip-*` 仅用于部分诊断。

## 验证状态

0.9.2 已通过 1,577 项桌面与共享逻辑测试、42 项打包脚本测试。Windows 已核对 MSI 升级范围、4,639 个安装文件和解包启动，未在工作电脑上实际覆盖安装 MSI。

Android 16 实机使用隔离测试包与合成样本，验证了从 RC61 覆盖升级到 RC62、备份、恢复到 0.9.2、取消、损坏备份、工程回切和再次导出。两次 1080 × 810 导出结果的 SHA-256 一致。跨应用传递备份使用 ADB，尚未完整验证系统文件选择器。

[UI 说明](ui/README.md)描述当前调用与本地验证方式；[历史根说明](docs/native-history/README-before-execution-20261102.md)保留整改前的阶段记录，里面的旧计数、路径和构建规则不再作为当前指引。

## 项目许可

FrameMark 的自有代码与文档采用 [MIT + NO CLAUDE License（MITNC-1.0）](LICENSE)，标识为 `LicenseRef-MITNC-1.0`。这是源码可用许可。第 2 条排除了 Anthropic 及条款定义的相关主体。其他使用者遵守条款即可修改、分发和商用，分发时须保留版权声明、许可声明和第 2 条限制。独立用户选择工具的适用范围见第 2(c) 条。

已按 MIT 发布的版本（包括 [v0.9.0-rc61](https://github.com/RobertYang145635/framemark/blob/v0.9.0-rc61/LICENSE)）仍可按随附的 MIT 许可使用。第三方组件与素材保留各自的许可，相关说明见应用内「关于 → 许可与版权」。

Windows 便携包根目录的 `LICENSE` 和 Android 安装包中的 `licenses/FrameMark.txt` 收录项目许可全文。Windows 的 `runtime/legal` 目录收录 Java 运行时许可。

## 更新检查

在「关于 FrameMark → 检查更新」中可切换直连与镜像。更新检查只读取版本信息，照片和工程留在本机。

0.9.2 正式版读取 [stable.json](updates/stable.json)。旧版共享的 [latest.json](updates/latest.json) 为 Android 测试版提供 RC62 迁移包，为 Windows 提供 0.9.2。Android 0.9.1 用户请从[官网下载](https://yhy145635.cc.cd/#download)本次更新。RC61 的弹窗只能显示纯文字，迁移步骤可在浏览器打开官网查看。

## 官网

[官网源码](site) 包含滚动演示、交互样片、下载与旧版迁移说明。开发时可以直接用本地 HTTP 服务打开 site 目录。发布前运行 `node scripts/pack-site.cjs`，它把样式和脚本合到 HTML 里，并同步更新内容安全策略。生成的静态网站位于 `.wrangler/framemark-home/`。[Wrangler 配置](wrangler.jsonc) 已包含这一步。更新安装包时需同步核对官网链接、二维码和 SHA-256。

发布包在 HTML 里带有两张小尺寸封面，浏览器可先显示与屏幕比例匹配的实拍预览，再载入对应分辨率的清晰图片。浏览器支持时优先使用 AVIF，加载失败会回退到 WebP。演示与样片按需加载，点击放大后再取框印直接导出的高清 WebP。更换 site/prints 下的封面或成片后，可用项目依赖中的 sharp 执行 `node scripts/encode-site-previews.cjs`，把生成的轻量预览随源码提交。常规部署无需重新编码图片。

官网用 Panasonic DC-S1 拍摄的晚霞、夜景和荷花，展示框印 0.9.2 导出的成片。可用同一张照片[对比五种落款](https://yhy145635.cc.cd/#preview)，也可以[切换品牌标志](https://yhy145635.cc.cd/#brands)。厂商样式由框印独立复刻，商标归各自权利人所有。

网页图片已移除隐藏的 EXIF 和 XMP 数据。相机原片和签名源文件保留在本地。内嵌字体按各自的 SIL Open Font License 分发，见 [Inter](site/assets/inter-OFL.txt) 和 [Noto Sans SC](site/assets/notosanssc-OFL.txt)。
