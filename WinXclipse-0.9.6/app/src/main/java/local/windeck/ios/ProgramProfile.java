// SPDX-License-Identifier: MIT
package local.windeck.ios;

import static local.windeck.ios.MachImage.*;

/** Additional bindings are enabled only for an independently reviewed, exact program image. */
final class ProgramProfile {
    private ProgramProfile() {}
    static final int WIDTH=414, HEIGHT=896;
    static final String PLIST="231db41b709f6bc017212b5696242c37af7beeca37e1cb4148ecf1d319f0b9cd";
    static final String CODE="beec55774e18ab37fa43b91626d71cfbf88a8ccd93a96103cac4fd7fe20cb434";
    static final String UN="/System/Library/Frameworks/UserNotifications.framework/UserNotifications";
    static final long BASE=0x2000, STACK_BLOCK=0x602;
    private static final String PREFIX="_OBJC_CLASS_$_";
    private static final String[] CLASSES={
        "NSArray","NSDate","NSDateComponents","NSDateFormatter","NSMutableArray","NSMutableDictionary","NSNumber",
        "NSString","NSUserDefaults","NSLayoutConstraint","UIActivityViewController","UIAlertAction","UIAlertController",
        "UIBarButtonItem","UIButton","UIColor","UIFont","UIImpactFeedbackGenerator","UILabel","UINavigationController",
        "UIProgressView","UIScreen","UIScrollView","UISegmentedControl","UIStackView","UIStepper","UIView","UIWindow",
        "UNCalendarNotificationTrigger","UNMutableNotificationContent","UNNotificationRequest","UNNotificationSound","UNUserNotificationCenter"
    };
    static long binding(String symbol){
        if(!symbol.startsWith(PREFIX))return 0;
        for(int i=0;i<CLASSES.length;i++)if(symbol.regionMatches(PREFIX.length(),CLASSES[i],0,CLASSES[i].length())
                && symbol.length()==PREFIX.length()+CLASSES[i].length())return BASE+i;
        return 0;
    }
    static String kind(long type) {
        return type>=BASE&&type<BASE+CLASSES.length?CLASSES[(int)(type-BASE)]:null;
    }
    static boolean extraType(String type) {
        switch(type){
            case "@32@0:8@16:24":case "v24@0:8q16":case "q16@0:8":case "v40@0:8@16@24@?32":return true;
            default:return false;
        }
    }
    static String literal(MachImage image,long ptr,long count) {
        require(count>0&&count<=128,"APP_UTF16_LENGTH");
        int n=(int)count;
        int pos=image.offset(ptr,2*n,1);
        String s=new String(image.data.array(),pos,2*n,java.nio.charset.StandardCharsets.UTF_16LE);
        require(s.length()==n&&s.indexOf('\ufffd')<0&&s.indexOf('\0')<0,"APP_UTF16");
        return s;
    }
}
