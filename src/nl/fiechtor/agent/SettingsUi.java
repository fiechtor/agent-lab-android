package nl.fiechtor.agent;

import android.app.AlertDialog;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import java.util.*;

// The Settings shell: a stack of screens, the header with back and save, the drafts of
// unsaved changes, the main page with search and the rows the screens are built from.
// A screen is named by a key such as "category:routing" or "profile:<id>/tools" and draws
// itself from the store and its draft, so any refresh is a redraw.
final class SettingsUi {
    static final String MAIN = "";
    interface Drawer { void draw(LinearLayout form); }
    static final class Screen {
        String key;
        // Null for a screen named by its key, whose title follows the record's name.
        final String title;
        final Drawer drawer;
        // Runs when the screen is left, to cancel work that only it can receive.
        Runnable leave;
        int scrollY;
        Screen(String key, String title, Drawer drawer) { this.key = key; this.title = title; this.drawer = drawer; }
    }

    private final MainActivity app;
    private final ArrayList<Screen> stack = new ArrayList<>();
    private final HashMap<String,SettingsDraft> drafts = new HashMap<>();
    private final HashMap<String,View> fields = new HashMap<>();
    private ScrollView scroll;
    private TextView saveCount;
    private LinearLayout saveButton;
    private View screenView;
    private String query = "";

    SettingsUi(MainActivity app) { this.app = app; }

    // ---- navigation ----

    // Opens the main page. Drafts survive leaving Settings for a launch or a notification.
    void home() {
        query = "";
        stack.clear();
        stack.add(new Screen(MAIN, "Settings", this::drawMain));
        draw();
    }
    // Profiles opened from the chat header.
    void profilesFromChat() {
        stack.clear();
        stack.add(screenFor("category:" + SettingsSearch.PROFILES));
        draw();
    }
    // Opens a search result or another screen together with the screens above it.
    void openPath(String target) {
        ensureMain();
        for (String key : app.screens.path(target)) push(screenFor(key));
        draw();
    }
    void open(String key) { ensureMain(); keepScroll(); push(screenFor(key)); draw(); }
    void open(Screen screen) { ensureMain(); keepScroll(); push(screen); draw(); }
    // Coming from outside Settings, what was open before is gone.
    private void ensureMain() {
        if (app.inSettings() && !stack.isEmpty()) return;
        stack.clear();
        stack.add(new Screen(MAIN, "Settings", this::drawMain));
    }
    // Takes a screen out from under the current one.
    void drop(String key) {
        for (int i = stack.size() - 2; i >= 0; i--) if (stack.get(i).key.equals(key)) stack.remove(i);
    }
    private void push(Screen screen) {
        for (int i = 0; i < stack.size(); i++) if (stack.get(i).key.equals(screen.key)) {
            while (stack.size() > i) stack.remove(stack.size() - 1);
            break;
        }
        stack.add(screen);
    }
    private Screen screenFor(String key) {
        return new Screen(key, null, form -> app.screens.draw(key, form));
    }
    String top() { return stack.isEmpty() ? MAIN : stack.get(stack.size() - 1).key; }
    // True while the given drawn view is still on screen; async work checks it.
    boolean showing(View screen) { return app.frame == screen && screenView == screen; }

    // Redraws the current screen from the store and the drafts.
    void refresh() {
        if (!app.inSettings() || stack.isEmpty()) return;
        keepScroll();
        draw();
    }
    private void keepScroll() {
        if (scroll != null && !stack.isEmpty() && app.frame == screenView) stack.get(stack.size() - 1).scrollY = scroll.getScrollY();
    }

