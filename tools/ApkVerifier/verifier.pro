# Keep the published WinDeck entry point and the types accessed by apksig's ASN.1 parser.
-keep class com.winlator.cmod.apkverify.ApkCertificate {
    public static int verify(java.nio.channels.FileChannel,long,int,byte[]);
}
-keepattributes Signature,InnerClasses,EnclosingMethod,RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations,AnnotationDefault
-keep @interface com.android.apksig.internal.asn1.Asn1Class { *; }
-keep @interface com.android.apksig.internal.asn1.Asn1Field { *; }
-keep @com.android.apksig.internal.asn1.Asn1Class class * { *; }
-keepclassmembers class * { @com.android.apksig.internal.asn1.Asn1Field <fields>; }
-keepclassmembers enum com.android.apksig.internal.asn1.** { *; }
-dontoptimize
-dontobfuscate

