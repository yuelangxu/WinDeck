# Optional only when the host applies a second R8 shrinking/obfuscation pass.
# Preserve the already-reduced verifier, including ASN.1 field metadata and generic types.
-keepattributes Signature,InnerClasses,EnclosingMethod,RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations,AnnotationDefault
-keep class com.android.apksig.** { *; }
-keep interface com.android.apksig.** { *; }
-keep @interface com.android.apksig.** { *; }
-keep class com.winlator.cmod.apkverify.** { *; }