    // Back caret, X and Android back all come here.
    void back() {
        if (app.extensionsUi.onBackPressed()) return;
        if (stack.size() <= 1) { leave(); return; }
        String scope = scope(top());
        String next = scope(stack.get(stack.size() - 2).key);
        if (scope != null && !scope.equals(next) && changes(scope) > 0) {
            askDiscard(() -> { drafts.remove(scope); pop(); });
            return;
        }
        if (scope != null && !scope.equals(next)) drafts.remove(scope);
        pop();
    }
    private void pop() {
        if (stack.size() <= 1) { leave(); return; }
        Screen gone = stack.remove(stack.size() - 1);
        if (gone.leave != null) gone.leave.run();
        draw();
    }
    // Whether the screen on show has this key, or a key under this prefix ending in ":".
    boolean at(String key) {
        if (!app.inSettings()) return false;
        if (key.endsWith("/:")) return top().startsWith(key.substring(0, key.length() - 1));
        return key.endsWith(":") ? top().startsWith(key) : top().equals(key);
    }
    // Closes that screen without asking, after its record was deleted or added. When the
    // owner has moved on, what is on show is only redrawn.
    void close(String key) { if (at(key)) pop(); else refresh(); }
    // The activity shows something else than Settings. Drafts stay; the screens do not.
    void left() {
        if (stack.isEmpty()) return;
        Screen top = stack.get(stack.size() - 1);
        stack.clear();
        if (top.leave != null) top.leave.run();
    }
    private void leave() {
        // Closing Settings asks about every draft, also one kept from before a notification.
        boolean unsaved = false;
        for (String scope : drafts.keySet()) unsaved |= changes(scope) > 0;
        Runnable out = () -> {
            drafts.clear();
            Screen gone = stack.isEmpty() ? null : stack.get(stack.size() - 1);
            stack.clear();
            if (gone != null && gone.leave != null) gone.leave.run();
            app.showChat();
        };
        if (unsaved) askDiscard(out);
        else out.run();
    }
    private void askDiscard(Runnable then) {
        app.hideKeyboardIfAny();
        app.sheet(new AlertDialog.Builder(app).setTitle("Discard changes?").setMessage("Unsaved changes are lost.")
            .setNegativeButton("Keep editing", null)
            .setPositiveButton("Discard", (d, w) -> then.run()));
    }

    // ---- drafts and saving ----

