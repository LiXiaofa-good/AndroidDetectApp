# AndroidDetect

Android 端目标检测推理与性能基准测试应用。基于 ONNX Runtime，可在真机上加载 ONNX 格式的检测模型（如 YOLO 系列），对本地图像数据集进行批量推理，输出延迟统计、配对分析，并可选结合 YOLO 格式 GT 标注计算精度指标，最终导出结构化实验报告。

## 功能特性

- **模型管理**：导入一个或多个 ONNX 模型（单模型 / 双模型对比实验），可设置显示名、固定输入尺寸与输出节点解析格式。
- **批量评测**：扫描含 `images/test` 与 `labels/test` 的 YOLO 数据集根目录，也支持直接选择图片目录或分别指定图片、标签目录。
- **推理流水线**：Letterbox 预处理、ONNX Runtime 推理（含 XNNPACK）、输出解析、NMS 后处理，EXIF 方向自动处理。
- **性能统计**：逐图延迟计时与配对分析，支持多轮评测取稳定结果。
- **精度评估**：可选开启 GT 匹配，在固定置信阈值下计算首轮预测的检测精度指标。
- **实验报告**：Android 10+ 默认导出至 `下载/AndroidDetect`（每轮一个 ZIP），含 CSV、JSON 与可选 PNG 标注图；Android 8–9 通过 SAF 选择目录写入。
- **记录持久化**：应用内部逐轮保存实验记录与标签快照（Room 数据库），支持历史报告查看与再导出。

## 技术栈

| 模块 | 技术 |
| --- | --- |
| 语言 / UI | Kotlin 1.9、Jetpack Compose（Material 3） |
| 推理引擎 | ONNX Runtime Android（XNNPACK EP，arm64-v8a / x86_64） |
| 持久化 | Room（实验记录）、DataStore Preferences（配置） |
| 异步 | Kotlin Coroutines |
| 序列化 | kotlinx.serialization（report.json / experiment_config.json） |
| 构建 | AGP、KSP、Gradle Wrapper 8.7、JDK 17/21、compileSdk 34、minSdk 26 |

## 项目结构

```
app/src/main/java/com/meaq/androiddetect/
├── MainActivity.kt / AppContainer.kt   # 入口与手动依赖注入
├── benchmark/                          # 后台评测服务
├── data/
│   ├── datastore/                      # 设置持久化
│   ├── db/                             # Room 实验数据库
│   ├── model/                          # 数据模型
│   └── repo/                           # 数据集与模型仓库
├── domain/
│   ├── benchmark/                      # 评测引擎、模型定义、缓存写入
│   ├── dataset/                        # 数据集扫描、YOLO 标签解析
│   ├── eval/                           # GT 匹配、延迟统计、配对分析
│   ├── export/                         # CSV/JSON 导出、检测框绘制、报告生成
│   └── inference/                      # ONNX 引擎、Letterbox、NMS、IoU、输出解析
└── ui/                                 # Compose 界面（home / models / batch / detect / report）
```

## 构建方法

环境要求：JDK 21、Android SDK 34、Gradle Wrapper 8.7。

```bash
# Windows
.\gradlew.bat testReleaseUnitTest assembleRelease

# Linux / macOS
./gradlew testReleaseUnitTest assembleRelease
```

APK 输出路径：`app/build/outputs/apk/release/app-release.apk`。

> 说明：Release 构建当前使用 debug 签名以便直接安装测试（未混淆，保证 ONNX Runtime 反射兼容与结果可复现）。正式发布请替换为自有签名配置。

## 使用指南

1. **导入模型**：在模型管理中导入 ONNX 并设置模型 A；双模型实验再设置 B（显示名须不同，固定输入尺寸须一致）。输出解析不明确时，请检查节点信息并设置实际格式。
2. **选择数据集**：在批量评测页选择含 `images/test` 与 `labels/test` 的根目录，或直接选图片目录 / 分别选择图片与标签目录。注意核对扫描数量与标签匹配情况。
3. **执行评测**：需要精度指标时使用综合对比并开启 GT 匹配；纯性能模式只做计时与配对，不产生逐图精度。勾选"保存原始预测结果"可导出首轮预测框。
4. **导出报告**：测试完成后进入实验报告页。Android 10+ 默认导出至 `下载/AndroidDetect`（每轮一个 ZIP）；选择自选目录可直接写入 CSV 与 JSON；勾选 PNG 时需原图仍可读取。

### 导出数据说明

- `AGGREGATED` 行为汇总行；`UNASSESSED` 表示该预测未参与 GT 匹配，不代表误检。
- 强制退出应用会丢失当前未写完的轮次；旧版仅能恢复设备上仍存在的报告与缓存，以应用内 `RESTORE_NOTICE.txt` 为准。
- 参考量级：491 张图、双模型、3 轮全部成功时，`latency_raw.csv` 2946 行、`paired_latency.csv` 491 行、开启精度时 `detection_results.csv` 982 行（均不含表头）。

## 安装与升级

包名 `com.meaq.androiddetect`，沿用原项目调试签名。已安装相同签名旧版时可覆盖升级；请勿卸载旧版或清除应用数据。若设备提示签名不匹配，请保留原应用并先备份数据。

## 许可证

## License

AndroidDetectApp is released under the MIT License.
See the [LICENSE](LICENSE) file for details.

Third-party libraries and externally supplied model weights
remain subject to their respective licenses.
