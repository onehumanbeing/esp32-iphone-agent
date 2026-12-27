package ai.manina.agent.sim;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.TextView;

/**
 * A stand-in for a game: landscape only, and a background that never holds still (every frame moves), with one
 * button. The run opens it from the launcher (the screen turns) and taps Start; "Started" shows once it was tapped.
 */
public class SimGame extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        FrameLayout root = new FrameLayout(this);
        root.addView(new Moving(this));
        TextView title = new TextView(this);
        title.setText("Sky Race");
        title.setTextSize(40f);
        title.setTextColor(Color.WHITE);
        FrameLayout.LayoutParams top = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        top.topMargin = 60;
        root.addView(title, top);
        Button start = new Button(this);
        start.setText("Start");
        start.setTextSize(32f);
        start.setAllCaps(false);
        start.setOnClickListener(v -> { start.setText("Started"); title.setText("Started"); });
        root.addView(start, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.END));
        setContentView(root);
    }

    /**
     * "on": one launcher entry of this APK is its only one (the "keep" extra's class, the game by default), so a launch
     * by package opens it; "off": all of them back. Runs in this APK's own process, which may change its own components.
     */
    public static class Only extends android.content.BroadcastReceiver {
        @Override
        public void onReceive(Context context, android.content.Intent intent) {
            boolean on = intent.getBooleanExtra("on", false);
            String keep = intent.getStringExtra("keep");
            if (keep == null) keep = SimGame.class.getName();
            for (Class<?> c : new Class<?>[] {SimCalculator.class, SimGame.class, SimTurn.class, SimSearch.class}) {
                boolean off = on && !c.getName().equals(keep);
                context.getPackageManager().setComponentEnabledSetting(new android.content.ComponentName(context, c),
                    off ? android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED : android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                    android.content.pm.PackageManager.DONT_KILL_APP);
            }
            setResultCode(1);
        }
    }

    /** Bands that move on every frame, as a game's backdrop does. */
    static class Moving extends View {
        private final Paint paint = new Paint();
        private long frame = 0;

        Moving(Context context) { super(context); }

        @Override
        protected void onDraw(Canvas canvas) {
            frame++;
            int w = getWidth(), h = getHeight();
            for (int i = 0; i < 12; i++) {
                paint.setColor(Color.HSVToColor(new float[] {(frame * 7 + i * 30) % 360, 0.6f, 0.5f + 0.4f * ((i + frame) % 2)}));
                float x = ((frame * 23 + i * w / 12f) % (w + 200)) - 200;
                canvas.drawRect(x, 0, x + w / 12f + 40, h, paint);
            }
            postInvalidateOnAnimation();
        }
    }
}
