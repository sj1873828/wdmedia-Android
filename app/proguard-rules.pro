# wdmedia release rules (Ángel)
# Interfaz JavaScript del WebView: conservar métodos anotados.
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
-dontwarn com.jcraft.jsch.**
-dontwarn org.conscrypt.**
