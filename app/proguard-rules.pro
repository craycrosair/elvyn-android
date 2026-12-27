# Keep ViewModel Application constructor for ViewModelProvider.AndroidViewModelFactory
-keepclassmembers class * extends androidx.lifecycle.AndroidViewModel {
    public <init>(android.app.Application);
}

# Keep JNI bridge and serialization classes for R8 full mode
-keep class com.elvyn.core.inference.LlamaNativeBridge { *; }
-keep interface com.elvyn.core.inference.NativeTokenCallback { *; }

# Keep SQLCipher JNI entry points
-keep class net.zetetic.database.sqlcipher.** { *; }
-keep class net.zetetic.database.CursorWindow { *; }

# PDFBox Android font/resource reflection safety
-keep class com.tom_roush.pdfbox.** { *; }
-keep class com.tom_roush.fontbox.** { *; }
-dontwarn java.awt.**
-dontwarn javax.imageio.**
-dontwarn org.bouncycastle.**
-dontwarn com.gemalto.jp2.**

# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class com.elvyn.**$$serializer { *; }
-keepclassmembers class com.elvyn.** { *** Companion; }
