# Keep kotlinx.serialization generated serializers for navigation routes and models
-keepattributes *Annotation*, InnerClasses
-keepclassmembers class **$$serializer { *; }
-keepclasseswithmembers class ai.sushrut.** { kotlinx.serialization.KSerializer serializer(...); }

# Firebase AI Logic / Live: models are (de)serialized reflectively in places; keep them whole for the R8 builds
-keep class com.google.firebase.ai.** { *; }
-dontwarn com.google.firebase.ai.**
# App models carried through serialization and Room
-keep class ai.sushrut.conversation.** { *; }
-keep class ai.sushrut.ai.** { *; }
