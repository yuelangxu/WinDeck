package com.winlator.cmod.aexe;

/** Only a version and install times are persisted. No paths, permissions, archive or user files. */
final class ObbTicket {
    private final long version, before, installed;
    ObbTicket(long version,long before,long installed) {
        this.version=version;this.before=before;this.installed=installed;
    }
    String encode(){return version+"|"+before+"|"+installed;}
    static boolean pending(String value,long version,long updated,boolean ourInstaller){
        if(value==null || !ourInstaller)return false;
        String[] fields=value.split("\\|",-1);
        if(fields.length!=3)return false;
        try{
            long target=Long.parseLong(fields[0]), previous=Long.parseLong(fields[1]), stamp=Long.parseLong(fields[2]);
            // Never hold an unchanged pre-install APK or a subsequent outside update.
            return version==target && (stamp==0 ? updated!=previous : updated==stamp);
        }catch(NumberFormatException ignored){return false;}
    }
}
