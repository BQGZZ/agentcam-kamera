# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Preserve generic signatures for Gson TypeToken and line numbers for crash stacks
-keepattributes SourceFile,LineNumberTable,Signature,InnerClasses,EnclosingMethod

# Hide original source file name when keeping line numbers
-renamesourcefileattribute SourceFile

-repackageclasses

# Keep JNI used classes
-keep class fam.agentcam.kamera.raw.DngRawData {
    <init>(...);
    *;
}
-keep class fam.agentcam.kamera.raw.RawCameraCalibration {
    <init>(...);
    *;
}
-keep class fam.agentcam.kamera.raw.OpticalLensGeometry { *; }

# Keep Gson-serialized models and TypeToken signatures
-keep class fam.agentcam.kamera.camera.DeviceHardwareProbeReport { *; }
-keep class fam.agentcam.kamera.camera.ThermalProbeInfo { *; }
-keep class fam.agentcam.kamera.camera.CameraHardwareProbeEntry { *; }
-keep class fam.agentcam.kamera.camera.HdrPlusLiteConfig { *; }
-keep class fam.agentcam.kamera.camera.HdrPlusLiteConfig$ThermalFrameTier { *; }
-keep class fam.agentcam.kamera.core.settings.HardwareProfile { *; }
-keep class fam.agentcam.kamera.core.settings.MeteringHint { *; }
-keep class fam.agentcam.kamera.core.color.ColorRecipe { *; }
-keep class fam.agentcam.kamera.core.plugin.PluginPackManifest { *; }
-keep class com.google.gson.reflect.TypeToken { *; }
-keep class * extends com.google.gson.reflect.TypeToken { *; }

# Keep native methods and their classes
-keepclasseswithmembernames class * {
    native <methods>;
}
