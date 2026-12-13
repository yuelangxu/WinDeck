package dev.windeck.mac;

import java.nio.charset.StandardCharsets;
import java.time.*;
import static dev.windeck.mac.Fault.check;

/** A fixed C locale and UTC guest timezone. Never reads a host timezone or environment. */
final class ToolTime {
    private static final String[] DAYS={"Sunday","Monday","Tuesday","Wednesday","Thursday","Friday","Saturday"};
    private static final String[] MONTHS={"January","February","March","April","May","June","July","August","September","October","November","December"};
    private static final long UTC=Utility.STATE+1200;
    private final Memory mem;
    // Only an explicit host-supplied instant. No ambient device clock or timezone.
    Instant timestamp;
    private long seconds(){
        Fault.require(timestamp!=null,Fault.Reason.CLOCK,"Guest clock not provided");
        return timestamp.getEpochSecond();
    }
    long time(long destination){
        long value=seconds();
        if(destination!=0)mem.write(destination,8,value);
        return value;
    }
    long gettimeofday(long tv,long tz){
        check(tv!=0 && tz==0,"Expected a timeval and nil timezone");
        long value=seconds();
        mem.require(tv,16,Memory.W);
        mem.write(tv,8,value);mem.write(tv+8,4,timestamp.getNano()/1000);
        mem.write(tv+12,4,0);return 0;
    }
    ToolTime(Memory mem){
        this.mem=mem;mem.put(UTC,new byte[]{'U','T','C',0});
    }
    private int read(long buf,int index){return (int)mem.read(buf+index*4,4);}
    private static LocalDateTime normalized(int y,int month,int day,int hour,int min,int sec){
        LocalDateTime dt=LocalDateTime.of(y,1,1,0,0).plusMonths(month).plusDays((long)day-1)
            .plusHours(hour).plusMinutes(min).plusSeconds(sec);
        if(dt.getYear()<1 || dt.getYear()>9999)throw new DateTimeException("Year out of range");
        return dt;
    }
    private LocalDateTime date(long p){
        return normalized(read(p,5)+1900,read(p,4),read(p,3),read(p,2),read(p,1),read(p,0));
    }
    private void store(long out,LocalDateTime dt){
        int year=dt.getYear();
        if(year<1 || year>9999)throw new DateTimeException("Year out of range");
        mem.require(out,56,Memory.W);
        int[] values={dt.getSecond(),dt.getMinute(),dt.getHour(),dt.getDayOfMonth(),dt.getMonthValue()-1,
            year-1900,dt.getDayOfWeek().getValue()%7,dt.getDayOfYear()-1,0};
        for(int i=0;i<values.length;i++)mem.write(out+i*4,4,values[i]);
        mem.write(out+40,8,0);mem.write(out+48,8,UTC);
    }
    long toEpoch(long p){
        try{
            LocalDateTime dt=date(p);
            store(p,dt);return dt.toEpochSecond(ZoneOffset.UTC);
        }catch(DateTimeException invalid){return -1;}
    }
    long fromEpoch(long seconds,long dest){
        try{
            LocalDateTime dt=LocalDateTime.ofEpochSecond(mem.read(seconds,8),0,ZoneOffset.UTC);
            store(dest,dt);return dest;
        }catch(DateTimeException invalid){return 0;}
    }
    private static String digits(int value,int width){
        String s=Integer.toString(value);return "0000".substring(0,Math.max(0,width-s.length()))+s;
    }
    private String specification(long p){
        String fmt=mem.utf8(p);
        check(fmt.length()<=1024,"Time format too long");
        return fmt;
    }
    long format(long dest,long cap,long fmt,long tm){
        check(cap>=0,"Invalid time buffer size");
        String pattern=specification(fmt);
        LocalDateTime dt;
        try{dt=date(tm);}catch(DateTimeException invalid){return 0;}
        StringBuilder out=new StringBuilder();
        for(int i=0;i<pattern.length();i++){
            char ch=pattern.charAt(i);
            if(ch!='%'){out.append(ch);continue;}
            if(++i==pattern.length())return 0;
            int day=dt.getDayOfWeek().getValue()%7,month=dt.getMonthValue();
            switch(pattern.charAt(i)){
                case '%':out.append('%');break;
                case 'Y':out.append(digits(dt.getYear(),4));break;
                case 'y':out.append(digits(dt.getYear()%100,2));break;
                case 'm':out.append(digits(month,2));break;
                case 'd':out.append(digits(dt.getDayOfMonth(),2));break;
                case 'H':out.append(digits(dt.getHour(),2));break;
                case 'M':out.append(digits(dt.getMinute(),2));break;
                case 'S':out.append(digits(dt.getSecond(),2));break;
                case 'j':out.append(digits(dt.getDayOfYear(),3));break;
                case 'w':out.append(day);break;
                case 'A':out.append(DAYS[day]);break;
                case 'a':out.append(DAYS[day],0,3);break;
                case 'B':out.append(MONTHS[month-1]);break;
                case 'b':out.append(MONTHS[month-1],0,3);break;
                case 'Z':out.append("UTC");break;
                case 'z':out.append("+0000");break;
                case 'F':out.append(dt.toLocalDate());break;
                case 'T':out.append(digits(dt.getHour(),2)).append(':').append(digits(dt.getMinute(),2))
                    .append(':').append(digits(dt.getSecond(),2));break;
                default:throw new Fault("Unsupported strftime directive");
            }
        }
        byte[] bytes=out.toString().getBytes(StandardCharsets.UTF_8);
        if(bytes.length>=cap)return 0;
        if(bytes.length>0)mem.put(dest,bytes);
        mem.write(dest+bytes.length,1,0);
        return bytes.length;
    }
    long parse(long input,long fmt,long tm){
        byte[] src=mem.string(input);
        String pattern=specification(fmt);
        int[] fields={0,0,0,1,1,1900};int cursor=0;
        for(int i=0;i<pattern.length();i++){
            char c=pattern.charAt(i);
            if(c=='%' && i+1<pattern.length()){
                c=pattern.charAt(++i);
                if(c!='%'){
                    int field="SMHdmY".indexOf(c);
                    check(field>=0,"Unsupported strptime directive");
                    int width=field==5?4:2,n=0,start=cursor;
                    while(cursor<src.length && cursor-start<width && src[cursor]>='0' && src[cursor]<='9')
                        n=n*10+src[cursor++]-'0';
                    if(cursor==start)return 0;
                    fields[field]=n;continue;
                }
            }
            if(cursor==src.length || (src[cursor++]&255)!=c)return 0;
        }
        try{
            store(tm,LocalDateTime.of(fields[5],fields[4],fields[3],fields[2],fields[1],fields[0]));
            return input+cursor;
        }catch(DateTimeException invalid){return 0;}
    }
}