    // One category or one profile with its subpages shares a draft.
    static String scope(String key) {
        if (key.startsWith("profile:")) {
            int slash = key.indexOf('/');
            return slash < 0 ? key : key.substring(0, slash);
        }
        if (key.startsWith("category:")) {
            String c = key.substring(9);
            return c.equals(SettingsSearch.PROFILES) || c.equals(SettingsSearch.ABOUT) ? null : c;
        }
        if (key.startsWith("provider")) return SettingsSearch.PROVIDERS;
        if (key.startsWith("wake:")) return SettingsSearch.VOICE;
        if (key.startsWith("tools:") || key.startsWith("server:") || key.startsWith("extension:")) return SettingsSearch.TOOLS;
        return null;
    }
    // Screens that only list or ask have no save icon, even while their category has changes.
    static boolean saves(String key) {
        return !key.equals("providers:add") && !key.equals("tools:waiting") && !key.startsWith("tools:approve-")
            && !key.startsWith("tools:proposal:") && !key.startsWith("tools:test");
    }
    SettingsDraft draft(String scope) {
        SettingsDraft d = drafts.get(scope);
        if (d == null) drafts.put(scope, d = new SettingsDraft());
        return d;
    }
    SettingsDraft draft() { return draft(scope(top())); }
    private int changes(String scope) {
        SettingsDraft d = scope == null ? null : drafts.get(scope);
        if (d != null) d.prune();
        return d == null ? 0 : d.changes();
    }
    // Moves a new record's draft and screens to its saved id.
    void renamed(String oldKey, String newKey) {
        for (Screen s : stack) if (s.key.equals(oldKey) || s.key.startsWith(oldKey + "/")) {
            int i = stack.indexOf(s);
            Screen fresh = screenFor(newKey + s.key.substring(oldKey.length()));
            fresh.scrollY = s.scrollY;
            stack.set(i, fresh);
        }
        SettingsDraft d = drafts.remove(scope(oldKey));
        if (d != null && scope(newKey) != null) drafts.put(scope(newKey), d);
    }
    private void save() {
        if (app.deleting) { app.toast("Wait for the change to finish"); return; }
        SettingsDraft d = drafts.get(scope(top()));
        if (d == null) return;
        d.prune();
        app.hideKeyboardIfAny();
        ask(d, d.questions(), 0);
    }
    private void ask(SettingsDraft d, List<String> questions, int next) {
        if (next < questions.size()) {
            app.sheet(new AlertDialog.Builder(app).setTitle("Save?").setMessage(questions.get(next))
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Save", (dialog, w) -> ask(d, questions, next + 1)));
            return;
        }
        SettingsDraft.Result result = d.save();
        SettingsDraft.run(result.steps, () -> {
            if (app.isDestroyed() || !app.inSettings()) return;
            refresh();
            if (result.problem == null) { app.toast("Saved"); return; }
            String screen = result.part.saver.screen(result.part);
            if (screen != null && !screen.equals(top())) open(screen);
            View view = fields.get(result.problem.field);
            if (view instanceof EditText) {
                view.requestFocus();
                ((EditText) view).setError(result.problem.message);
            }
            app.alert("Not saved", result.problem.message);
        });
    }
    private void updateSave() {
        if (saveButton == null) return;
        int n = saves(top()) ? changes(scope(top())) : 0;
        saveButton.setVisibility(n > 0 ? View.VISIBLE : View.GONE);
        saveCount.setText(String.valueOf(n));
        saveButton.setContentDescription("Save " + SettingsSearch.count(n, "change"));
    }
    // Call after changing a draft field outside the widgets below.
    void changed() { updateSave(); }

    // ---- drawing ----

    private void draw() {
        Screen screen = stack.get(stack.size() - 1);
        LinearLayout root = app.settingsBase();
        screenView = app.frame;
        fields.clear();
        LinearLayout bar = app.row();
        app.pad(bar, 12, 10);
        boolean main = screen.key.equals(MAIN);
        bar.addView(icon(main ? Icons.CLOSE : Icons.BACK, main ? "Close" : "Back", this::back));
        TextView title = app.text(screen.title != null ? screen.title : app.screens.title(screen.key), 20, app.FG, true);
        title.setMaxLines(1);
        title.setEllipsize(TextUtils.TruncateAt.END);
        app.pad(title, 8, 0);
        app.expand(bar, title);
        saveButton = app.row();
        saveButton.setClickable(true);
        saveButton.setFocusable(true);
        app.pad(saveButton, 12, 8);
        saveButton.setBackground(app.shape(app.PRIMARY, 0, 8));
        ImageView disk = new ImageView(app);
        disk.setImageDrawable(new Icons(Icons.SAVE, app.INK, app.dp(22)));
        saveButton.addView(disk);
        saveCount = app.text("", 14, app.INK, true);
        app.marginLeft(saveButton, saveCount, 6);
        saveButton.setOnClickListener(v -> save());
        bar.addView(saveButton);
        root.addView(bar);
        scroll = new ScrollView(app);
        LinearLayout form = app.column();
        app.pad(form, 20, 8);
        scroll.addView(form);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        screen.drawer.draw(form);
        app.space(form, 20);
        updateSave();
        final int y = screen.scrollY;
        final ScrollView view = scroll;
        if (y > 0) view.post(() -> view.scrollTo(0, y));
    }

    View icon(int icon, String description, Runnable action) {
        ImageView v = new ImageView(app);
        v.setImageDrawable(new Icons(icon, app.FG, app.dp(24)));
        v.setContentDescription(description);
        v.setClickable(true);
        v.setFocusable(true);
        app.pad(v, 10, 10);
        if (action != null) v.setOnClickListener(x -> action.run());
        return v;
    }

    // ---- main page ----

    private void drawMain(LinearLayout form) {
        EditText search = input("Search settings", query, false);
        form.addView(search);
        app.space(form, 12);
        LinearLayout results = app.column();
        form.addView(results);
        Runnable render = () -> {
            results.removeAllViews();
            if (query.trim().isEmpty()) { categories(results); return; }
            List<SettingsSearch.Entry> found = SettingsSearch.search(SettingsSearch.index(app.store, app.facts()), query);
            if (found.isEmpty()) results.addView(app.text("Nothing found.", 14, app.MUTED, false));
            for (int i = 0; i < found.size() && i < 40; i++) {
                SettingsSearch.Entry e = found.get(i);
                link(results, e.title, e.value, () -> { app.hideKeyboardIfAny(); openPath(e.target); });
            }
        };
        watch(search, value -> { query = value; render.run(); });
        render.run();
    }
    private void categories(LinearLayout form) {
        SettingsSearch.Facts facts = app.facts();
        int waiting = SettingsSearch.waiting(app.store);
        if (waiting > 0) {
            TextView line = app.text(SettingsSearch.count(waiting, "item") + " waiting for approval", 14, app.AMBER, true);
            app.pad(line, 14, 11);
            line.setBackground(app.shape(app.AMBER_BG, app.LINE, 11));
            line.setClickable(true);
            line.setOnClickListener(v -> openPath("tools:waiting"));
            add(form, line);
        }
        for (String c : SettingsSearch.CATEGORIES)
            tile(link(form, SettingsSearch.title(c), SettingsSearch.status(c, app.store, facts), () -> open("category:" + c)), categoryIcon(c));
    }
    private static int categoryIcon(String category) {
        switch (category) {
            case SettingsSearch.PROFILES: return Icons.USER;
            case SettingsSearch.PROVIDERS: return Icons.SERVER;
            case SettingsSearch.VOICE: return Icons.MIC;
            case SettingsSearch.ROUTING: return Icons.ROUTE;
            case SettingsSearch.TOOLS: return Icons.WRENCH;
            case SettingsSearch.CHAT: return Icons.CHAT;
            case SettingsSearch.FILES: return Icons.FOLDER;
            default: return Icons.INFO;
        }
    }
    // Puts an icon tile in front of a row.
    void tile(LinearLayout row, int icon) {
        ImageView v = new ImageView(app);
        v.setImageDrawable(new Icons(icon, app.FG, app.dp(19)));
        v.setScaleType(ImageView.ScaleType.CENTER);
        v.setBackground(app.shape(app.SUB, app.LINE, 8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(app.dp(37), app.dp(37));
        lp.rightMargin = app.dp(12);
        row.addView(v, 0, lp);
    }

    // ---- widgets ----

    void add(LinearLayout form, View view) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = app.dp(8);
        form.addView(view, lp);
    }
    // A row with a title and a value; the caller may add views at its end.
    LinearLayout item(LinearLayout form, String title, String value, int valueColor, Runnable tap) {
        LinearLayout r = app.row();
        app.pad(r, 13, 12);
        r.setBackground(app.shape(app.PANEL, app.LINE, 11));
        LinearLayout col = app.column();
        col.addView(app.text(title, 15, app.FG, true));
        if (value != null && !value.isEmpty()) {
            TextView sub = app.text(value, 12, valueColor, false);
            sub.setMaxLines(2);
            sub.setEllipsize(TextUtils.TruncateAt.END);
            app.space(col, 2);
            col.addView(sub);
        }
        app.expand(r, col);
        if (tap != null) {
            r.setClickable(true);
            r.setFocusable(true);
            r.setOnClickListener(v -> tap.run());
        }
        add(form, r);
        return r;
    }
    // A row that opens another screen or a dialog.
    LinearLayout link(LinearLayout form, String title, String value, Runnable tap) {
        return link(form, title, value, app.MUTED, tap);
    }
    LinearLayout link(LinearLayout form, String title, String value, int valueColor, Runnable tap) {
        LinearLayout r = item(form, title, value, valueColor, tap);
        ImageView chevron = new ImageView(app);
        chevron.setImageDrawable(new Icons(Icons.CHEVRON, app.MUTED, app.dp(18)));
        r.addView(chevron);
        return r;
    }
    // One line, with the rest behind the info icon.
    void note(LinearLayout form, String line, String more) {
        LinearLayout r = app.row();
        TextView t = app.text(line, 13, app.MUTED, false);
        app.expand(r, t);
        if (more != null && !more.isEmpty()) r.addView(icon(Icons.INFO, "More about: " + line,
            () -> app.sheet(new AlertDialog.Builder(app).setTitle(line).setMessage(more).setPositiveButton("Close", null))));
        add(form, r);
    }
    // A warning or a missing permission stays visible in full.
    TextView warn(LinearLayout form, String line, int color) {
        TextView t = app.text(line, 13, color, false);
        t.setLineSpacing(app.dp(2), 1f);
        add(form, t);
        return t;
    }
    void section(LinearLayout form, String title) { form.addView(app.heading(title)); }
    void button(LinearLayout form, String label, Runnable action) { add(form, app.button(label, false, action)); }
    void danger(LinearLayout form, String label, Runnable action) {
        TextView b = app.button(label, false, action);
        b.setTextColor(app.RED);
        add(form, b);
    }

    interface Text { void changed(String value); }
    private static void watch(EditText e, Text listener) {
        e.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) {}
            public void afterTextChanged(Editable s) { listener.changed(s.toString()); }
        });
    }
    private EditText input(String hint, String value, boolean secret) {
        EditText e = new EditText(app);
        e.setSingleLine(true);
        e.setTextSize(15);
        e.setTextColor(app.FG);
        e.setHintTextColor(app.MUTED);
        e.setHint(hint);
        e.setText(value);
        e.setInputType(InputType.TYPE_CLASS_TEXT | (secret ? InputType.TYPE_TEXT_VARIATION_PASSWORD
            : InputType.TYPE_TEXT_VARIATION_URI));
        e.setBackground(app.shape(app.PANEL, app.LINE, 7));
        app.pad(e, 13, 12);
        return e;
    }
    // A text field bound to a draft field; the caller passes the stored value to sync.
    EditText field(LinearLayout form, String label, String hint, SettingsDraft.Part part, String name, boolean secret) {
        form.addView(app.text(label, 14, app.FG, true));
        app.space(form, 6);
        EditText e = input(hint, part.get(name), secret);
        if (secret) {
            e.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
            e.setSaveEnabled(false);
        }
        watch(e, value -> { part.set(name, value); updateSave(); });
        fields.put(name, e);
        add(form, e);
        app.space(form, 6);
        return e;
    }
    // Several lines of text.
    EditText area(LinearLayout form, String label, String hint, SettingsDraft.Part part, String name) {
        EditText e = field(form, label, hint, part, name, false);
        e.setSingleLine(false);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        e.setMinLines(4);
        e.setMaxLines(14);
        e.setText(part.get(name));
        return e;
    }
    // A switch bound to a draft field holding "1" or "".
    Switch toggle(LinearLayout form, String title, String value, SettingsDraft.Part part, String name, Runnable then) {
        LinearLayout r = item(form, title, value, app.MUTED, null);
        Switch s = new Switch(app);
        s.setContentDescription(title);
        s.setChecked(part.on(name));
        s.setOnCheckedChangeListener((v, on) -> {
            part.set(name, on ? "1" : "");
            updateSave();
            if (then != null) then.run();
        });
        r.addView(s);
        return s;
    }
    // A row showing the current choice; tapping it picks another for the draft.
    void choice(LinearLayout form, String title, String[] values, String[] labels, SettingsDraft.Part part, String name,
            Runnable then) {
        int selected = Arrays.asList(values).indexOf(part.get(name));
        link(form, title, selected < 0 ? "Choose" : labels[selected], () -> pick(title, labels, selected, which -> {
            part.set(name, values[which]);
            if (then != null) then.run();
            refresh();
        }));
    }
    interface Pick { void picked(int which); }
    void pick(String title, String[] labels, int selected, Pick pick) {
        app.sheet(new AlertDialog.Builder(app).setTitle(title)
            .setSingleChoiceItems(labels, selected, (d, which) -> { d.dismiss(); pick.picked(which); })
            .setNegativeButton("Cancel", null));
    }
    // A segmented button: choices side by side, one of them selected.
    void segments(LinearLayout form, String[] values, String[] labels, String current, Text picked) {
        LinearLayout r = app.segmented();
        for (int i = 0; i < values.length; i++) {
            final String value = values[i];
            boolean on = value.equals(current);
            TextView chip = app.text(labels[i], 13, on ? app.FG : app.MUTED, true);
            app.pad(chip, 6, 8);
            app.segment(chip, on);
            chip.setOnClickListener(v -> picked.changed(value));
            r.addView(chip, new LinearLayout.LayoutParams(0, -2, 1));
        }
        add(form, r);
    }
}
