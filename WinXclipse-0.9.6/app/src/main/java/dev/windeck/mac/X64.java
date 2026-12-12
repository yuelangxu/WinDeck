package dev.windeck.mac;

import java.math.BigInteger;

/** Integer and selected legacy SSE instructions on isolated guest memory. */
final class X64 extends Cpu {
    private static final int AX = 0, CX = 1, DX = 2, SP = 4, BP = 5;
    private static final int[] ARGS = {7, 6, 2, 1, 8, 9}; // rdi,rsi,rdx,rcx,r8,r9
    private final long[] r = new long[16];
    // Raw little-endian lanes keep moves and shuffles bit-preserving.
    private final int[][] xmm = new int[16][4];
    private final int[] source = new int[4];
    private final byte[] store = new byte[16];
    private boolean cf, zf, sf, of, pf;

    // Scratch state for one instruction. Delay RIP-relative addressing until
    // trailing immediates have also been fetched.
    private long start, address;
    private int rex, reg, rm;
    private boolean relative;

    X64(Memory mem, long entry, long sp, int argc, long argv) {
        super(mem, entry);
        r[ARGS[0]] = argc;
        r[ARGS[1]] = argv;
        r[ARGS[2]] = argv + 8L * (argc + 1);
        r[ARGS[3]] = r[ARGS[2]] + 8;
        r[SP] = sp;
        push(STOP);
    }

    @Override long arg(int n) {
        if (n < 0) throw new Fault("Invalid argument index");
        if (n < ARGS.length) return r[ARGS[n]];
        return mem.read(r[SP] + 8L * (n - ARGS.length + 1), 8);
    }

    @Override Cpu callback(long implementation,long self,long selector,long sender){
        X64 action=new X64(mem,implementation,r[SP]&~15L,0,0);
        action.r[ARGS[0]]=self; action.r[ARGS[1]]=selector; action.r[ARGS[2]]=sender;
        action.r[ARGS[3]]=0;
        return action;
    }
    @Override long result() { return r[AX]; }
    @Override void returned(long value) { r[AX] = value; pc = pop(); }

    double doubleArg(int index) {
        if (index < 0 || index >= 8 || index >= (r[AX] & 255)) throw new Fault("Invalid XMM argument index");
        int[] v = xmm[index];
        return Double.longBitsToDouble(((long)v[1] << 32) | (v[0] & 0xffffffffL));
    }

    private void push(long value) {
        r[SP] -= 8;
        mem.write(r[SP], 8, value);
    }

    private long pop() {
        long value = mem.read(r[SP], 8);
        r[SP] += 8;
        return value;
    }

    private Fault unsupported() {
        return new Fault("Unsupported x86_64 instruction at 0x" + Long.toHexString(start));
    }

    private static long mask(int size) { return -1L >>> (64 - 8 * size); }

    private long fetch(int size) {
        long value = mem.fetch(pc, size);
        pc += size;
        return value & mask(size);
    }

    private int next() { return (int)fetch(1); }
    private long immediate(int size) {
        return size == 8 ? (int)fetch(4) : fetch(size);
    }

    private long get(int index, int size) {
        if (size == 1 && rex == 0 && index >= 4 && index < 8)
            return (r[index - 4] >>> 8) & 255; // AH, CH, DH, BH
        return r[index] & mask(size);
    }

    private void set(int index, int size, long value) {
        if (size == 1 && rex == 0 && index >= 4 && index < 8) {
            r[index - 4] = (r[index - 4] & ~0xff00L) | ((value & 255) << 8);
        } else {
            // Writing a 32-bit register clears the upper 32 bits.
            r[index] = (size < 4 ? r[index] & ~mask(size) : 0) | (value & mask(size));
        }
    }

    private int base(int code) { return (code & 7) | ((rex & 1) << 3); }

    private void modrm() {
        int b = next(), mode = b >>> 6;
        reg = ((b >>> 3) & 7) | ((rex & 4) << 1);
        rm = base(b);
        relative = false;
        if (mode == 3) return;
        if ((b & 7) == 4) {
            int sib = next(), index = ((sib >>> 3) & 7) | ((rex & 2) << 2);
            address = mode == 0 && (sib & 7) == 5 ? (int)fetch(4) : r[base(sib)];
            if (index != 4) address += r[index] << (sib >>> 6);
        } else if (mode == 0 && (b & 7) == 5) {
            relative = true;
            address = (int)fetch(4);
        } else {
            address = r[rm];
        }
        if (mode == 1) address += (byte)next();
        if (mode == 2) address += (int)fetch(4);
        rm = -1;
    }

    private long ea() { return relative ? pc + address : address; }
    private long read(int size) {
        return rm >= 0 ? get(rm, size) : mem.read(ea(), size) & mask(size);
    }

