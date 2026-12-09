# Keep kotlinx.serialization serializers for Iris models & navigation routes
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class com.makriq.iris.**$$serializer { *; }
-keepclassmembers class com.makriq.iris.** { *** Companion; }
-keepclasseswithmembers class com.makriq.iris.** { kotlinx.serialization.KSerializer serializer(...); }

# Optional OkHttp TLS provider hooks
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

-dontwarn kotlinx.coroutines.**
