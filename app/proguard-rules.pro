# Keep kotlinx.serialization generated serializers.
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**

-keepclassmembers class dev.kaggle.rocky.** {
    *** Companion;
}
-keepclasseswithmembers class dev.kaggle.rocky.** {
    kotlinx.serialization.KSerializer serializer(...);
}

-keep,includedescriptorclasses class dev.kaggle.rocky.**$$serializer { *; }
