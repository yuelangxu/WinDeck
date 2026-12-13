package com.winlator.cmod;

import android.content.Context;
import android.os.Build;
import android.system.Os;

import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Fixed signed-APK asset only. The child inherits the app UID and permissions. */
final class DeskLiteBinary {
    static final String SHA256="5d4587827a33a55bd057d6802e53ee25221a7adc62f977a894fc4289e0ce0c2e";
    static final int LENGTH=311032;
    static final String ASSET="wdlite-arm64.bin";
    private DeskLiteBinary() {}

    static byte[] checked(InputStream input) throws IOException {
        byte[] bytes=new byte[LENGTH];
        new DataInputStream(input).readFully(bytes);
        if(input.read()!=-1) throw new IOException("Unexpected editor size.");
        MessageDigest digest;
        try { digest=MessageDigest.getInstance("SHA-256"); }
        catch(NoSuchAlgorithmException e) { throw new IOException(e); }
        StringBuilder hash=new StringBuilder(64);
        for(byte b:digest.digest(bytes)) hash.append(Character.forDigit((b&255)>>>4,16))
                .append(Character.forDigit(b&15,16));
        if(!SHA256.contentEquals(hash)) throw new IOException("Editor integrity check failed.");
        return bytes;
    }

    static Path root(Context context) throws IOException {
        Path base=context.getNoBackupFilesDir().toPath().resolve("DeskLite");
        synchronized(DeskLiteBinary.class) {
            if(!Files.exists(base,NOFOLLOW_LINKS)) Files.createDirectory(base);
            if(!Files.isDirectory(base,NOFOLLOW_LINKS)) throw new IOException("Invalid private folder.");
        }
        return base;
    }

    static synchronized File prepare(Context context) throws Exception {
        Path root=root(context);
        Path file=root.resolve("lite-arm64");
        if(Files.isRegularFile(file,NOFOLLOW_LINKS) && file.toFile().canExecute() && !file.toFile().canWrite()) {
            try(InputStream source=Files.newInputStream(file,NOFOLLOW_LINKS)) {
                checked(source);
                return file.toFile();
            } catch(IOException old) { /* Replace an older, corrupt or partial installation. */ }
        }
        byte[] asset;
        try(InputStream source=context.getAssets().open(ASSET)) { asset=checked(source); }
        Path temp=Files.createTempFile(root,"binary-",".tmp");
        try {
            Files.write(temp,asset,java.nio.file.StandardOpenOption.WRITE,NOFOLLOW_LINKS);
            Os.chmod(temp.toString(),0500);
            Files.move(temp,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temp); }
        try(InputStream source=Files.newInputStream(file,NOFOLLOW_LINKS)) { checked(source); }
        return file.toFile();
    }

    static Process launch(Context context,File dir) throws Exception {
        if(!Arrays.asList(Build.SUPPORTED_ABIS).contains("arm64-v8a"))
            throw new IOException("Lite needs an ARM64 device.");
        File program=prepare(context);
        if(!program.getParentFile().equals(dir.getParentFile())) throw new IOException("Invalid working folder.");
        ProcessBuilder builder=new ProcessBuilder(program.getAbsolutePath());
        builder.directory(dir);
        builder.environment().clear();
        builder.environment().put("LANG","C.UTF-8");
        return builder.start();
    }
}