    private void write(int size, long value) {
        if (rm >= 0) set(rm, size, value);
        else mem.write(ea(), size, value & mask(size));
    }

    private boolean condition(int code) {
        boolean flag;
        switch ((code >>> 1) & 7) {
            case 0: flag = of; break;
            case 1: flag = cf; break;
            case 2: flag = zf; break;
            case 3: flag = cf || zf; break;
            case 4: flag = sf; break;
            case 5: flag = pf; break;
            case 6: flag = sf != of; break;
            default: flag = zf || (sf != of);
        }
        return (code & 1) == 0 ? flag : !flag;
    }

    // ALU operation numbers follow the x86 immediate group (/0 through /7).
    private long alu(int op, int size, long a, long b) {
        long mask = mask(size), sign = 1L << (8 * size - 1);
        b &= mask;
        long value;
        boolean carry = cf;
        cf = of = false;
        switch (op) {
            case 0: case 2:
                boolean addCarry = op == 2 && carry;
                value = (a + b + (addCarry ? 1 : 0)) & mask;
                cf = (value ^ Long.MIN_VALUE) < (a ^ Long.MIN_VALUE) || (addCarry && value == a);
                of = (~(a ^ b) & (a ^ value) & sign) != 0;
                break;
            case 1: value = a | b; break;
            case 4: value = a & b; break;
            case 5: case 7:
                value = (a - b) & mask;
                cf = (a ^ Long.MIN_VALUE) < (b ^ Long.MIN_VALUE);
                of = ((a ^ b) & (a ^ value) & sign) != 0;
                break;
            case 6: value = a ^ b; break;
            default: throw unsupported();
        }
        updateFlags(value, sign);
        return value;
    }

    private void updateFlags(long value, long sign) {
        zf = value == 0;
        sf = (value & sign) != 0;
        pf = (Integer.bitCount((int)value & 255) & 1) == 0;
    }

    private void shiftByCl() {
        modrm();
        int kind = reg & 7;
        if (kind != 4 && kind != 7) throw unsupported();
        int count = (int)r[CX] & 63;
        long value = read(8);
        if (count == 0) return;
        boolean left = kind == 4;
        long shifted = left ? value << count : value >> count;
        cf = ((value >>> (left ? 64 - count : count - 1)) & 1) != 0;
        if (count == 1) of = left && ((shifted < 0) != cf);
        updateFlags(shifted, Long.MIN_VALUE);
        write(8, shifted);
    }

    private void divide(long divisor) {
        if (divisor == 0) throw new Fault("Integer division by zero");
        long low = r[AX], high = r[DX];
        if (high == (low >> 63)) { // Common CQO + IDIV sequence
            if (low == Long.MIN_VALUE && divisor == -1) throw new Fault("IDIV overflow");
            r[AX] = low / divisor;
            r[DX] = low % divisor;
        } else {
            // RDX:RAX is a signed 128-bit dividend. Only the high half is signed.
            BigInteger dividend = BigInteger.valueOf(high).shiftLeft(64)
                .add(BigInteger.valueOf(low >>> 1).shiftLeft(1)).add(BigInteger.valueOf(low & 1));
            BigInteger[] qr = dividend.divideAndRemainder(BigInteger.valueOf(divisor));
            if (qr[0].bitLength() > 63) throw new Fault("IDIV overflow");
            r[AX] = qr[0].longValue();
            r[DX] = qr[1].longValue();
        }
    }

    private void scalar(int op) {
        if (op != 0x10 && op != 0x11 && op != 0x58 && op != 0x5a) throw unsupported();
        modrm();
        int[] dest = xmm[reg];
        if (op == 0x11) { // MOVSS to register or memory
            if (rm < 0) mem.write(ea(), 4, dest[0]);
            else xmm[rm][0] = dest[0];
            return;
        }
        int bits = rm < 0 ? (int)mem.read(ea(), 4) : xmm[rm][0];
        if (op == 0x10) { // Only the memory load clears the upper 96 bits.
            dest[0] = bits;
            if (rm < 0) dest[1] = dest[2] = dest[3] = 0;
        } else if (op == 0x58) { // ADDSS
            dest[0] = Float.floatToRawIntBits(Float.intBitsToFloat(dest[0]) + Float.intBitsToFloat(bits));
        } else { // CVTSS2SD, preserve the upper 64 bits
            long wide = Double.doubleToRawLongBits(Float.intBitsToFloat(bits));
            dest[0] = (int)wide;
            dest[1] = (int)(wide >>> 32);
        }
    }

