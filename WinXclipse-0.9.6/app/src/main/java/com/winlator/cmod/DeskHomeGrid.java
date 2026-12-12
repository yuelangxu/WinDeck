package com.winlator.cmod;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.TextView;

import java.util.function.Consumer;

import static com.winlator.cmod.DeskHomeModel.Item;

/** Column-major icons, same 7 / 5 dp insets and positions as the live desktop. */
final class DeskHomeGrid extends HorizontalScrollView {
    private final FrameLayout board;
    private final DeskArt art;
    private final float d;
    private final Consumer<Item> opened,options;
    private int rows,cols,scrollStart;
    private boolean compact;
    private Item[] order=new Item[0];
    private View selected;
    private float cellW,cellH;
    private int dp(float value){return Math.round(d*value);}

    DeskHomeGrid(Context context,DeskArt art,Consumer<Item> opened,Consumer<Item> options){
        super(context);this.art=art;this.opened=opened;this.options=options;
        d=getResources().getDisplayMetrics().density;
        setHorizontalScrollBarEnabled(false);setOverScrollMode(OVER_SCROLL_NEVER);
        board=new FrameLayout(context);addView(board,new LayoutParams(-2,-1));
        setFocusable(false);
    }
    void arrange(DeskHomeModel model,int w,int h,boolean compact){
        this.compact=compact;
        cellW=compact?75:94;cellH=compact?76:92;
        rows=Math.max(1,(int)(Math.round(h/d)/cellH));
        cols=Math.max(1,(int)(Math.round(w/d)/cellW));
        order=model.layout(rows,cols);
        board.setMinimumWidth(dp(((order.length+rows-1)/rows)*cellW));
        selected=null;board.removeAllViews();
        for(int i=0;i<order.length;i++){
            Item item=order[i];if(item==null)continue;
            View cell=icon(item);
            LayoutParams lp=new LayoutParams(dp(cellW-4),dp(cellH-3));
            lp.leftMargin=dp((i/rows)*cellW);lp.topMargin=dp((i%rows)*cellH);
            board.addView(cell,lp);
        }
    }
    int slot(float x,float y){
        int ix=(int) Math.floor((x-getLeft()+getScrollX())/d/cellW);
        int iy=(int) Math.floor((y-getTop())/d/cellH);
        int n=ix*rows+iy;
        return ix<0||iy<0||iy>=rows||n>=order.length?-1:n;
    }
    Item at(int slot){return slot<0||slot>=order.length?null:order[slot];}
    Item[] order(){return order;}
    boolean canPan(){return getWidth()<board.getWidth();}
    void panFromHere(){scrollStart=getScrollX();}
    void panBy(float dx){scrollTo(scrollStart-(int)dx,0);}
    void select(Item item){
        if(selected!=null)selected.setSelected(false);
        selected=item==null?null:board.findViewWithTag(item);
        if(selected!=null)selected.setSelected(true);
    }
    View icon(Item item){
        FrameLayout cell=new FrameLayout(getContext());
        cell.setContentDescription(item.title);cell.setTag(item);cell.setFocusable(true);
        cell.setOnClickListener(v->opened.accept(item));
        cell.setOnLongClickListener(v->{options.accept(item);return true;});
        StateListDrawable states=new StateListDrawable();
        for(int attr:new int[]{android.R.attr.state_selected,android.R.attr.state_pressed,
                android.R.attr.state_focused,android.R.attr.state_hovered}){
            GradientDrawable bg=new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,new int[]{0x68c2e8ff,0x44b7e1fa});
            bg.setCornerRadius(dp(4));bg.setStroke(dp(1),0xbaebfbff);
            states.addState(new int[]{attr},bg);
        }
        cell.setBackground(states);
        // Leave room for two complete label lines. Web flexbox shrinks
        // the nominal image box when the caption wraps.
        int size=compact?35:43;
        ImageView image=new ImageView(getContext());
        image.setScaleType(ImageView.ScaleType.FIT_XY);
        image.setImageBitmap(art.icon(item.icon));
        image.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        LayoutParams picture=new LayoutParams(dp(size),dp(size),Gravity.CENTER_HORIZONTAL);
        picture.topMargin=dp(5);
        cell.addView(image,picture);
        if(item.link){
            View shortcut=new Arrow(getContext());
            LayoutParams mark=new LayoutParams(dp(14),dp(14),Gravity.CENTER_HORIZONTAL);
            mark.topMargin=dp(size-8);mark.leftMargin=-dp((size-13)*.5f);cell.addView(shortcut,mark);
        }
        TextView label=new TextView(getContext());
        label.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        label.setTextColor(Color.WHITE);label.setIncludeFontPadding(false);label.setMaxLines(2);
        label.setTextSize(TypedValue.COMPLEX_UNIT_PX,dp(compact?12:13));label.setText(item.title);
        label.setShadowLayer(dp(2.4f),0,dp(1.1f),0xff001121);
        label.setGravity(Gravity.CENTER_HORIZONTAL);label.setEllipsize(TextUtils.TruncateAt.END);
        label.setBreakStrategy(android.text.Layout.BREAK_STRATEGY_SIMPLE);
        label.setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_NONE);
        LayoutParams text=new LayoutParams(-1,-2);text.topMargin=dp(8+size);
        text.leftMargin=text.rightMargin=dp(3);cell.addView(label,text);
        return cell;
    }
    private static final class Arrow extends View{
        private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        Arrow(Context context){super(context);setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);}
        @Override protected void onDraw(Canvas c){
            c.scale(getWidth()/14f,getHeight()/14f);
            p.setStyle(Paint.Style.FILL);p.setColor(0xfff9fcff);c.drawRect(.5f,.5f,13.5f,13.5f,p);
            p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(.9f);p.setColor(0xff86aad3);c.drawRect(.5f,.5f,13.5f,13.5f,p);
            p.setStrokeWidth(1.7f);p.setColor(0xff1f4a94);
            c.drawLine(3.1f,11,10.4f,3.6f,p);c.drawLine(5,3.6f,11,3.6f,p);c.drawLine(10.4f,3,10.4f,9,p);
        }
    }
}
