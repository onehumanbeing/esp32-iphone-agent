// A plain calculator for the calculator test (the Google Play emulator images ship none): digits, + - × ÷, = and C,
// whole numbers, left to right, with the running result under the expression. A separate launcher app the run opens and taps on screen like any other. Java, not
// Kotlin: it runs in the test APK's own process, which doesn't carry the Kotlin runtime (the app under test does).
package ai.manina.agent.sim;

import android.app.Activity;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.Button;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class SimCalculator extends Activity {
    private static final String[] KEYS = {"7", "8", "9", "÷", "4", "5", "6", "×", "1", "2", "3", "-", "C", "0", "=", "+"};
    private TextView display;
    /** The running result under the expression, grey, as phone calculators show it. */
    private TextView preview;
    private String text = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(32, 160, 32, 32);
        display = new TextView(this);
        display.setTextSize(48f);
        display.setGravity(Gravity.END);
        display.setTypeface(Typeface.MONOSPACE);
        display.setText("0");
        display.setPadding(16, 64, 16, 64);
        root.addView(display);
        preview = new TextView(this);
        preview.setTextSize(32f);
        preview.setGravity(Gravity.END);
        preview.setTextColor(0xFF777777);
        preview.setPadding(16, 0, 16, 48);
        root.addView(preview);
        GridLayout grid = new GridLayout(this);
        grid.setColumnCount(4);
        for (String k : KEYS) {
            Button b = new Button(this);
            b.setText(k);
            b.setTextSize(36f);
            b.setOnClickListener(v -> press(k));
            GridLayout.LayoutParams lp = new GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED, 1f), GridLayout.spec(GridLayout.UNDEFINED, 1f));
            lp.width = 0;
            lp.height = 300;
            grid.addView(b, lp);
        }
        root.addView(grid, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        setContentView(root);
    }

    private void press(String k) {
        if (k.equals("C")) text = "";
        else if (k.equals("=")) text = evaluate(text);
        else text = text + k;
        display.setText(text.isEmpty() ? "0" : text);
        String r = evaluate(text);
        preview.setText(k.equals("=") || r.equals("Error") || r.equals(text) ? "" : r);
    }

    /** "12+34" -> "46"; left to right, whole numbers; "Error" for what it can't read. */
    static String evaluate(String expr) {
        List<String> parts = new ArrayList<>();
        Matcher m = Pattern.compile("\\d+|[+\\-×÷]").matcher(expr);
        StringBuilder seen = new StringBuilder();
        while (m.find()) { parts.add(m.group()); seen.append(m.group()); }
        if (parts.isEmpty() || !seen.toString().equals(expr)) return "Error";
        if (!Character.isDigit(parts.get(0).charAt(0))) parts.add(0, "0"); // "+12+34" is 0+12+34
        try {
            long acc = Long.parseLong(parts.get(0));
            for (int i = 1; i + 1 < parts.size(); i += 2) {
                long b = Long.parseLong(parts.get(i + 1));
                switch (parts.get(i)) {
                    case "+": acc += b; break;
                    case "-": acc -= b; break;
                    case "×": acc *= b; break;
                    default: if (b == 0) return "Error"; acc /= b;
                }
            }
            return Long.toString(acc);
        } catch (NumberFormatException e) {
            return "Error";
        }
    }
}
