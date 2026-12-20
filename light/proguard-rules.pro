# LMP Light (FEAT-030a) — R8 en release.
# kotlinx.serialization : plus-stream / plus-sync ne sont utilisés ici qu'en JsonElement (aucune classe @Serializable
# relue par Light) ; on garde quand même les sérialiseurs générés si R8 les atteint.
-keepattributes *Annotation*, InnerClasses, Signature
-dontnote kotlinx.serialization.**
-dontwarn kotlinx.serialization.**
-dontwarn kotlinx.coroutines.**
-dontwarn org.jetbrains.annotations.**
-dontwarn javax.annotation.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn org.checkerframework.**
# FEAT-031a : méthode readAt appelée par JNI depuis lmp_dvdnav.c
-keep interface io.github.manadthan.lmplight.dvdnav.DvdNavReader { *; }
-keep class * implements io.github.manadthan.lmplight.dvdnav.DvdNavReader { int readAt(long, byte[], int); }
-keep class io.github.manadthan.lmplight.dvdnav.DvdNavNative { *; }
