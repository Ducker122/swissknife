# kotlinx.serialization: keep generated serializers for recipe models
-keepclassmembers class com.swissknife.core.pipeline.** { *** Companion; }
-keepclasseswithmembers class com.swissknife.core.pipeline.** { kotlinx.serialization.KSerializer serializer(...); }
