package com.winlator.cmod;

import android.app.Activity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

/** Detached, isolated guest view tree. Never request a real DecorView or tablet task. */
public class GuestActivity extends Activity {
    private FrameLayout container;

    final FrameLayout content() {
        if (container == null) {
            container = new FrameLayout(this);
            container.setId(android.R.id.content);
        }
        return container;
    }

    final void createOffscreen() { onCreate(null); }

    @Override public void setContentView(int id) {
        FrameLayout parent = content();
        parent.removeAllViews();
        LayoutInflater.from(this).inflate(id, parent, true);
        onContentChanged();
    }

    @Override public void setContentView(View v) {
        setContentView(v, new FrameLayout.LayoutParams(-1, -1));
    }

    @Override public void setContentView(View v, ViewGroup.LayoutParams params) {
        content().removeAllViews();
        addContentView(v, params);
    }

    @Override public void addContentView(View v, ViewGroup.LayoutParams params) {
        content().addView(v, params);
        onContentChanged();
    }

    @Override public <T extends View> T findViewById(int id) {
        return content().findViewById(id);
    }
}
