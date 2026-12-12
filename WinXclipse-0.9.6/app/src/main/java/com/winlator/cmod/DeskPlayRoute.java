package com.winlator.cmod;

/** Package availability, display access and Play certification are distinct. */
final class DeskPlayRoute {
    enum State { ABSENT, DISABLED, NOT_LAUNCHABLE, UNVERIFIED, AVAILABLE }
    enum Target { TABLET, ANDROID_SPACE, SETUP }
    final State store, services, framework;
    final boolean paired;
    DeskPlayRoute(State store,State services,State framework,boolean paired) {
        this.store=store;
        this.services=services;
        this.framework=framework;
        this.paired=paired;
    }
    boolean local() {
        return store==State.AVAILABLE && services==State.AVAILABLE && framework==State.AVAILABLE && paired;
    }
    Target choose(boolean linkedReady,boolean preferLinked){
        if(linkedReady&&preferLinked)return Target.ANDROID_SPACE;
        if(local())return Target.TABLET;
        return linkedReady?Target.ANDROID_SPACE:Target.SETUP;
    }
    String reason(){
        if(store!=State.AVAILABLE)return description("Google Play Store",store);
        if(services!=State.AVAILABLE)return description("Google Play services",services);
        if(framework!=State.AVAILABLE)return description("Google Services Framework",framework);
        if(!paired)return "The Play Store and Play services signatures differ.";
        return "The system Play Store and Google services are available.";
    }
    private static String description(String title,State value){
        switch(value){
            case ABSENT:return title+" was not found.";
            case DISABLED:return title+" is disabled or suspended.";
            case NOT_LAUNCHABLE:return title+" has no accessible launcher.";
            case UNVERIFIED:return title+" could not be verified as a system component.";
            default:return title+" is available.";
        }
    }
}
