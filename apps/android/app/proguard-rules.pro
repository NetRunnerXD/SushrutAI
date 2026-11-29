# Keep kotlinx.serialization generated serializers for navigation routes and models
-keepattributes *Annotation*, InnerClasses
-keepclassmembers class **$$serializer { *; }
-keepclasseswithmembers class ai.sushrut.** { kotlinx.serialization.KSerializer serializer(...); }
