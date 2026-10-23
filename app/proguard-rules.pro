# kotlinx.serialization: keep generated serializers (navigation routes, backups).
-keepattributes *Annotation*, InnerClasses
-keepclassmembers @kotlinx.serialization.Serializable class com.stave.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.stave.**$$serializer { *; }

# ML Kit (text recognition, face detection, document scanner) creates its components by
# reflection; R8's full mode would strip their constructors and recognition would silently fail.
-keep class * implements com.google.firebase.components.ComponentRegistrar { <init>(); }
-keep class com.google.mlkit.** { <init>(); }
-keepclassmembers class com.google.mlkit.** { <init>(...); }
