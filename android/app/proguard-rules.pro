# Keep JNI bridge classes & methods called from C++
-keep class net.nateshome.thermal.nativebridge.** { *; }

# Keep Xposed module entry & hooked reflection helpers
-keep class net.nateshome.thermal.xposed.** { *; }
-keep class io.github.libxposed.** { *; }

# Keep ONNX Runtime / QNN Java wrappers
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**

# Keep DataStore / kotlinx.serialization models
-keepattributes *Annotation*,InnerClasses
-keepclassmembers class net.nateshome.thermal.data.** { *; }
