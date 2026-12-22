# wdmedia release rules (Ángel)
# Interfaz JavaScript del WebView: conservar métodos anotados.
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
# JSch carga sus implementaciones por nombre (Class.forName) y referencia
# clases opcionales de escritorio (JGSS/Kerberos, BouncyCastle, JSSE) que no
# existen en Android. Sin conservar JSch y sin estos -dontwarn, R8 en modo
# completo aborta la minificación con errores "Missing class ...".
-keep class com.jcraft.jsch.** { *; }
-dontwarn com.jcraft.jsch.**
-dontwarn org.ietf.jgss.**
-dontwarn org.bouncycastle.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
-dontwarn javax.security.auth.**
-dontwarn sun.security.**
-dontwarn com.sun.security.**
