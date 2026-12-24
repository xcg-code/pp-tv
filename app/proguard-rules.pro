# Keep Kotlinx Serialization models
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.xcgcode.pptv.data.**$$serializer { *; }
-keepclassmembers class com.xcgcode.pptv.data.** {
    *** Companion;
}
-keepclasseswithmembers class com.xcgcode.pptv.data.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Media3 / OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn androidx.media3.**
