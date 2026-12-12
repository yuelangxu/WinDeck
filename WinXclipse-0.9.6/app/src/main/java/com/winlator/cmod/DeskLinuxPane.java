package com.winlator.cmod;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.*;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

/**
 * Optional native view for the client area of one WinDeck window. The host supplies
 * a bounded background executor and, optionally, a save-as callback on the UI thread.
 * No WebView, URI handlers, auto-execution or storage permissions.
 */
final class DeskLinuxPane extends ScrollView {
    interface Export { void saveAs(String suggestedName,String mime,byte[] data); }

    private final Executor worker;
    private final Export export;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final EditText input;
    private final Button qr,preview,cancel,save,toggle;
    private final TextView status,body;
    private final ImageView picture;
    private DeskLinuxApps.Job running;
    private DeskLinuxApps.Result ready;
    private CharSequence styled;
    private boolean expanded,source;
    private String original = "";
    boolean hasEdits() {return !input.getText().toString().equals(original);}

    DeskLinuxPane(Context context,Executor worker,Export export) {
        super(context);
        this.worker=worker;
        this.export=export;
        setFillViewport(true);
        setBackgroundColor(0xfff5f7fb);
        LinearLayout column=new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        int p=dp(16);
        column.setPadding(p,p,p,p);
        addView(column,new ScrollView.LayoutParams(-1,-2));
        TextView title=label("Linux tools",21);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        column.addView(title);
        TextView help=label("Enter text for a QR code or preview a Markdown document.",14);
        help.setPadding(0,dp(6),0,dp(12));
        column.addView(help);
        input=new EditText(context);
        input.setHint("Type or paste text");
        input.setHintTextColor(0xff536580);
        input.setContentDescription("Document text");
        input.setTextSize(16);
        input.setGravity(Gravity.TOP | Gravity.START);
        input.setMinLines(3); input.setMaxLines(6);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setTextColor(0xff10243f);
        input.setSaveEnabled(false);
        input.setBackground(box(0xffffffff,0xffbac9da));
        input.setPadding(dp(12),dp(10),dp(12),dp(10));
        column.addView(input,new LinearLayout.LayoutParams(-1,-2));
        LinearLayout examples=row(column);
        button(examples,"QR sample",false).setOnClickListener(v->sample("WinDeck Linux"));
        button(examples,"Markdown sample",false).setOnClickListener(v->sample("# WinDeck\n\n**Linux** on ARM64.\n"));
        LinearLayout actions=row(column);
        qr=button(actions,"Generate QR",true);
        preview=button(actions,"Preview",false);
        cancel=button(actions,"Cancel",false);
        cancel.setVisibility(GONE);
        status=label("",14); status.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setPadding(0,dp(10),0,dp(8));
        column.addView(status);
        picture=new ImageView(context);
        picture.setContentDescription("QR code. Tap to change size.");
        picture.setBackgroundColor(0xffffffff);
        picture.setScaleType(ImageView.ScaleType.FIT_CENTER);
        column.addView(picture,new LinearLayout.LayoutParams(-1,dp(224)));
        body=label("",16);
        body.setTextIsSelectable(true); body.setSaveEnabled(false);
        body.setPadding(p,p,p,p);
        body.setBackground(box(0xffffffff,0xffdae2ed));
        column.addView(body,new LinearLayout.LayoutParams(-1,-2));
        LinearLayout more=row(column);
        toggle=button(more,"Show source",false);
        save=button(more,"Save PNG",false);
        qr.setOnClickListener(v->start(true));
        preview.setOnClickListener(v->start(false));
        cancel.setOnClickListener(v->cancel());
        toggle.setOnClickListener(v->{source=!source;showText();});
        picture.setOnClickListener(v->{
            expanded=!expanded;
            picture.getLayoutParams().height=expanded ? Math.max(dp(224),picture.getWidth()) : dp(224);
            picture.requestLayout();
        });
        save.setOnClickListener(v->{
            if (export==null || ready==null) return;
            boolean image="image/png".equals(ready.mime);
            export.saveAs(image?"QR.png":"Markdown-source.txt",ready.mime,ready.data.clone());
        });
        input.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s,int start,int count,int after) {}
            public void onTextChanged(CharSequence s,int start,int before,int count) {}
            public void afterTextChanged(Editable text) { reset(); }
        });
        reset();
    }

    void setDocument(String text) {
        if (text==null || text.length()>DeskLinuxMarkdown.MAX_BYTES)
            throw new IllegalArgumentException("Choose a smaller document.");
        original = text;
        input.setText(text);
        input.setSelection(input.length());
    }
    private void sample(String text) {
        if (!hasEdits()) { setDocument(text); return; }
        new android.app.AlertDialog.Builder(getContext()).setTitle("Replace your text?")
                .setMessage("This replaces the text in Linux Tools. Your original file will stay unchanged.")
                .setNegativeButton("Cancel",null)
                .setPositiveButton("Use sample",(d,w)->setDocument(text)).show();
    }
    void cancel() {
        reset();
        status.setText("Cancelled.");
    }
    @Override protected void onDetachedFromWindow() {
        if (running!=null) reset();
        super.onDetachedFromWindow();
    }

    private void reset() {
        if (running!=null) running.cancel();
        running=null; ready=null; styled=null; source=false; expanded=false;
        picture.setImageDrawable(null); picture.setVisibility(GONE);
        picture.getLayoutParams().height=dp(224);
        body.setText(""); body.setVisibility(GONE);
        toggle.setVisibility(GONE); save.setVisibility(GONE);
        busy(false);
        status.setText("QR up to 768 bytes  \u00b7  Markdown up to 16 KiB");
    }
    private void busy(boolean value) {
        qr.setVisibility(value?GONE:VISIBLE);
        preview.setVisibility(value?GONE:VISIBLE);
        cancel.setVisibility(value?VISIBLE:GONE);
    }
    private void start(boolean image) {
        reset();
        if (input.length()>(image?768:DeskLinuxMarkdown.MAX_BYTES)) {
            status.setText(image?"Enter up to 768 UTF-8 bytes.":"Enter up to 16 KiB of UTF-8 text.");
            return;
        }
        String text=input.getText().toString();
        DeskLinuxApps.Job job=image?DeskLinuxApps.qr(text):DeskLinuxMarkdown.convert(text);
        running=job; busy(true);
        status.setText(image?"Generating QR code\u2026":"Converting Markdown\u2026");
        input.clearFocus();
        getContext().getSystemService(android.view.inputmethod.InputMethodManager.class)
                .hideSoftInputFromWindow(getWindowToken(),0);
        Context app=getContext().getApplicationContext();
        try {
            worker.execute(()->{
                DeskLinuxApps.Result result=job.run(app);
                android.util.Log.i("DeskLinux",result.diagnostic());
                Bitmap bitmap=null;
                CharSequence rich=null;
                if (result.ok() && image)
                    bitmap=BitmapFactory.decodeByteArray(result.data,0,result.data.length);
                else if (result.ok()) {
                    String raw=new String(result.data,StandardCharsets.UTF_8);
                    try {
                        rich=Html.fromHtml(DeskLinuxMarkdown.forNativePreview(raw),Html.FROM_HTML_MODE_COMPACT);
                    } catch (IOException | RuntimeException ignored) { /* Offer inert source only. */ }
                }
                Bitmap finalBitmap=bitmap;
                CharSequence finalRich=rich;
                main.post(()->{
                    if (running!=job) return;
                    running=null; busy(false);
                    if (!result.ok()) {
                        status.setText(result.code==DeskLinuxApps.Code.INPUT ?
                                (image?"Enter 1 to 768 UTF-8 bytes.":"Enter 1 byte to 16 KiB of UTF-8 text.") :
                                "Could not run Linux tool ("+result.code+").");
                        return;
                    }
                    if (image && finalBitmap==null) { status.setText("Cannot display QR code."); return; }
                    ready=result;
                    if (image) {
                        picture.setImageBitmap(finalBitmap); picture.setVisibility(VISIBLE);
                        status.setText("QR code ready. Tap the image to change size.");
                    } else {
                        styled=finalRich; source=styled==null;
                        toggle.setVisibility(styled==null?GONE:VISIBLE);
                        showText();
                    }
                    if (export!=null) {
                        save.setText(image?"Save PNG to Downloads":"Save source to Downloads");
                        save.setVisibility(VISIBLE);
                        post(()->{if (ready==result) smoothScrollTo(0, Math.max(0,status.getTop()-dp(8)));});
                    }
                });
            });
        } catch (RejectedExecutionException e) {
            reset(); status.setText("Linux tools are busy. Try again.");
        }
    }
    private void showText() {
        if (ready==null) return;
        body.setTypeface(source?Typeface.MONOSPACE:Typeface.DEFAULT);
        body.setText(source?new String(ready.data,StandardCharsets.UTF_8):styled);
        body.setVisibility(VISIBLE);
        toggle.setText(source?"Show preview":"Show source");
        status.setText(source?"HTML source shown as text.":"Local preview. Links and images are disabled.");
    }
    private LinearLayout row(LinearLayout column) {
        LinearLayout row=new LinearLayout(getContext());
        row.setPadding(0,dp(10),0,0);
        column.addView(row,new LinearLayout.LayoutParams(-1,-2));
        return row;
    }
    private Button button(LinearLayout parent,String name,boolean primary) {
        Button b=new Button(getContext());
        b.setAllCaps(false); b.setTextSize(15); b.setText(name);
        b.setMinHeight(dp(48)); b.setPadding(dp(4),dp(6),dp(4),dp(6));
        b.setTextColor(primary?0xffffffff:0xff163460);
        b.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x30379aff),
                box(primary?0xff1555b6:0xffffffff,primary?0xff1555b6:0xffbac9da),null));
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(0,-2,1);
        if (parent.getChildCount()!=0) params.setMarginStart(dp(6));
        parent.addView(b,params);
        return b;
    }
    private TextView label(String text,int size) {
        TextView t=new TextView(getContext());
        t.setTextSize(size); t.setTextColor(0xff203550); t.setText(text);
        return t;
    }
    private GradientDrawable box(int color,int border) {
        GradientDrawable d=new GradientDrawable();
        d.setColor(color); d.setStroke(dp(1),border); d.setCornerRadius(dp(9)); return d;
    }
    private int dp(int n) { return Math.round(n*getResources().getDisplayMetrics().density); }
}
