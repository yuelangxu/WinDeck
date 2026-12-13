# APK verifier source

`ApkCertificate.java` is WinDeck's adapter around Android's `apksig` 9.4.1
library. The Android build packages the reduced `WinDeck-ApkVerifier.jar` in
`app/libs/apkverify`. The adapter's source and both R8 rule files are here;
the bundled upstream library's license is in
`app/src/main/assets/licenses/windeck-apksig.txt`.

The jar is deliberately separate from the application source set because the
verifier runs inside a short lived isolated Android service. The source file
should not be compiled a second time in the host application.
