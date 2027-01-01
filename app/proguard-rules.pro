# Keep app classes, Kotlinx Serialization serializers, QuickJS JNI bindings, and Ktor server types
-keep class io.androidasaagent.app.** { *; }
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod
-keep,includedescriptorclasses class com.dokar.quickjs.** { *; }
-keepclassmembers class * {
    @kotlinx.serialization.** <fields>;
    @kotlinx.serialization.** <methods>;
}
-dontwarn io.ktor.**
-dontwarn org.slf4j.**
