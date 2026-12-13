package com.winlator.cmod;

/** Main-thread state machine. Time is monotonic elapsedRealtime, including sleep.
 * Never persisted. Only an acknowledged foreground service may defer a normal pause. */
final class DeskRunTimer {
    enum Change { NONE, RESUME_PENDING, DEFAULT_PAUSE, MANUAL_PAUSE }
    private String token;
    private long deadline;
    private boolean active,visible,covered,pausedDuringStart;
    boolean visible(){return visible;}
    void returnToApp(){visible=true;covered=false;pausedDuringStart=false;}
    boolean requested(){return token!=null;}
    boolean running(){return active;}
    boolean covered(){return covered;}
    String key(){return token;}
    boolean matches(String id){return id!=null && id.equals(token);}
    long remaining(long now){return token==null?0:Math.max(0L,deadline-now);}
    boolean begin(String id,int minutes,long now){
        if(token!=null || !visible || id==null || id.length()!=32 ||
                (minutes!=1 && minutes!=5 && minutes!=15 && minutes!=30) ||
                now<0 || now>Long.MAX_VALUE-1800000L)return false;
        token=id;deadline=now+60000L*minutes;return true;
    }
    boolean valid(String id,long now){return matches(id) && remaining(now)>0;}
    boolean shouldKeep(boolean normalPause,long now){
        visible=false;covered=normalPause;
        boolean keep=normalPause && active && remaining(now)>0;
        pausedDuringStart=normalPause && token!=null && !active;
        return keep;
    }
    Change acknowledge(String id,long now){
        if(!valid(id,now)||active)return Change.NONE;
        active=true;
        boolean resume=pausedDuringStart && covered;
        pausedDuringStart=false;
        return resume ? Change.RESUME_PENDING : Change.NONE;
    }
    Change end(String id,boolean manual){
        if(!matches(id))return Change.NONE;
        boolean restore=covered && active;
        active=false;pausedDuringStart=false;token=null;deadline=0;
        return manual ? Change.MANUAL_PAUSE : restore ? Change.DEFAULT_PAUSE : Change.NONE;
    }
}
