// SPDX-License-Identifier: MIT
package local.windeck.ios;

import java.util.*;
import static local.windeck.ios.MachImage.*;

/** Minimal Foundation values used by a reviewed, programmatically constructed UIKit application. */
final class ProgramFoundation {
    private static final long STANDARD=0x2410L,TODAY=0x2411L;
    private final StoryApp app;
    private final ObjCHeap heap;
    private final DeckDefaults store;
    private DeckDefaults.Domain prefs;
    private String day;
    private static final class Formatter {boolean iso;}
    private static final class Lines {final List<String> lines=new ArrayList<>();}
    private static final class Dictionary {
        final TreeMap<String,Long> data=new TreeMap<>();
        final boolean mutable;
        Dictionary(boolean mutable){this.mutable=mutable;}
    }
    ProgramFoundation(StoryApp app,DeckDefaults store){this.app=app;heap=app.heap;this.store=store;}
    long formatter(){return heap.box(new Formatter());}
    void commit(){if(prefs!=null)prefs.commit();day=null;}
    long[] array(long id){
        Object a=heap.get(id);
        require(a instanceof long[],"PROGRAM_ARRAY");
        return (long[])a;
    }
    private long defaults(String key,long a,long b){
        if(prefs==null)prefs=store.open(ProgramProfile.CODE);
        if(key.equals("synchronize")){
            // Report disk success only after the host confirms the atomic replacement.
            // An explicitly volatile domain never reports an on-disk save.
            prefs.commit();
            return store.volatileOnly()?0:1;
        }
        if(key.equals("setInteger:forKey:")){prefs.set(heap.string(b),a);return 0;}
        if(key.equals("setObject:forKey:")){
            Object v=heap.get(a);
            if(v instanceof Dictionary)v=Collections.unmodifiableMap(new TreeMap<>(((Dictionary)v).data));
            else require(v instanceof String,"DEFAULTS_OBJECT");
            prefs.set(heap.string(b),v);return 0;
        }
        Object v=prefs.get(heap.string(a));
        switch(key){
            case "integerForKey:":return v instanceof Long?(Long)v:0;
            case "stringForKey:":return v instanceof String?heap.box(v):0;
            case "dictionaryForKey:":
                if(!(v instanceof Map))return 0;
                Dictionary copy=new Dictionary(false);
                for(Map.Entry<?,?> e:((Map<?,?>)v).entrySet())copy.data.put((String)e.getKey(),(Long)e.getValue());
                return heap.box(copy);
            default:throw fault("DEFAULTS_SELECTOR");
        }
    }
    private long dictionary(Dictionary m,String key,long a,long b){
        switch(key){
            case "mutableCopy":{
                Dictionary d=new Dictionary(true);d.data.putAll(m.data);return heap.box(d);
            }
            case "allKeys":{
                long[] out=new long[m.data.size()];int n=0;
                for(String k:m.data.keySet())out[n++]=heap.value(k);
                return heap.box(out);
            }
            case "objectForKeyedSubscript:":{
                Long v=m.data.get(heap.string(a));return v==null?0:heap.box(v);
            }
            case "setObject:forKeyedSubscript:":{
                Object value=heap.get(a);
                require(m.mutable && value instanceof Long && m.data.size()<33,"DICTIONARY_TYPE");
                m.data.put(heap.string(b),(Long)value);return 0;
            }
            case "removeObjectForKey:":
                require(m.mutable,"IMMUTABLE");
                m.data.remove(heap.string(a));return 0;
            default:throw fault("DICTIONARY_SELECTOR");
        }
    }
    private long list(long self,String key,long a,long b,long count,Core cpu){
        long[] items=array(self);
        switch(key){
            case "count":return items.length;
            case "objectAtIndexedSubscript:":return items[span(a,1,items.length)];
            case "subarrayWithRange:":{
                int start=span(a,b,items.length);return heap.box(Arrays.copyOfRange(items,start,start+(int)b));
            }
            case "sortedArrayUsingSelector:":{
                require("compare:".equals(app.types.selector(a)),"SORT_SELECTOR");
                long[] output=items.clone();
                for(int i=1;i<output.length;i++){
                    long v=output[i];int j=i;
                    while(j>0&&heap.string(output[j-1]).compareTo(heap.string(v))>0){
                        output[j]=output[j-1];j--;
                    }
                    output[j]=v;
                }
                return heap.box(output);
            }
            case "reverseObjectEnumerator":{
                long[] output=new long[items.length];
                for(int i=0;i<items.length;i++)output[items.length-1-i]=items[i];
                return heap.box(output);
            }
            case "allObjects":return self;
            case "countByEnumeratingWithState:objects:count:":{
                long index=cpu.word(a);
                require(index>=0&&index<=items.length&&count>=1&&count<=32,"ENUMERATION");
                int n=(int)Math.min(items.length-index,count);
                if(n==0)return 0;
                cpu.word(a,index+n);cpu.word(a+8,b);cpu.word(a+16,a+24);cpu.word(a+24,1);
                for(int i=0;i<n;i++)cpu.word(b+8*i,items[(int)index+i]);
                return n;
            }
            default:throw fault("ARRAY_SELECTOR");
        }
    }
    private long format(String fmt,Core cpu){
        StringBuilder text=new StringBuilder();
        int n=0;
        for(int i=0;i<fmt.length();i++){
            char c=fmt.charAt(i);
            if(c!='%'){text.append(c);continue;}
            require(++i<fmt.length() && n<=5,"PROGRAM_FORMAT");
            c=fmt.charAt(i);
            if(c=='%'){text.append('%');continue;}
            long v=cpu.stackArg(n++*8,8);
            if(c=='l' && ++i<fmt.length() && fmt.charAt(i)=='d')text.append(v);
            else if(c=='d')text.append((int)v);
            else if(c=='@'){
                Object value=heap.get(v);
                require(value instanceof Long||value instanceof String,"FORMAT_OBJECT");text.append(value);
            }else throw fault("PROGRAM_FORMAT");
        }
        require(text.length()<=256,"PROGRAM_FORMAT_LENGTH");
        return heap.box(text.toString());
    }
    boolean message(String key,long[] x,Core cpu){
        long self=x[0],a=x[2],b=x[3];
        String type=ProgramProfile.kind(self);
        if(type!=null){
            switch(type){
                case "NSUserDefaults":require(key.equals("standardUserDefaults"),"PROGRAM_DEFAULTS");x[0]=STANDARD;break;
                case "NSDate":require(key.equals("date"),"PROGRAM_DATE");x[0]=TODAY;break;
                case "NSString":require(key.equals("stringWithFormat:"),"PROGRAM_STRING");x[0]=format(heap.string(a),cpu);break;
                case "NSNumber":
                    require(key.equals("numberWithInt:")||key.equals("numberWithInteger:"),"PROGRAM_NUMBER");
                    x[0]=heap.box(key.equals("numberWithInt:")?(long)(int)a:a);break;
                case "NSArray":
                    require(key.equals("arrayWithObjects:count:") && b>0 && b<=32,"ARRAY_INIT");
                    x[0]=heap.box(cpu.words(a,(int)b));break;
                case "NSMutableArray":
                    require(key.equals("array"),"LINES_INIT");x[0]=heap.box(new Lines());break;
                case "NSMutableDictionary":
                    require(key.equals("dictionary"),"DICT_INIT");x[0]=heap.box(new Dictionary(true));break;
                default:return false;
            }
            return true;
        }
        if(self==STANDARD){x[0]=defaults(key,a,b);return true;}
        Object item=heap.get(self);
        if(item instanceof String){
            if(key.equals("isEqualToString:"))x[0]=item.equals(heap.get(a))?1:0;
            else if(key.equals("length"))x[0]=((String)item).length();
            else throw fault("PROGRAM_VALUE");
        }else if(item instanceof Long&&key.equals("integerValue"))x[0]=(Long)item;
        else if(item instanceof Formatter){
            Formatter formatter=(Formatter)item;
            if(key.equals("setDateFormat:")){
                require("yyyy-MM-dd".equals(heap.string(a)),"DATE_FORMAT");formatter.iso=true;
            }else{
                require(key.equals("stringFromDate:")&&a==TODAY&&formatter.iso,"DATE_INPUT");
                if(day==null)day=store.day();
                x[0]=heap.value(day);
            }
        }else if(item instanceof Dictionary)x[0]=dictionary((Dictionary)item,key,a,b);
        else if(item instanceof long[])x[0]=list(self,key,a,b,x[4],cpu);
        else if(item instanceof Lines){
            List<String> parts=((Lines)item).lines;
            if(key.equals("count"))x[0]=parts.size();
            else if(key.equals("addObject:")){
                require(parts.size()<16,"LINES_COUNT");parts.add(heap.string(a));
            }else if(key.equals("componentsJoinedByString:")){
                String sep=heap.string(a);require(sep.length()<=4,"LINES_SEPARATOR");
                String s=String.join(sep,parts);
                require(s.length()<=1024,"LINES_LENGTH");x[0]=heap.box(s);
            }else throw fault("LINES_SELECTOR");
        }else return false;
        return true;
    }
}