    private void packed(int op) {
        modrm();
        int shuffle = op == 0xc6 ? next() : 0;
        int[] dest = xmm[reg];
        if (rm < 0 && op != 0x10 && op != 0x11 && (ea() & 15) != 0)
            throw new Fault("Misaligned SSE operand");
        if (op == 0x11 || op == 0x29) { // MOVUPS / MOVAPS store
            if (rm >= 0) System.arraycopy(dest, 0, xmm[rm], 0, 4);
            else {
                for (int i = 0; i < 16; i++) store[i] = (byte)(dest[i / 4] >>> (8 * (i % 4)));
                mem.put(ea(), store);
            }
            return;
        }
        // Snapshot the input before changing any lanes, including SHUFPS xmmN,xmmN.
        if (rm >= 0) System.arraycopy(xmm[rm], 0, source, 0, 4);
        else for (int i = 0; i < 4; i++) source[i] = (int)mem.read(ea() + 4 * i, 4);
        if (op == 0xc6) {
            int first = dest[shuffle & 3], second = dest[(shuffle >>> 2) & 3];
            dest[0] = first;
            dest[1] = second;
            dest[2] = source[(shuffle >>> 4) & 3];
            dest[3] = source[shuffle >>> 6];
        } else if (op == 0x59) { // MULPS
            for (int i = 0; i < 4; i++)
                dest[i] = Float.floatToRawIntBits(Float.intBitsToFloat(dest[i]) * Float.intBitsToFloat(source[i]));
        } else System.arraycopy(source, 0, dest, 0, 4);
    }

    private void extended(int size, int prefix) {
        int op = next();
        if (prefix == 0xf3) {
            scalar(op);
        } else if (prefix == 0 && (op == 0x10 || op == 0x11 || op == 0x28 ||
                                  op == 0x29 || op == 0x59 || op == 0xc6)) {
            packed(op);
        } else if (op == 0xaf && size == 4) {
            modrm();
            long product=(long)(int)r[reg]*(int)read(4);
            cf=of=product!=(int)product;
            set(reg,4,product);
        } else if (op == 0xaf && size == 8) { // IMUL r64,r/m64
            modrm();
            long a = r[reg], b = read(8), product = a * b;
            cf = of = b != 0 && (product / b != a || (a == Long.MIN_VALUE && b == -1));
            r[reg] = product;
        } else if (op >= 0x80 && op <= 0x8f) {
            int delta = (int)fetch(4);
            if (condition(op)) pc += delta;
        } else if (op >= 0x90 && op <= 0x9f) {
            modrm();
            write(1, condition(op) ? 1 : 0);
        } else if (op >= 0x40 && op <= 0x4f) {
            modrm();
            long value = read(size);
            if (condition(op)) set(reg, size, value);
            else if (size == 4) set(reg, size, r[reg]);
        } else if (op == 0xb6 || op == 0xb7 || op == 0xbe || op == 0xbf) {
            modrm();
            long value = read((op & 1) + 1);
            if (op == 0xbe) value = (byte)value;
            if (op == 0xbf) value = (short)value;
            set(reg, size, value);
        } else if (op == 0x1f) {
            modrm();
            if ((reg & 7) != 0) throw unsupported(); // multi-byte NOP
        } else throw unsupported();
    }

