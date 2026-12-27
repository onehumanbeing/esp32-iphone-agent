package ai.manina.agent.sim;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/** A search field to type into (a typing step's target), with the text it got shown under it. */
public class SimSearch extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        root.setPadding(48, 200, 48, 48);
        root.setBackgroundColor(Color.WHITE);
        TextView title = new TextView(this);
        title.setText("Search Test");
        title.setTextSize(32f);
        title.setTextColor(Color.BLACK);
        root.addView(title);
        EditText field = new EditText(this);
        field.setHint("Search");
        field.setTextSize(26f);
        field.setSingleLine(true);
        root.addView(field, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        TextView result = new TextView(this);
        result.setTextSize(22f);
        result.setTextColor(Color.DKGRAY);
        root.addView(result);
        field.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) { result.setText(s.length() == 0 ? "" : "Results for " + s); }
        });
        setContentView(root);
    }
}
