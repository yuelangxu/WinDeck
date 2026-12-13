package dev.windeck.mac;

/** Full profile for existing integrations. The standalone ARM-only build supplies a different factory. */
final class GuestBackend {
    static final boolean THIN_ARM_ONLY=false;
    static Cpu create(MachO m,long sp,int argc,long argv){
        return m.cpu==MachO.ARM?new Arm64(m.mem,m.entry,sp,argc,argv):new X64(m.mem,m.entry,sp,argc,argv);
    }
    static double separateDouble(Cpu cpu,int index){return ((X64)cpu).doubleArg(index);}
}