    @Override void step() {
        start = pc;
        int op = next();
        int prefix = (op == 0x66 || op == 0xf0 || op == 0xf3) ? op : 0;
        boolean word = prefix == 0x66;
        if (prefix != 0) op = next();
        rex = 0;
        if (op >= 0x40 && op < 0x50) { rex = op; op = next(); }
        int size = (rex & 8) != 0 ? 8 : word ? 2 : 4;

        if (prefix == 0xf3 && op != 0x0f) throw unsupported();
        if (prefix == 0xf0) {
            if (op != 0x01) throw unsupported();
            modrm();
            if (rm >= 0) throw unsupported();
            // Each Runner has a private, single-threaded guest. LOCK ADD
            // consumes a single instruction and never yields between read/write.
            synchronized (mem) {
                write(size, alu(0, size, read(size), get(reg, size)));
            }
            return;
        }

        if (op >= 0x50 && op <= 0x5f) {
            if (word) throw unsupported();
            if (op < 0x58) push(r[base(op)]);
            else r[base(op)] = pop();
        } else if (op >= 0x70 && op <= 0x7f) {
            int delta = (byte)next();
            if (condition(op)) pc += delta;
        } else if (op >= 0xb0 && op <= 0xbf) {
            if (op < 0xb8) size = 1;
            set(base(op), size, fetch(size));
        } else if (op < 0x40 && (op & 7) <= 5) {
            int kind = op >>> 3;
            if ((op & 1) == 0) size = 1;
            if ((op & 4) != 0) {
                long value = alu(kind, size, get(AX, size), immediate(size));
                if (kind != 7) set(AX, size, value);
            } else {
                modrm();
                boolean toReg = (op & 2) != 0;
                long a = get(reg, size), b = read(size);
                long value = alu(kind, size, toReg ? a : b, toReg ? b : a);
                if (kind == 7) return;
                if (toReg) set(reg, size, value);
                else write(size, value);
            }
        } else switch (op) {
            case 0x0f: extended(size, prefix); break;
            case 0x63:
                if (size != 8) throw unsupported();
                modrm(); set(reg, 8, (int)read(4)); break;
            case 0x6b: {
                if(size!=4)throw unsupported();
                modrm();
                int imm=(byte)next();
                long product=(long)(int)read(4)*imm;
                cf=of=product!=(int)product;
                set(reg,4,product);break;
            }
            case 0x68: case 0x6a:
                if (word) throw unsupported();
                push(op == 0x68 ? (int)fetch(4) : (byte)next());
                break;
            case 0x80: case 0x81: case 0x83: {
                modrm();
                if (op == 0x80) size = 1;
                long imm = op == 0x83 ? (byte)next() : immediate(size);
                long value = alu(reg & 7, size, read(size), imm);
                if ((reg & 7) != 7) write(size, value);
                break;
            }
            case 0x84: case 0x85:
                modrm();
                if (op == 0x84) size = 1;
                alu(4, size, read(size), get(reg, size)); break;
            case 0x88: case 0x89: case 0x8a: case 0x8b:
                modrm();
                if ((op & 1) == 0) size = 1;
                if ((op & 2) != 0) set(reg, size, read(size));
                else write(size, get(reg, size));
                break;
            case 0x8d:
                modrm();
                if (rm >= 0) throw unsupported();
                set(reg, size, ea()); break;
            case 0x90:
                if ((rex & 1) != 0) throw unsupported();
                break;
            case 0x99:
                if(size==4){set(DX,4,(int)r[AX]>>31);break;} // CDQ
                if (size != 8) throw unsupported();
                r[DX] = r[AX] >> 63; break; // CQO
            case 0xc3: pc = pop(); break;
            case 0xc6: case 0xc7:
                modrm();
                if ((reg & 7) != 0) throw unsupported();
                if (op == 0xc6) size = 1;
                write(size, immediate(size)); break;
            case 0xc9:
                if (word) throw unsupported();
                r[SP] = r[BP]; r[BP] = pop(); break;
            case 0xc1: {
                if(size!=4)throw unsupported();
                modrm();
                int kind=reg&7,amount=next()&31;
                if(kind!=4 && kind!=5)throw unsupported();
                long original=read(4);
                if(amount==0)break;
                long answer=(kind==4?original<<amount:original>>>amount)&0xffffffffL;
                cf=((original>>>(kind==4?32-amount:amount-1))&1)!=0;
                if(amount==1)of=kind==4?((answer>>>31)!=0)!=cf:(original>>>31)!=0;
                updateFlags(answer,0x80000000L);write(4,answer);break;
            }
            case 0xd3:
                if (size != 8) throw unsupported();
                shiftByCl(); break;
            case 0xe8: case 0xe9: case 0xeb: {
                int delta = op == 0xeb ? (byte)next() : (int)fetch(4);
                if (op == 0xe8) push(pc);
                pc += delta;
                break;
            }
            case 0xf6: {
                modrm();
                if((reg&7)!=0)throw unsupported();
                int value=next();
                alu(4,1,read(1),value);break;
            }
            case 0xf7:
                modrm();
                if(size==4 && (reg&7)==7){
                    int divisor=(int)read(4);
                    long dividend=(r[DX]<<32)|(r[AX]&0xffffffffL);
                    if(divisor==0)throw new Fault("Division by zero");
                    long quotient=dividend/divisor;
                    if((int)quotient!=quotient)throw new Fault("IDIV overflow");
                    set(AX,4,quotient);set(DX,4,dividend%divisor);break;
                }
                if (size != 8 || (reg & 7) != 7) throw unsupported();
                divide(read(8)); break;
            case 0xff: {
                modrm();
                int kind = reg & 7;
                if (kind <= 1) {
                    boolean carry = cf;
                    write(size, alu(kind == 0 ? 0 : 5, size, read(size), 1));
                    cf = carry;
                } else if (kind == 2 || kind == 4) {
                    long target = read(8); // Includes FF 25 disp32 through the GOT.
                    if (kind == 2) push(pc);
                    pc = target;
                } else if (kind == 6 && !word) push(read(8));
                else throw unsupported();
                break;
            }
            default: throw unsupported();
        }
    }
}
