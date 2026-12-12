package com.winlator;

import androidx.annotation.Keep;

import com.winlator.cmod.XServerDisplayActivity;

/**
 * libwinlator exports Java_com_winlator_XrActivity_* and retains the receiver of
 * init() as the Android Activity. Inherit these declarations so the receiver is
 * the real, manifest-registered com.winlator.cmod.XrActivity, never a proxy.
 */
@Keep
public abstract class XrActivity extends XServerDisplayActivity {
    public final native void init();
    public final native void bindFramebuffer();
    public final native int getWidth();
    public final native int getHeight();
    public final native boolean beginFrame(boolean immersive, boolean sbs);
    public final native void endFrame();
    public final native float[] getAxes();
    public final native boolean[] getButtons();
}
