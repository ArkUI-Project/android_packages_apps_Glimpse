# ArkUI 相册端侧模型

相册的照片文字识别、预览文本选择和主题分类在设备上运行。图库会在打开时为可见照片做增量分析，结果存在应用私有目录。隐藏照片和回收站内容不会进入搜索。照片内容更新后，旧的索引结果会被替换。

## PP-OCRv4 照片文字识别

把以下三个文件，以及 Apache-2.0 的 `LICENSE` 和上游归属 `NOTICE` 放入源码树的 `vendor/arkui/album_ai_models/ocr/`。将本目录的 `Android.bp.template` 另存为同目录下的 `Android.bp`，并复制本目录的 `album-ai-ocr.mk`。K60 产品配置在这个 Make 文件存在时加入三项预置，产物路径为 `/product/etc/arkui/albums/models/`。

| 文件 | SHA-256 |
|---|---|
| [ch_PP-OCRv4_det_infer.onnx](https://huggingface.co/SWHL/RapidOCR/resolve/1cfba2e90fc938db55889873735088de210cc173/PP-OCRv4/ch_PP-OCRv4_det_infer.onnx) | `d2a7720d45a54257208b1e13e36a8479894cb74155a5efe29462512d42f49da9` |
| [ch_PP-OCRv4_rec_infer.onnx](https://huggingface.co/SWHL/RapidOCR/resolve/1cfba2e90fc938db55889873735088de210cc173/PP-OCRv4/ch_PP-OCRv4_rec_infer.onnx) | `48fc40f24f6d2a207a2b1091d3437eb3cc3eb6b676dc3ef9c37384005483683b` |
| [ppocr_keys_v1.txt](https://raw.githubusercontent.com/PaddlePaddle/PaddleOCR/v2.10.0/ppocr/utils/ppocr_keys_v1.txt) | `a1c84d9bdb9ab29043c58896224d32941783eb821629618416dcb08f12886492` |

ROM 测试与应用独立调试共用同一份模型加载逻辑。应用也可从私有 `noBackupFilesDir/album-ai-models/` 读取一套完整的 OCR 文件，优先用于本地验证。放入文件后重新启动相册进程。

## MobileCLIP 场景实验

用本目录的 `prepare_mobileclip.py` 分别转换视觉和文本编码器，生成 `vision_model_android_int8.onnx` 和 `text_model_android_int8.onnx`。转换将卷积权重与零点一起平移至无符号 INT8，使 CPU 算子可执行。将转换后的两个模型及同一版本的 `tokenizer.json`、`tokenizer_config.json`、`preprocessor_config.json` 和 `config.json` 放入应用私有 `noBackupFilesDir/album-ai-models/research/`。当前按中英文预设标签及别名检索和分组，例如「海边」「猫」「夜景」。达到数量要求的同一天同主题照片会生成回忆相册，标题取关键词和日期。

此权重使用 Apple AMLR。转换产物按研究模型衍生版本标注。K60 产品配置只包含 OCR 的模型。

- [固定版本的 ONNX 文件](https://huggingface.co/Xenova/mobileclip_s0/tree/757d59c9c6870a76a4b0306f05f5061bca15c39f)
- [Apple 权重条款](https://huggingface.co/apple/MobileCLIP-S0/blob/main/LICENSE)
- [ONNX Runtime Android 1.23.2](https://central.sonatype.com/artifact/com.microsoft.onnxruntime/onnxruntime-android/1.23.2)


## 人物聚类与画质筛选

人物聚类使用 InsightFace 的 `buffalo_sc.zip`。该模型包包含 `det_500m.onnx` 和 `w600k_mbf.onnx`。从「相册设置 → 人物 → 导入人物模型」选择官方 ZIP。相册核对发布版 SHA-256 并只解包两个模型。开发调试也可以把解包得到的两个文件放入应用私有 `noBackupFilesDir/album-ai-models/research/people/`。K60 产品配置不预置这套研究权重，同一人物的匹配结果和自定义名称仅存于应用私有数据库。

相册按现有照片与索引生成「分类 → 人物」。点进分组后可命名，输入空名称可撤销自定义名称。名称可用于照片搜索，人物当天有多张照片时可生成一组回忆。首次统计会从相册可见照片重新建立索引。

「照片 → 筛选」包含疑似糊图、欠曝、过曝及近似重复。清晰度用缩小图的拉普拉斯方差评估，曝光用亮度直方统计判断，近似重复用差分哈希并结合亮度和画面比例筛选。这些项目可在缺少研究模型时使用，筛选结果供手动检查。闭眼检测需要单独接入。

- [buffalo_sc v0.7 权重](https://github.com/deepinsight/insightface/releases/download/v0.7/buffalo_sc.zip)
- [InsightFace 权重许可](https://github.com/deepinsight/insightface/blob/master/python-package/docs/model_zoo.md)
