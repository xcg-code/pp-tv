# Keep all Kotlinx Serialization models & enums completely intact under R8
-keepattributes *Annotation*, InnerClasses, Signature
-dontnote kotlinx.serialization.AnnotationsKt
-keep class com.xcgcode.pptv.data.** { *; }
-keep,includedescriptorclasses class com.xcgcode.pptv.data.**$$serializer { *; }
-keepclassmembers enum com.xcgcode.pptv.data.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Media3 / OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn androidx.media3.**
