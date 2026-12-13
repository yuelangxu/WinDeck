package dev.windeck.mac;

/** Per-invocation descriptor namespace used by Darwin and stdio. Never resolves host names. */
abstract class VirtualFiles {
    abstract int open(String alias,long flags);
    abstract int openError();
    abstract String canonical(String alias);
    abstract int sizeOf(String alias);
    abstract int sizeOf(long fd);
    abstract boolean valid(long fd);
    abstract int close(long fd);
    abstract long position(long fd);
    abstract long seek(long fd,long displacement,int origin);
    abstract byte[] stream(String alias);
    abstract byte[] take(int fd,int count,boolean line);
    abstract int read(long fd,Memory mem,long dest,int count);
}
