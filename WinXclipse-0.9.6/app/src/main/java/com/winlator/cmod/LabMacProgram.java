package com.winlator.cmod;

import dev.windeck.mac.MacApp;
import dev.windeck.mac.Runner;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Load just the selected executable. The guest has no access to this reader. */
final class LabMacProgram {
    interface Files { InputStream open(String path) throws IOException; }
    private static final Set<String> BUILT_INS = new HashSet<>(Arrays.asList(
        "Confirm.app", "TextStats.app", "Tally.app", "hello-macos", "go-hello", "rotate", "bsd-echo", "llvm-hello", "llvm-global",
        "TabKit.app", "expand", "unexpand", "PocketNotes.app", "xv6-wc", "xv6-cat", "bsd-colrm"));

    static MacApp read(String sample, String path, Files local, Files disk) throws IOException {
        final boolean external = !path.isEmpty();
        if (external ? !sample.isEmpty() : !BUILT_INS.contains(sample)) throw new IOException("Unknown program");
        final String target = external ? path : sample;
        String lower = target.toLowerCase(Locale.ROOT);
        if (external && lower.endsWith(".app.zip")) {
            try (InputStream in=disk.open(path)) {return LabMacArchive.read(in);}
        }
        if (lower.endsWith(".app")) {
            return MacApp.bundle(relative -> external
                ? disk.open(target + "/" + relative)
                : local.open(target + "/" + relative + (relative.endsWith(".plist") ? "" : ".bin")));
        }
        if (external && !lower.endsWith(".macho") && !lower.endsWith(".mach-o")) throw new IOException("Unknown type");
        try (InputStream in = external ? disk.open(path) : local.open(sample + ".bin")) {
            return new MacApp(target.substring(target.lastIndexOf('/')+1), Runner.read(in,Runner.MAX_FILE));
        }
    }

    static String[] arguments(String name, String lines) {
        if (lines.length()>4096 || lines.indexOf(0)>=0) throw new IllegalArgumentException();
        String[] values = lines.isEmpty() ? new String[0] : lines.replace("\r\n","\n").split("\n",-1);
        if (values.length>32) throw new IllegalArgumentException();
        String[] argv = new String[values.length+1];
        argv[0] = name;
        for (int i=0; i<values.length; i++) {
            if (values[i].getBytes(StandardCharsets.UTF_8).length>8192) throw new IllegalArgumentException();
            argv[i+1]=values[i];
        }
        return argv;
    }

    /** Only immutable reply data crosses from the UI to the blocked guest. */
    static final class Dialog {
        final int id;
        private final int count;
        private Runner.Answer answer;
        Dialog(int id, int count) { this.id=id; this.count=count; }
        synchronized boolean submit(int prompt, int index, String text) {
            if (id!=prompt || index<0 || index>=count || answer!=null || text==null ||
                text.indexOf(0)>=0 || text.length()>8192 || text.getBytes(StandardCharsets.UTF_8).length>8192)
                return false;
            answer=new Runner.Answer(index,text);
            notifyAll();
            return true;
        }
        synchronized Runner.Answer await() throws InterruptedException {
            while (answer==null) wait();
            return answer;
        }
    }
    private LabMacProgram(){}
}

