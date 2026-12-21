# WebMessageListener + injected client JS; no JavascriptInterface keeps required.

# BareboneNavigation opens Custom Tabs through reflection (Class.forName / getMethod).
-keep class androidx.browser.customtabs.CustomTabsIntent { public *; }
-keep class androidx.browser.customtabs.CustomTabsIntent$Builder { public *; }

# Tink (the encrypted device vault and push) names these compile-time annotations; they are not in the APK and nothing reads them.
-dontwarn com.google.errorprone.annotations.Immutable
-dontwarn javax.annotation.concurrent.GuardedBy
