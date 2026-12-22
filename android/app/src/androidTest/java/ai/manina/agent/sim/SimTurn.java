package ai.manina.agent.sim;

import android.app.Activity;
import android.content.pm.ActivityInfo;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * An app that turns the screen in the middle of a run: "Turn" turns it to landscape (with a quick turn back and forth
 * first, as a phone does when it is picked up), "Next" turns it back to portrait, then "Finished" shows. Each turn
 * must reach the capture as a new frame of the new size, never a run of stale frames.
 */
public class SimTurn extends Activity {
    private final Handler main = new Handler(Looper.getMainLooper());
    private int stage = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(Color.rgb(20, 40, 70));
        TextView title = new TextView(this);
        title.setText("Turn Test");
        title.setTextSize(36f);
        title.setTextColor(Color.WHITE);
        root.addView(title);
        Button button = new Button(this);
        button.setText("Turn");
        button.setTextSize(30f);
        button.setAllCaps(false);
        button.setOnClickListener(v -> {
            if (stage == 0) {
                stage = 1;
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
                main.postDelayed(() -> setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT), 120);
                main.postDelayed(() -> setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE), 260);
                button.setText("Next");
            } else if (stage == 1) {
                stage = 2;
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
                button.setText("Finished");
                title.setText("Finished");
            }
        });
        root.addView(button);
        setContentView(root);
    }
}
