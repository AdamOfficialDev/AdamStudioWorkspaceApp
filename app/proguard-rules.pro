-keepattributes *Annotation*
-keepattributes Signature
-keepattributes InnerClasses

# kotlinx.serialization
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.adamstudio.workspace.**$$serializer { *; }
-keepclassmembers class com.adamstudio.workspace.** {
    *** Companion;
}

# OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**

# WebView JS Bridge & AndroidX WebKit
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class androidx.webkit.** { *; }
-dontwarn androidx.webkit.**

# Google Tink
-dontwarn com.google.crypto.tink.**
-keepclassmembers class * extends com.google.crypto.tink.shaded.protobuf.GeneratedMessageLite { *; }

# Eclipse JGit & SLF4J
-dontwarn org.eclipse.jgit.**
-dontwarn org.slf4j.**
-dontwarn javax.management.**
-dontwarn java.lang.management.**
-dontwarn org.ietf.jgss.**
-keep class org.eclipse.jgit.** { *; }

# Sora Editor & TextMate / TM4E / JCodings / Joni
-keep class io.github.rosemoe.** { *; }
-dontwarn io.github.rosemoe.**
-keep class org.eclipse.tm4e.** { *; }
-dontwarn org.eclipse.tm4e.**
-keep class org.jcodings.** { *; }
-dontwarn org.jcodings.**
-keep class org.joni.** { *; }
-dontwarn org.joni.**

# JLatexMath
-keep class ru.noties.jlatexmath.** { *; }
-dontwarn ru.noties.jlatexmath.**
-keep class org.scilab.forge.jlatexmath.** { *; }
-dontwarn org.scilab.forge.jlatexmath.**

# Zoomable & Core SplashScreen
-keep class net.engawapg.lib.zoomable.** { *; }
-dontwarn net.engawapg.lib.zoomable.**
-keep class androidx.core.splashscreen.** { *; }
-dontwarn androidx.core.splashscreen.**

# Biometric & Media3
-keep class androidx.biometric.** { *; }
-dontwarn androidx.biometric.**
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**

# WebRTC (JNI callbacks & native bindings)
-keep class org.webrtc.** { *; }
-dontwarn org.webrtc.**

# DiffUtils & Vico
-dontwarn com.github.difflib.**
-dontwarn com.patrykandpatrick.vico.**

# Prevent R8 from collapsing large Kotlin suspend state machines into oversized DEX methods
# that trigger ART VerifyError (copy-reference register/type mismatch) on release APKs.
-keepclassmembers,allowobfuscation class com.adamstudio.workspace.ui.viewmodel.coordinators.StreamingRunExecutor {
    <methods>;
}
-keepclassmembers,allowobfuscation class com.adamstudio.workspace.ui.viewmodel.coordinators.StreamingRunSession {
    <methods>;
}
