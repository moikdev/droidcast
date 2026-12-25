package dev.tinycast.android;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Another app's task: a first screen that can open a second one on top of itself. */
public class AppFixtureActivity extends Activity {
    private static int created;
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        boolean second = getIntent().getBooleanExtra("second", false);
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(80, 160, 80, 80);
        TextView text = new TextView(this);
        text.setText((second ? "Fixture second screen " : "Fixture first screen ") + ++created);
        column.addView(text);
        Button next = new Button(this);
        next.setText("Open second screen");
        next.setAllCaps(false);
        next.setOnClickListener(view -> startActivity(new Intent(this, getClass()).putExtra("second", true)));
        column.addView(next);
        setContentView(column);
    }

    /** Declares that it cannot be resized. */
    public static class Fixed extends AppFixtureActivity {}
}
