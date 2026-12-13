package dev.windeck.mac;

import java.util.function.BiPredicate;
import static dev.windeck.mac.Fault.check;

/**
 * A fixed invocation of the approved workspace editor, selected by the host.
 * The helper gets an empty private output and a read-only snapshot. The predicate
 * compares the input and proposed archive. Neither command nor path comes from a picker.
 */
public final class GuestExport {
    final DocumentRequest.Export format;
    private final String[] args;
    private final BiPredicate<byte[],byte[]> verify;
    public GuestExport(DocumentRequest.Export format,String[] arguments,BiPredicate<byte[],byte[]> verify){
        check(format!=null && format.archive() && arguments!=null && arguments.length>0 &&
                arguments.length<64 && verify!=null,"Invalid binary export recipe");
        this.format=format;args=arguments.clone();this.verify=verify;
        for(String arg:args)check(arg!=null && arg.length()<=8192 && arg.indexOf(0)<0,"Invalid fixed argument");
    }
    String[] arguments(){return args.clone();}
    boolean valid(byte[] original,byte[] output){
        return output.length>0 && output.length<=GuestVolume.MAX_BYTES && verify.test(original.clone(),output.clone());
    }
}
