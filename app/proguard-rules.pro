# ONNX Runtime 相关类不混淆（Release 当前未启用混淆，此文件为后续启用时预留）
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**
-keep class com.meaq.androiddetect.** { *; }