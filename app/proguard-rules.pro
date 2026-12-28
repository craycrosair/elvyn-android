# Keep ViewModel Application constructor for ViewModelProvider.AndroidViewModelFactory
-keepclassmembers class * extends androidx.lifecycle.AndroidViewModel {
    public <init>(android.app.Application);
}

# Keep JNI bridge and serialization classes for R8 full mode
-keep class com.elvyn.core.inference.LlamaNativeBridge { *; }
-keep interface com.elvyn.core.inference.NativeTokenCallback { *; }
-keep interface com.elvyn.core.inference.NativePictureListener { *; }

# Keep SQLCipher JNI entry points
-keep class net.zetetic.database.sqlcipher.** { *; }
-keep class net.zetetic.database.CursorWindow { *; }

# PDFBox: code that text extraction cannot reach is dropped, names stay. It creates a few classes by reflection through
# these constructors; its own rules keep the security handlers. scripts/emulator_self_test.sh reads real PDFs with this.
-keepnames class com.tom_roush.** { *; }
-keepclassmembers class com.tom_roush.pdfbox.** {
    <init>(com.tom_roush.pdfbox.cos.COSBase);
    <init>(com.tom_roush.pdfbox.cos.COSDictionary);
    <init>(com.tom_roush.pdfbox.cos.COSArray);
}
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
