package dev.windeck.mac;

abstract class Cpu {
    static final long STOP=0x7ffffffff000L;
    final Memory mem;
    long pc;
    Cpu(Memory mem,long entry){this.mem=mem;pc=entry;}
    abstract long arg(int index);
    abstract long result();
    abstract void returned(long value);
    abstract Cpu callback(long implementation,long self,long selector,long sender);
    abstract void step();
}
