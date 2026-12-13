package com.winlator.cmod;

/** UI-thread lease for one asynchronous Wine activation and its delayed fallback.
 * A later choice, any real focus transition, or disappearance retires the lease.
 * XIDs are recycled, so the original window object must still own the ID. */
final class DeskFocusRequest {
    private Ticket current;
    static final class Ticket {
        final int target;
        private final Object owner;
        private Ticket(int id,Object owner){this.target=id;this.owner=owner;}
    }
    Ticket begin(int id,Object owner){
        if(id<=0||owner==null)throw new IllegalArgumentException("Missing window");
        return current=new Ticket(id,owner);
    }
    void cancel(){current=null;}
    void removed(int id){if(current!=null&&current.target==id)cancel();}
    void focus(int previous,int active){
        if(previous!=active||current!=null&&current.target==active)cancel();
    }
    boolean pending(Ticket ticket,int active,Object owner){
        if(ticket==null||ticket!=current)return false;
        if(active==ticket.target||ticket.owner!=owner){cancel();return false;}
        return true;
    }
    boolean expire(Ticket ticket,int active,Object owner){
        if(!pending(ticket,active,owner))return false;
        cancel();
        return true;
    }
}
