package com.winlator.cmod;

import android.app.Activity;
import android.os.Build;
import android.os.Process;
import java.io.IOException;
import java.nio.ByteBuffer;

import org.jf.dexlib2.Opcodes;
import org.jf.dexlib2.dexbacked.DexBackedDexFile;
import org.jf.dexlib2.iface.DexFile;
import org.jf.dexlib2.rewriter.DexRewriter;
import org.jf.dexlib2.rewriter.Rewriter;
import org.jf.dexlib2.rewriter.RewriterModule;
import org.jf.dexlib2.rewriter.Rewriters;
import org.jf.dexlib2.rewriter.TypeRewriter;
import org.jf.dexlib2.writer.io.MemoryDataStore;
import org.jf.dexlib2.writer.pool.DexPool;

import dalvik.system.InMemoryDexClassLoader;

/** Route setContentView to our local tree for simple single-Activity guests.
 * Only a temporary in-memory copy changes; the original signed APK stays intact.
 */
final class GuestViewAdapter {
    static ClassLoader load(ByteBuffer bytes) throws IOException { return load(bytes,false); }

    static ClassLoader load(ByteBuffer bytes,boolean resourceGuest) throws IOException {
        if (!Process.isIsolated()) throw new SecurityException("Expected isolated UID");
        final String target = "L" + GuestActivity.class.getName().replace('.', '/') + ";";
        byte[] guestDex=adapt(bytes,resourceGuest,target);
        ClassLoader parent = new ClassLoader(Activity.class.getClassLoader()) {
            @Override protected Class<?> findClass(String name) throws ClassNotFoundException {
                if (GuestActivity.class.getName().equals(name)) return GuestActivity.class;
                throw new ClassNotFoundException(name);
            }
        };
        return new InMemoryDexClassLoader(ByteBuffer.wrap(guestDex), parent);
    }

    // Pure conversion for one local DEX. No class loading, file access or host context.
    private static byte[] adapt(ByteBuffer bytes,boolean resourceGuest,final String target)throws IOException{
        // A resource set has one standalone DEX, never a multi-DEX container.
        int sourceVersion=resourceGuest?com.winlator.cmod.aexe.PrivateParts.dexVersion(bytes.array()):0;
        Opcodes opcodes=resourceGuest?Opcodes.forDexVersion(sourceVersion):Opcodes.forApi(Build.VERSION.SDK_INT);
        DexFile input = new DexBackedDexFile(opcodes, bytes.array());
        for (org.jf.dexlib2.iface.ClassDef c : input.getClasses()) {
            if (target.equals(c.getType()) || c.getType().startsWith("Landroid/"))
                throw new IOException("Reserved guest class");
        }
        DexRewriter adapter = new DexRewriter(new RewriterModule() {
            @Override public Rewriter<String> getTypeRewriter(Rewriters rewriters) {
                return new TypeRewriter() {
                    @Override protected String rewriteUnwrappedType(String type) {
                        return "Landroid/app/Activity;".equals(type) ? target : type;
                    }
                };
            }
        });
        MemoryDataStore out = new MemoryDataStore();
        DexPool.writeTo(out, adapter.getDexFileRewriter().rewrite(input));
        if (out.getSize() > (16 << 20)) throw new IOException("Guest code too large");
        byte[] converted=out.getData();
        if(resourceGuest && com.winlator.cmod.aexe.PrivateParts.dexVersion(converted)!=sourceVersion)
            throw new IOException("Guest DEX format changed");
        return converted;
    }
}
