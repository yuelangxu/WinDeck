package com.winlator.cmod;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.InputStream;
import java.util.Scanner;

/**
 * Review and launch a supported Debian executable in a desktop client.
 * The browser, shell bridge and links may only request the read-only preview.
 * No public action triggers Run. A native click rechecks the file version and
 * digests, then starts a single-use job from the new verified snapshot.
 */
final class DeskDebPane extends ScrollView {
    private final TextView details, status, output, license;
    private final Button run, close;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Context app;
    private DeskStorage storage;
    private String path,version;
    private volatile int revision;
    private volatile DeskDebRun.Job live;
    private boolean running, disposed;

    DeskDebPane(Context owner, Runnable dismiss) {
        super(owner);
        app=owner.getApplicationContext();
        setFillViewport(true);
        setBackgroundColor(0xfff8fafc);
        LinearLayout column=new LinearLayout(owner);
        column.setOrientation(LinearLayout.VERTICAL);
        int pad=dp(16);
        column.setPadding(pad,pad,pad,pad);
        addView(column,new ScrollView.LayoutParams(-1,-2));
        TextView title=text(column,19,0xff003399,"GNU Hello");
        title.setTypeface(Typeface.DEFAULT, Typeface.NORMAL);
        details=text(column,13,0xff465f78,"Debian  •  2.10-3  •  Linux ARM64");
        details.setPadding(0,dp(3),0,dp(11));
        status=text(column,14,0xff192838,"");
        status.setMinLines(2);
        LinearLayout buttons=new LinearLayout(owner);
        buttons.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        column.addView(buttons,new LinearLayout.LayoutParams(-1,-2));
        run=button(buttons,"Run");
        close=button(buttons,"Cancel");
        run.setEnabled(false);
        run.setFilterTouchesWhenObscured(true);
        run.setOnClickListener(v -> {
            if(isShown() && getAlpha()==1f && hasWindowFocus() && !running) begin(true);
        });
        close.setOnClickListener(v -> dismiss.run());
        output=text(column,15,0xfff3f8fc,"");
        output.setTypeface(Typeface.MONOSPACE);
        output.setMinLines(2);
        output.setPadding(dp(11),dp(9),dp(11),dp(9));
        output.setBackgroundColor(0xff142131);
        output.setVisibility(GONE);
        TextView link=text(column,13,0xff005eaa,"Package details and musl license");
        link.setPadding(0,dp(12),0,dp(9));
        license=text(column,12,0xff324b5b,"");
        license.setVisibility(GONE);
        link.setOnClickListener(v -> {
            boolean show=license.getVisibility()!=VISIBLE;
            license.setVisibility(show?VISIBLE:GONE);
            link.setText(show?"Hide package details":"Package details and musl license");
        });
    }
    private int dp(int value){return Math.round(value*getResources().getDisplayMetrics().density);}
    private TextView text(LinearLayout parent,int size,int color,String value){
        TextView label=new TextView(parent.getContext());
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP,size);
        label.setTextColor(color);
        label.setText(value);
        parent.addView(label,new LinearLayout.LayoutParams(-1,-2));
        return label;
    }
    private Button button(LinearLayout parent,String value){
        Button button=new Button(parent.getContext(),null,android.R.attr.buttonStyleSmall);
        button.setText(value);
        button.setAllCaps(false);
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP,14);
        button.setSingleLine(true);
        button.setTextColor(0xff182635);
        button.setPadding(dp(11),0,dp(11),0);
        GradientDrawable frame=new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xffffffff,0xffe2e9f1});
        frame.setStroke(dp(1),0xff7897b2);
        frame.setCornerRadius(dp(3));
        button.setBackground(frame);
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-2,dp(35));
        p.setMargins(dp(7),dp(10),0,dp(10));
        parent.addView(button,p);
        return button;
    }
    void select(DeskStorage selected,String source,String stamp){
        if(disposed||running)return;
        storage=selected;
        path=source;version=stamp;
        scrollTo(0,0);
        license.setVisibility(GONE);
        output.setVisibility(GONE);
        close.setText("Cancel");
        run.setText("Run");
        begin(false);
    }
    private String notice(){
        try(InputStream in=app.getAssets().open("wdhello-musl.txt");
                Scanner scanner=new Scanner(in,"UTF-8").useDelimiter("\\A")){
            return scanner.hasNext()?scanner.next():"";
        }catch(Exception unavailable){return "The license file could not be read.";}
    }
    private void enable(boolean enabled){run.setEnabled(enabled);run.setAlpha(enabled?1f:.52f);}
    private void begin(boolean launch){
        int request=++revision;
        final DeskStorage disk=storage;
        final String source=path, stamp=version;
        running=launch;
        enable(false);
        status.setText(launch?"Running GNU Hello…":"Verifying the Debian package…");
        output.setVisibility(GONE);
        if(!launch)license.setText("");
        DeskWorkers.LINUX.execute(()->{
            if(request!=revision)return;
            try {
                DeskDebRun.Job job=disk.debSnapshot(source,stamp);
                if(!launch){
                    job.cancel();
                    String full="Original Linux executable   /usr/bin/hello\n52,308-byte Debian package\nSHA-256   "
                            + DeskDebRun.packageDigest() + "\n\n" + notice();
                    ui.post(()->{
                        if(request!=revision)return;
                        license.setText(full);
                        status.setText("This exact package has been verified. Run once with WinDeck’s permissions? Nothing will be installed.");
                        enable(true);
                    });
                    return;
                }
                live=job;
                if(request!=revision){job.cancel();return;}
                DeskDebRun.Result result=job.run(app);
                android.util.Log.i("DeskDebRun",result.diagnostic());
                ui.post(()->{
                    if(request!=revision)return;
                    running=false;
                    run.setText("Run again");close.setText("Close");
                    enable(true);
                    if(result.ok()){
                        output.setText(result.output);
                        output.setVisibility(VISIBLE);
                        status.setText("Process exited with code 0 in "+result.elapsedMs+" ms. The original package is unchanged.");
                    } else {
                        status.setText("GNU Hello stopped ("+result.code+"). Exit code "+result.exitCode+".");
                    }
                });
            }catch(Exception invalid){
                ui.post(()->{
                    if(request!=revision)return;
                    running=false;enable(false);close.setText("Close");
                    status.setText("This version could not be verified. Open the package again in File Manager.");
                });
            }finally{live=null;}
        });
    }
    void dispose(){
        disposed=true;
        revision++;
        DeskDebRun.Job job=live;
        if(job!=null)job.cancel();
        storage=null;
    }
}

