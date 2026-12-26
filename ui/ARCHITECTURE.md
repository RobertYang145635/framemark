# FrameMark 模块边界与批量导出

应用沿用一个 Gradle 模块 `:composeApp`。两端共享 Kotlin 规则，桌面和 Android 各自实现文件、相册与原生渲染。下表中的目录均相对于各源码集的 `kotlin/com/framemark/native/`。

| 职责 | 主要入口 | 依赖边界 |
| --- | --- | --- |
| 模板和控件定义 | `catalog/model/` | 卡片、控件、IR 槽位映射只需要标准库和 JSON 读取器。品牌目录和预览资源读取另放在 `catalog/logo/` 和 `catalog/PreviewAssets.kt`。 |
| 工程、任务和文档 | `product/Project.kt`、`Batch.kt`、`SessionStore.kt`、`DocumentAssets.kt` | 共享模型只依赖标准库和 `util/json/`。文件系统接口在这里定义。平台适配器位于 `workflow/storage/` 与平台源码集。 |
| 渲染契约 | `engine/contract/` | 描述设计快照、文字槽位、水印、渲染请求和返回值。只依赖模型和标准库。转换逻辑在 `engine/DesignAdapter.kt`。 |
| 批量规则与持久化 | `workflow/batch/` | 决定哪些任务可以入队、如何去重、何时发布状态。只依赖模型和标准库。调用者提供恢复检查和状态回调。 |
| 平台调度 | `workflow/PhotoBatch.kt`、桌面端 `workflow/DesktopProjectController.kt` | 手机按资源限制并发，桌面串行。两端共用 `BatchSession`，渲染期间不持有队列写锁。 |
| 导出结果 | `workflow/NativeRender.kt`、`ExportResult.kt`、`GalleryPublication.kt` | 区分文件提交与相册发布。MediaStore 的查询、写入和清理由 Android 的 `engine/AndroidGalleryPublisher.kt` 负责。 |
| 显示和操作 | `shell/batch/`、`shell/project/`、`shell/preview/`、`ui/preview/` | 读取状态，提交用户操作。读取队列行不写水印缓存。库缩略图和舞台预览分别管理显示资源。 |

## 队列写入约定

1. 每个活动队列由一个 `BatchSession` 管理。首次读取只有确认文件不存在时才从空队列开始。解析失败、权限异常或版本不兼容都会阻止写入。重新读取成功后才解除保护。旧格式需要明确识别并在迁移前复核。
2. 提交、重新导出、重试、清除和删除均先计算候选状态。临时文件通过长度、内容摘要与结构校验，替换成功后才更新界面和计数。重新导出对旧记录的移除和新任务的加入使用同一次写入。
3. 任务先落盘为运行中，再使用入队时固定的原图、设计、水印、文件序号与目标目录。选了水印却无法取得正确素材时结束该任务，禁止退回无水印导出。
4. 渲染先写临时成片。队列保存目标路径、长度、摘要和输入标识后，引擎才能提交成片。重启时只有输入标识与成片内容均匹配才恢复为完成。其余中断任务回到待导出。
5. 本地完成后再记录相册结果。相册失败或结果未确认时，单独重试发布，先复核本地文件。清除任务记录不删除照片或已导出的文件。

## 文档兼容和回退

工程与队列分别判断是否切换格式。首次出现重复素材时，新文档将水印字节或画布内嵌图片集中保存。各张照片仍各自记录位置、尺寸、旋转和透明度。工程和队列各有一份资源表，编辑工程不会改变已排队的设计。预设和引擎请求继续使用独立的内嵌参数。

| 内容 | 原路径 | 新路径 |
| --- | --- | --- |
| 工程 | `project.json` | `project.v2.json` |
| 队列 | `batch-queue.json` | `batch-queue.v2.json` |

首次切换会校验完整的编解码结果，保留旧文件。此后即使清空队列或移除最后一个重复素材，仍以新版文件为准。新版损坏时停止读取和写入，避免把旧记录当成最新状态。单文档仍有 50 MiB 上限，多份不同的大图仍可能超限。

大批量导出期间，如果队列已使用新版格式且素材编码量达到 256 KiB，任务进度会引用同目录的 `batch-queue.v2.assets.json`。程序先写好素材并校验，再原子替换队列主文件。恢复时两份文件必须匹配，合计仍受 50 MiB 上限约束。所有任务结束后，程序先写回完整队列，再清理已核实的临时素材。暂停或中断时请一并保留这两份文件。

**回退前先退出应用并备份整个数据目录。** RC61 只认识原路径，旧文件只代表切换前的状态，可能包含当时尚未完成的任务。不要在同一数据目录交替运行两个版本，也不要靠删除新版文件回退。当前没有将新增记录无损降回旧格式的转换工具。

## 回归入口

在已配置好工程工具链的 `ui` 目录运行以下命令。

```powershell
gradle :composeApp:desktopTest :composeApp:compileReleaseKotlinAndroid
```

- `BatchPersistenceTest` 、`DocumentAssetsTest` 和 `BatchAssetFileTest` 检查读写保护、新旧文档、重复素材与迁移中断。
- `BatchSessionTest` 和 `BatchOutputTest` 检查重新导出、并发水印、失败回滚、成片恢复和相册重试。
- `ExportCommitProtocolTest` 检查命名冲突、输出回执和内容被替换后的行为。
- `LayerDirectionKonsistTest` 检查整个项目的导入方向。`FeatureBoundaryKonsistTest` 对模型、渲染契约和批量规则再限制允许的依赖。同级包也需要遵守这些限制。

这些测试无法代替 Android 真机的相册权限、进程终止、手势流畅度或 Windows 窗口交互验收。
