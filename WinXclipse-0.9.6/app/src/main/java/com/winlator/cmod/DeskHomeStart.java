package com.winlator.cmod;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/** Start is an ordinary set of Android views. Only visible program rows are inflated. */
final class DeskHomeStart extends LinearLayout {
    private static final String[] PLACES={"documents","downloads","computer","panel","personal","profile","tests","help","native"};
    private final float density;
    private final DeskArt art;
    private final Consumer<String> open;
    private final ListView programs;
    private final ArrayList<DeskHomeModel.Item> matches=new ArrayList<>();
    private final Results adapter=new Results();
    private final EditText query;
    private final TextView all;
    private final LinearLayout places;
    private final boolean slim;
    private DeskHomeModel model;
    private boolean showAll;

    private int dp(float n){return Math.round(n*density);}
    private GradientDrawable shape(float radius,int border,int... colors){
        GradientDrawable d=new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,colors);
        d.setCornerRadius(dp(radius));if(border!=0)d.setStroke(Math.max(dp(.75f),1),border);return d;
    }
    private Drawable tile(boolean dark){
        StateListDrawable states=new StateListDrawable();
        for(int attr:new int[]{android.R.attr.state_pressed,android.R.attr.state_focused,android.R.attr.state_hovered}){
            states.addState(new int[]{attr},dark?shape(3,0x88bcdaf1,0x77acdffb,0x556788a3):shape(3,0xff80bce2,0xffeffaff,0xffc5e5f9));
        }
        states.addState(new int[]{},new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));return states;
    }
    private TextView label(String text,int color,float size){
        TextView t=new TextView(getContext());t.setGravity(Gravity.CENTER_VERTICAL);
        t.setTextColor(color);t.setTextSize(TypedValue.COMPLEX_UNIT_PX,dp(size));t.setText(text);
        t.setSingleLine();t.setEllipsize(TextUtils.TruncateAt.END);t.setIncludeFontPadding(false);
        return t;
    }
    private ImageView icon(String id){
        ImageView i=new ImageView(getContext());i.setScaleType(ImageView.ScaleType.FIT_CENTER);
        i.setImageBitmap(art.icon(id));i.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);return i;
    }
    private LinearLayout column(){
        LinearLayout v=new LinearLayout(getContext());v.setOrientation(VERTICAL);return v;
    }
    private void interactive(View button,Runnable action,boolean dark){
        button.setBackground(tile(dark));button.setFocusable(true);button.setOnClickListener(v->action.run());
    }
    DeskHomeStart(Context context,DeskArt art,DeskHomeModel model,boolean slim,Consumer<String> open){
        super(context);density=getResources().getDisplayMetrics().density;
        this.art=art;this.open=open;this.model=model;this.slim=slim;
        setFocusableInTouchMode(true);setClickable(true);setOrientation(HORIZONTAL);setPadding(dp(6),dp(6),dp(6),dp(6));
        setBackground(shape(8,0xb8d7ebfa,0xfa356894,0xfa204469,0xfc142f4c));
        setElevation(dp(8));setClipToPadding(false);setClipChildren(false);
        LinearLayout left=column();left.setBackground(shape(4,0xff183d5d,0xffffffff,0xffffffff,0xfff2f6fa));
        left.setPadding(dp(3),dp(4),dp(3),dp(6));
        addView(left,new LayoutParams(0,-1,58));
        FrameLayout area=new FrameLayout(context);
        left.addView(area,new LayoutParams(-1,0,1));
        programs=new ListView(context);programs.setDivider(null);programs.setDividerHeight(0);
        programs.setVerticalScrollBarEnabled(true);programs.setSelector(tile(false));programs.setAdapter(adapter);
        programs.setOnItemClickListener((list,child,pos,id)->{
            if(pos>=0&&pos<matches.size())open.accept(matches.get(pos).id);
        });
        area.addView(programs,-1,-1);
        TextView empty=label("No matches",0xff364758,14);empty.setGravity(Gravity.CENTER);area.addView(empty,-1,-1);programs.setEmptyView(empty);
        View divider=new View(context);divider.setBackgroundColor(0xffd9e2e9);left.addView(divider,-1,dp(1));
        all=label("",0xff172f4a,slim?12:14);all.setPadding(dp(10),0,dp(5),0);
        interactive(all,this::togglePrograms,false);
        left.addView(all,-1,dp(slim?33:38));

        FrameLayout search=new FrameLayout(context);
        search.setBackground(shape(2,0xff8996a5,0xfffafafa,Color.WHITE));search.setPadding(dp(3),dp(2),dp(3),dp(2));
        LayoutParams searchLp=new LayoutParams(-1,dp(slim?32:34));searchLp.setMargins(dp(6),dp(6),dp(6),dp(2));left.addView(search,searchLp);
        query=new EditText(context);
        query.setBackground(null);query.setSingleLine();query.setHint("Search programs and settings");query.setHintTextColor(0xff626f78);
        query.setTextColor(0xff182736);query.setTextSize(TypedValue.COMPLEX_UNIT_PX,dp(slim?12:13));
        query.setPadding(dp(4),0,dp(21),0);query.setGravity(Gravity.CENTER_VERTICAL);
        query.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        query.setImeOptions(EditorInfo.IME_ACTION_SEARCH|EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        query.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){refresh();}
            public void afterTextChanged(Editable e){}
        });
        query.setOnEditorActionListener((v,id,event)->{
            if(event==null||event.getAction()==KeyEvent.ACTION_DOWN)launchFirst();
            return true;
        });
        search.addView(query,-1,-1);
        View glass=new View(context){
            final android.graphics.Paint ink=new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            @Override protected void onDraw(android.graphics.Canvas c){
                ink.setColor(0xff4177a4);ink.setStyle(android.graphics.Paint.Style.STROKE);ink.setStrokeWidth(dp(1.5f));
                ink.setStrokeCap(android.graphics.Paint.Cap.ROUND);
                c.drawCircle(dp(10),dp(7),dp(3.7f),ink);c.drawLine(dp(7),dp(10),dp(3),dp(14),ink);
            }
        };
        glass.setContentDescription("Search");glass.setOnClickListener(v->launchFirst());
        search.addView(glass,new FrameLayout.LayoutParams(dp(18),dp(18),Gravity.END|Gravity.CENTER_VERTICAL));

        LinearLayout right=column();right.setGravity(Gravity.CENTER_HORIZONTAL);right.setClipChildren(true);right.setClipToPadding(false);
        right.setPadding(dp(7),0,dp(5),0);addView(right,new LayoutParams(0,-1,42));
        if(!slim){
            ImageView frame=icon("user");frame.setPadding(dp(5),dp(5),dp(5),dp(5));
            frame.setBackground(shape(6,0xff214664,0xffd5e8f9,0xff7599b5,0xff355f80));
            LayoutParams frameLp=new LayoutParams(dp(50),dp(50));frameLp.topMargin=0;frameLp.bottomMargin=-dp(2);right.addView(frame,frameLp);
        }
        TextView user=label("WinDeck",Color.WHITE,slim?13:16);
        user.setGravity(Gravity.CENTER);user.setTypeface(Typeface.DEFAULT_BOLD);user.setShadowLayer(dp(2),0,dp(1),0x99001b2e);
        right.addView(user,-1,dp(slim?26:32));
        ScrollView disk=new ScrollView(context);disk.setVerticalScrollBarEnabled(false);places=column();disk.addView(places,-1,-2);
        right.addView(disk,new LayoutParams(-1,0,1));
        for(String key:PLACES){
            DeskHomeModel.Item item=model.items.get(key);if(item==null)continue;
            if(key.equals("panel")||key.equals("help")){
                View line=new View(context);
                line.setBackground(shape(0,0,0xff0f2f49,0x886987a0));
                LayoutParams lp=new LayoutParams(-1,dp(2));lp.setMargins(dp(8),dp(4),dp(8),dp(4));places.addView(line,lp);
            }
            TextView b=label(item.title,Color.WHITE,slim?12:14);b.setPadding(dp(10),0,dp(3),0);
            b.setShadowLayer(dp(1),0,dp(1),0x990c1b31);interactive(b,()->open.accept(key),true);
            places.addView(b,-1,dp(slim?33:35));
        }
        LinearLayout power=new LinearLayout(context);power.setGravity(Gravity.CENTER);
        power.setPadding(dp(5),0,dp(6),0);power.addView(icon("power"),dp(19),dp(19));
        power.addView(label("  Shut down",Color.WHITE,slim?12:14),-2,-1);
        power.setBackground(shape(3,0xff112538,0xff879caf,0xff455f77,0xff203951,0xff355471));
        power.setFocusable(true);power.setOnClickListener(v->open.accept("power"));
        LayoutParams lp=new LayoutParams(dp(slim?98:115),dp(30));lp.topMargin=dp(4);right.addView(power,lp);
        refresh();
    }
    private void togglePrograms(){showAll=!showAll;query.setText("");}
    private void launchFirst(){if(!matches.isEmpty())open.accept(matches.get(0).id);}
    private void refresh(){
        matches.clear();
        String term=query.getText().toString().trim().toLowerCase(Locale.ROOT);
        List<DeskHomeModel.Item> list=term.isEmpty()&&!showAll?model.start:model.all;
        for(DeskHomeModel.Item item:list)if(item.matches(term))matches.add(item);
        adapter.notifyDataSetChanged();programs.setSelection(0);
        all.setText(showAll?"◀    Back":"▶    All Programs");
    }
    void update(DeskHomeModel next){
        model=next;
        if(getVisibility()==VISIBLE)refresh();
    }
    void showMenu(){
        requestFocus();showAll=false;query.setText("");refresh();setVisibility(VISIBLE);requestFocus();
    }
    void dismiss(){
        if(query.hasFocus()){
            InputMethodManager keyboard=getContext().getSystemService(InputMethodManager.class);
            if(keyboard!=null)keyboard.hideSoftInputFromWindow(getWindowToken(),0);
            query.clearFocus();
        }
        setVisibility(GONE);
    }
    DeskHomeModel.Item hit(float screenX,float screenY){
        int[] pos=new int[2];programs.getLocationOnScreen(pos);
        int i=programs.pointToPosition((int)(screenX-pos[0]),(int)(screenY-pos[1]));
        return i>=0&&i<matches.size()?matches.get(i):null;
    }
    private final class Results extends BaseAdapter{
        public int getCount(){return matches.size();}
        public Object getItem(int i){return matches.get(i);}
        public long getItemId(int i){return i;}
        public View getView(int i,View recycled,ViewGroup parent){
            LinearLayout row=(LinearLayout)recycled;
            if(row==null){
                row=new LinearLayout(getContext());row.setGravity(Gravity.CENTER_VERTICAL);
                row.setLayoutParams(new android.widget.AbsListView.LayoutParams(-1,dp(slim?41:42)));
                row.setPadding(dp(8),0,dp(4),0);row.addView(icon("app"),dp(slim?27:33),dp(slim?27:33));
                TextView title=label("",0xff142536,slim?13:14);title.setPadding(dp(9),0,0,0);row.addView(title,-1,-1);
            }
            DeskHomeModel.Item item=matches.get(i);
            ((ImageView)row.getChildAt(0)).setImageBitmap(art.icon(item.icon));
            ((TextView)row.getChildAt(1)).setText(item.title);row.setContentDescription(item.title);
            return row;
        }
    }
}
