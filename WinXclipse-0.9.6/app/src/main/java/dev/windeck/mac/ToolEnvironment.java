package dev.windeck.mac;

import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import static dev.windeck.mac.Fault.check;

/** Empty at launch. Even getenv, setenv and environ never consult process or Android state. */
final class ToolEnvironment {
    private static final long BASE=Utility.STATE-32768;
    private final Memory mem;
    private final ByteBuffer table;
    private final LinkedHashMap<String,Integer> entries=new LinkedHashMap<>();
    private int used=512;
    private String previousKey;
    private byte[] previousValue;
    private int previousOffset;
    private final ToolStreams io;
    ToolEnvironment(Memory mem,ByteBuffer globals,ToolStreams io){
        this.io=io;
        this.mem=mem;
        table=ByteBuffer.wrap(mem.map(BASE,32768,Memory.R).data).order(ByteOrder.LITTLE_ENDIAN);
        globals.putLong(128,BASE);
    }
    private String name(long ptr){
        byte[] bytes=mem.string(ptr);
        if(bytes.length==0 || bytes.length>128)return null;
        for(byte b:bytes)if(b<33 || b>126 || b=='=')return null;
        return new String(bytes,StandardCharsets.US_ASCII);
    }
    long get(long ptr){
        String key=name(ptr);
        Integer offset=entries.get(key);
        return offset==null?0:BASE+offset+key.length()+1;
    }
    int change(long ptr,long value,int replace,boolean remove){
        String key=name(ptr);
        if(key==null){io.error(22);return -1;}
        if(remove)entries.remove(key);
        else{
            if(replace==0 && entries.containsKey(key))return 0;
            byte[] bytes=mem.string(value);
            check(entries.containsKey(key)||entries.size()<32,"Guest environment count exceeded");
            if(!key.equals(previousKey) || !java.util.Arrays.equals(bytes,previousValue)){
                check(bytes.length+key.length()+2<=table.capacity()-used,"Guest environment budget exceeded");
                previousKey=key;previousValue=bytes;previousOffset=used;
                table.position(used);
                table.put(key.getBytes(StandardCharsets.US_ASCII)).put((byte)'=').put(bytes).put((byte)0);
                used=table.position();
            }
            entries.put(key,previousOffset);
        }
        table.position(0);
        for(Integer offset:entries.values())table.putLong(BASE+offset);
        table.putLong(0);
        return 0;
    }
}
