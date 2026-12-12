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
    static ClassLoader load(ByteBuffer bytes) throws IOException {
        if (!Process.isIsolated()) throw new SecurityException("Expected isolated UID");
        final String target = "L" + GuestActivity.class.getName().replace('.', '/') + ";";
        DexFile input = new DexBackedDexFile(Opcodes.forApi(Build.VERSION.SDK_INT), bytes.array());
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
        ClassLoader parent = new ClassLoader(Activity.class.getClassLoader()) {
            @Override protected Class<?> findClass(String name) throws ClassNotFoundException {
                if (GuestActivity.class.getName().equals(name)) return GuestActivity.class;
                throw new ClassNotFoundException(name);
            }
        };
        return new InMemoryDexClassLoader(ByteBuffer.wrap(out.getData()), parent);
    }
}
