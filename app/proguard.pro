-optimizationpasses 3
-allowaccessmodification
-repackageclasses ''
-dontobfuscate
-dontwarn android.**
-dontwarn java.**

# Keep all Android manifest entrypoints
-keep public class com.carlauncher.MainActivity
-keep public class com.carlauncher.SettingsActivity
-keep public class com.carlauncher.AppPickerActivity
-keep public class com.carlauncher.EngineActivity
-keep public class com.carlauncher.OdoEditorActivity
-keep public class com.carlauncher.SetupActivity
-keep public class com.carlauncher.CarLookActivity
-keep public class com.carlauncher.DiagnosticsActivity
-keep public class com.carlauncher.DriveService
-keep public class com.carlauncher.FloatingBackService
-keep public class com.carlauncher.BootReceiver
-keep public class com.carlauncher.ApkProvider
-keep public class com.carlauncher.MediaListenerService

# Keep XML/reflection attributes used by Android
-keepattributes *Annotation*,EnclosingMethod,InnerClasses
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keepclassmembers class * extends android.app.Activity {
    public void *(android.view.View);
}
-keepclassmembers class * {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
    public <init>(android.content.Context, android.util.AttributeSet, int);
}
-keepclassmembers class com.carlauncher.R$* {
    public static <fields>;
}
