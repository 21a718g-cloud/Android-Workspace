# ==============================================================================
# AgyConsole Proguard & R8 Optimization Rules (AUD-004)
# ==============================================================================

# ------------------------------------------------------------------------------
# 1. Native / JNI Bridge Rules (Keep all native methods & caller classes)
# ------------------------------------------------------------------------------
-keepclasseswithmembernames class * {
    native <methods>;
}

-keep class com.androidworkspace.runtime.** {
    native <methods>;
    <fields>;
    <methods>;
}

-keep class com.androidworkspace.runtime.PtyNative {
    *;
}

-keep class com.androidworkspace.runtime.CommandResult { *; }
-keep class com.androidworkspace.runtime.DiagnosticsInfo { *; }
-keep class com.androidworkspace.runtime.DiagnosticsCollector { *; }
-keep class com.androidworkspace.runtime.AlpineInstallState { *; }

# ------------------------------------------------------------------------------
# 2. Jetpack Compose Rules
# ------------------------------------------------------------------------------
-keep class androidx.compose.** { *; }
-dontwarn androidx.compose.**
-keepclassmembers class * extends androidx.compose.ui.Modifier { *; }

# ------------------------------------------------------------------------------
# 3. Kotlin Coroutines & Flow
# ------------------------------------------------------------------------------
-keepclassmembers class kotlinx.coroutines.** { *; }
-dontwarn kotlinx.coroutines.**

# ------------------------------------------------------------------------------
# 4. Data Models & JSON Serialization (Chat & Services)
# ------------------------------------------------------------------------------
-keep class com.androidworkspace.chat.** { *; }
-keep class com.androidworkspace.service.** { *; }
-keepclassmembers class * {
    @com.google.gson.annotations.SerializedName <fields>;
}

# ------------------------------------------------------------------------------
# 5. Termux Terminal Emulator & Canvas View
# ------------------------------------------------------------------------------
-keep class com.termux.terminal.** { *; }
-keep class com.termux.view.** { *; }
-dontwarn com.termux.**

# ------------------------------------------------------------------------------
# 6. OkHttp & Android Networking / Browser Custom Tabs
# ------------------------------------------------------------------------------
-dontwarn okhttp3.**
-dontwarn okio.**
-keep class androidx.browser.customtabs.** { *; }

# ------------------------------------------------------------------------------
# 7. General Optimization & Keep Rules
# ------------------------------------------------------------------------------
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,SourceFile,LineNumberTable
-dontwarn android.webkit.**
-keep public class * extends android.app.Service
-keep public class * extends android.app.Activity
-keep public class * extends android.app.Application
-keep public class * extends android.content.BroadcastReceiver
-keep public class * extends android.content.ContentProvider

# ------------------------------------------------------------------------------
# 8. Dynamic Model Repository & Quota Data Classes
# ------------------------------------------------------------------------------
-keep class com.androidworkspace.runtime.DynamicModelRepository { *; }
-keep class com.androidworkspace.runtime.QuotaWindow { *; }
-keep class com.androidworkspace.runtime.QuotaGroup { *; }
-keep class com.androidworkspace.runtime.QuotaInfo { *; }
-keep class com.androidworkspace.model.** { *; }

# ------------------------------------------------------------------------------
# 9. Jetpack Glance Home Screen Widgets
# ------------------------------------------------------------------------------
-keep class com.androidworkspace.widget.** { *; }
-keep public class * extends androidx.glance.appwidget.GlanceAppWidget {
    public <init>();
}
-keep class * implements androidx.glance.appwidget.action.ActionCallback {
    public <init>();
}
-keepclassmembers class * extends androidx.glance.appwidget.protobuf.GeneratedMessageLite {
    <fields>;
}
