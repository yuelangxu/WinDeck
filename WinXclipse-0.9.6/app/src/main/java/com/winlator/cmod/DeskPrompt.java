package com.winlator.cmod;

import android.app.Activity;
import android.app.Dialog;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * App-owned decisions stay native. Browser pages, files and desktop scripts cannot
 * choose a duration, grant a permission, or press an installer button. Android
 * system confirmation and permission sheets are always left to the OS.
 */
public final class DeskPrompt {
    private static final int MATCH=ViewGroup.LayoutParams.MATCH_PARENT, WRAP=ViewGroup.LayoutParams.WRAP_CONTENT;
    private final Activity owner;
    private final boolean mac,modern,classic,xp;
    private final int accent,ink,base,round;
    private String title="",message="";
    private String[] choices;
    private int selected;
    private DialogInterface.OnClickListener select;
    private final Action[] actions=new Action[3];
    private static final class Action {
        final String name;
        final int id;
        final DialogInterface.OnClickListener listener;
        Action(String label,int which,DialogInterface.OnClickListener fn){name=label;id=which;listener=fn;}
    }
    public DeskPrompt(Activity a){
        owner=a;
        SharedPreferences p=DeskWorkspace.prefs(a);
        String theme="meadow".equals(p.getString("skin","aero"))?p.getString("classic",""):"aero";
        mac=theme.startsWith("mac");modern=theme.equals("win11");
        classic=theme.equals("win2000")||theme.equals("win98")||theme.equals("win95");
        xp=!classic&&!mac&&!modern&&!"aero".equals(theme);
        accent=mac?0xff0069da:modern?0xff0067c0:classic?0xff000080:xp?0xff1458c9:0xff176dae;
        ink=classic||xp?Color.BLACK:0xff182331;
        base=classic?0xffd4d0c8:xp?0xffece9d8:Color.WHITE;
        round=mac?12:modern?8:classic?0:6;
    }
    public DeskPrompt setTitle(String value){title=value;return this;}
    public DeskPrompt setMessage(String value){message=value;return this;}
    public DeskPrompt setSingleChoiceItems(String[] labels,int index,DialogInterface.OnClickListener listener){
        choices=labels.clone();selected=index;select=listener;return this;
    }
    public DeskPrompt setPositiveButton(String name,DialogInterface.OnClickListener fn){
        actions[2]=new Action(name,DialogInterface.BUTTON_POSITIVE,fn);return this;
    }
    public DeskPrompt setNegativeButton(String name,DialogInterface.OnClickListener fn){
        actions[1]=new Action(name,DialogInterface.BUTTON_NEGATIVE,fn);return this;
    }
    public DeskPrompt setNeutralButton(String name,DialogInterface.OnClickListener fn){
        actions[0]=new Action(name,DialogInterface.BUTTON_NEUTRAL,fn);return this;
    }
    private int dp(int value){return Math.round(owner.getResources().getDisplayMetrics().density*value);}
    private GradientDrawable panel(int fill,int edge,int radius){
        GradientDrawable bg=new GradientDrawable();bg.setColor(fill);bg.setCornerRadius(dp(radius));
        if(edge!=0)bg.setStroke(Math.max(1,dp(1)),edge);return bg;
    }
    private LinearLayout row(boolean vertical){
        LinearLayout r=new LinearLayout(owner);r.setOrientation(vertical?LinearLayout.VERTICAL:LinearLayout.HORIZONTAL);
        return r;
    }
    private TextView label(String s,int size,boolean bold){
        TextView v=new TextView(owner);v.setText(s);v.setTextSize(TypedValue.COMPLEX_UNIT_SP,size);
        v.setTextColor(ink);v.setTypeface(Typeface.DEFAULT,bold?Typeface.BOLD:Typeface.NORMAL);return v;
    }
    private Button button(Dialog dialog,Action a,boolean[] delivered){
        boolean primary=a.id==DialogInterface.BUTTON_POSITIVE;
        boolean solid=primary&&(mac||modern);
        Button v=new Button(owner);
        v.setAllCaps(false);v.setText(a.name);v.setTextSize(TypedValue.COMPLEX_UNIT_SP,14);
        v.setMinHeight(dp(40));v.setMinimumHeight(dp(40));v.setMinWidth(dp(84));v.setMinimumWidth(dp(84));
        v.setPadding(dp(10),dp(6),dp(10),dp(6));v.setTextColor(solid?Color.WHITE:ink);
        v.setStateListAnimator(null);
        int corners=classic?0:mac?7:modern?4:3;
        StateListDrawable states=new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_pressed},panel(solid?0xff004b91:0xffccdff3,accent,corners));
        states.addState(new int[]{android.R.attr.state_focused},panel(solid?0xff03519d:0xffe5f3ff,accent,corners));
        states.addState(new int[0],panel(solid?accent:classic?base:0xfffcfcfc,primary?accent:0xffa6acb5,corners));
        v.setBackground(states);
        v.setOnClickListener(view->{
            if(delivered[0]||!dialog.isShowing()||owner.isFinishing()||owner.isDestroyed())return;
            delivered[0]=true;
            try{if(a.listener!=null)a.listener.onClick(dialog,a.id);}
            finally{dialog.dismiss();}
        });
        return v;
    }
    public Dialog create(){
        Dialog d=new Dialog(owner,android.R.style.Theme_Material_Light_Dialog_NoActionBar);
        d.setOwnerActivity(owner);d.setTitle(title);d.setCanceledOnTouchOutside(false);
        d.setOnKeyListener((dialog,code,event)->{
            if(code==KeyEvent.KEYCODE_ESCAPE||(code==KeyEvent.KEYCODE_F4&&event.isAltPressed())){
                if(event.getAction()==KeyEvent.ACTION_UP)dialog.cancel();
                return true;
            }
            return false;
        });
        Window win=d.getWindow();
        win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        win.setDimAmount(.18f);
        win.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        if(Build.VERSION.SDK_INT>=31)win.setBackgroundBlurRadius(0);
        int dw=owner.getResources().getDisplayMetrics().widthPixels;
        int dh=owner.getResources().getDisplayMetrics().heightPixels;
        int available=owner.getWindow().getDecorView().getWidth();
        if(available>0)dw=Math.min(dw,available);
        int width=Math.min(dp(482),Math.max(1,dw-dp(24)));
        int cap=Math.max(dp(96),dh-dp(44));
        int border=classic?3:modern||mac?1:5;
        int rim=classic?0xffaaa798:xp?0xff185bd6:modern||mac?0xffd4d9e2:0xe4b4d7ef;
        LinearLayout outer=row(true);outer.setBackground(panel(rim,classic?0xff444444:0x55436688,round));
        outer.setPadding(dp(border),dp(border),dp(border),dp(border));
        outer.setClipToOutline(true);
        TextView caption=label(title,mac||modern?17:14,mac||modern||classic||xp);
        caption.setPadding(dp(14),dp(8),dp(14),dp(8));caption.setMaxLines(2);
        caption.setEllipsize(TextUtils.TruncateAt.END);
        if(xp||classic)caption.setTextColor(Color.WHITE);
        if(classic||xp)caption.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{accent,classic?0xff497ec3:0xff3280ed}));
        else if(modern||mac)caption.setBackgroundColor(mac?0xfff1f1f4:0xfff6f8fb);
        caption.setGravity(mac?Gravity.CENTER:Gravity.CENTER_VERTICAL|Gravity.START);
        if(Build.VERSION.SDK_INT>=28)caption.setAccessibilityHeading(true);
        outer.addView(caption,MATCH,WRAP);
        LinearLayout content=row(true);content.setBackgroundColor(base);
        TextView copy=label(message,14,false);copy.setLineSpacing(dp(2),1f);
        copy.setPadding(dp(18),dp(15),dp(18),dp(14));content.addView(copy,MATCH,WRAP);
        if(choices!=null){
            RadioGroup options=new RadioGroup(owner);options.setPadding(dp(16),0,dp(16),dp(10));
            for(int i=0;i<choices.length;i++){
                RadioButton choice=new RadioButton(owner);choice.setText(choices[i]);choice.setTextColor(ink);
                choice.setId(View.generateViewId());choice.setMinimumHeight(dp(40));choice.setPadding(dp(9),0,0,0);
                choice.setButtonTintList(ColorStateList.valueOf(accent));
                options.addView(choice,MATCH,WRAP);if(selected==i)options.check(choice.getId());
            }
            options.setOnCheckedChangeListener((group,id)->{
                int index=group.indexOfChild(group.findViewById(id));
                if(index>=0&&select!=null)select.onClick(d,index);
            });content.addView(options,MATCH,WRAP);
        }
        boolean[] delivered={false};
        boolean stack=width<dp(actions[0]==null?286:432)*owner.getResources().getConfiguration().fontScale;
        LinearLayout footer=row(stack);footer.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        footer.setPadding(dp(10),dp(8),dp(10),dp(8));
        footer.setBackgroundColor(classic||xp?base:mac?0xfff3f3f5:0xfff0f3f7);
        Button cancel=null;
        for(Action action:actions)if(action!=null){
            Button v=button(d,action,delivered);
            if(action.id==DialogInterface.BUTTON_NEGATIVE)cancel=v;
            LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(stack?MATCH:WRAP,WRAP);
            p.setMargins(dp(3),dp(3),dp(3),dp(3));
            footer.addView(v,p);
            if(!stack&&action.id==DialogInterface.BUTTON_NEUTRAL)
                footer.addView(new View(owner),new LinearLayout.LayoutParams(0,1,1f));
        }
        content.addView(footer,MATCH,WRAP);
        ScrollView scroll=new ScrollView(owner){
            @Override protected void onMeasure(int w,int h){
                int limit=MeasureSpec.getMode(h)==MeasureSpec.UNSPECIFIED?cap:Math.min(cap,MeasureSpec.getSize(h));
                super.onMeasure(w,MeasureSpec.makeMeasureSpec(limit,MeasureSpec.AT_MOST));
            }
        };
        scroll.addView(content,MATCH,WRAP);outer.addView(scroll,MATCH,WRAP);
        d.setContentView(outer);
        win.setLayout(width,WRAP);
        // Keyboard confirmation defaults to Cancel. A touch on the content
        // or a stale accessibility action cannot submit a second choice.
        if(cancel!=null)cancel.requestFocus();
        return d;
    }
    // Status lives inside the activity above the taskbar. It has no window,
    // input channel, buttons or touch listener. Only decisions use a Dialog.
    static final class Status {
        private TextView view;
        private final Runnable timeout=this::dismiss;
        void dismiss(){
            TextView old=view;view=null;
            if(old==null)return;
            old.removeCallbacks(timeout);
            if(old.getParent() instanceof ViewGroup)((ViewGroup)old.getParent()).removeView(old);
        }
        void show(Activity activity,String message){
            dismiss();
            if(activity.isFinishing()||activity.isDestroyed())return;
            View content=activity.findViewById(android.R.id.content);
            if(!(content instanceof android.widget.FrameLayout))return;
            DeskPrompt theme=new DeskPrompt(activity);
            TextView label=theme.label(message,14,false);
            label.setBackground(theme.panel(theme.base,theme.accent,theme.round));
            label.setPadding(theme.dp(16),theme.dp(10),theme.dp(16),theme.dp(10));
            label.setElevation(theme.dp(6));label.setMaxWidth(theme.dp(358));
            label.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            label.setFocusable(false);label.setClickable(false);label.setLongClickable(false);
            android.widget.FrameLayout.LayoutParams params=new android.widget.FrameLayout.LayoutParams(
                    WRAP,WRAP,Gravity.BOTTOM|Gravity.END);
            params.setMargins(theme.dp(12),theme.dp(12),theme.dp(12),theme.dp(58));
            ((ViewGroup)content).addView(label,params);
            view=label;
            label.postDelayed(timeout,4500L);
        }
    }
    public void show(){create().show();}
    public static void message(Activity owner,String title,String text){
        if(!owner.isFinishing()&&!owner.isDestroyed())new DeskPrompt(owner).setTitle(title)
                .setMessage(text).setPositiveButton("OK",null).show();
    }
}

