package nl.fiechtor.agent;

import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

// The list of / commands above the message box.
final class SlashUi {
    private static final int MAX_HEIGHT_DP = 220;

    private SlashUi() {}

    // Returns what to run when the session's commands may have changed.
    static Runnable attach(MainActivity app, LinearLayout parent, int index, EditText composer,
            Supplier<List<Slash.Command>> commands) {
        final LinearLayout list = app.column();
        final ScrollView scroll = new ScrollView(app) {
            @Override protected void onMeasure(int width, int height) {
                super.onMeasure(width, MeasureSpec.makeMeasureSpec(app.dp(MAX_HEIGHT_DP), MeasureSpec.AT_MOST));
            }
        };
        scroll.setBackground(app.shape(app.PANEL, app.LINE, 12));
        scroll.addView(list);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.bottomMargin = app.dp(6);
        parent.addView(scroll, index, params);
        scroll.setVisibility(View.GONE);
        final ArrayList<String> shown = new ArrayList<>();
        Runnable show = () -> {
            List<Slash.Command> found = Slash.matches(composer.getText().toString(), commands.get());
            ArrayList<String> names = new ArrayList<>();
            for (Slash.Command command : found) names.add(command.name);
            // Session updates arrive while a row is being tapped; rows stay unless the list changes.
            if (names.equals(shown)) return;
            shown.clear();
            shown.addAll(names);
            list.removeAllViews();
            for (Slash.Command command : found) {
                LinearLayout row = app.column();
                app.pad(row, 14, 9);
                row.addView(app.text("/" + command.name, 14, app.WHITE, true));
                TextView about = app.text(command.description, 12, app.MUTED, false);
                about.setMaxLines(2);
                row.addView(about);
                row.setClickable(true);
                row.setOnClickListener(v -> {
                    composer.setText("/" + command.name + " ");
                    composer.setSelection(composer.getText().length());
                });
                list.addView(row);
            }
            scroll.setVisibility(found.isEmpty() ? View.GONE : View.VISIBLE);
        };
        composer.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {}
            public void afterTextChanged(Editable s) { show.run(); }
        });
        show.run();
        return show;
    }
}
