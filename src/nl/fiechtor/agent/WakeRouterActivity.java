package nl.fiechtor.agent;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

// Exported only to callers granted the knownSigner Wake Router permission. It forwards the
// profile name and prompt to MainActivity with the app's internal token and wake flag so
// MainActivity can send the prompt at once without trusting a caller package name.
public class WakeRouterActivity extends Activity {
    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        forward(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        forward(intent);
    }

    private void forward(Intent incoming) {
        Intent out = new Intent(this, MainActivity.class);
        out.setAction(Launch.ACTION_LAUNCH);
        out.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        if (incoming != null) {
            String name = incoming.getStringExtra(Launch.EXTRA_PROFILE_NAME);
            String prompt = incoming.getStringExtra(Launch.EXTRA_PROMPT);
            String mode = incoming.getStringExtra(Launch.EXTRA_MODE);
            if (name != null) out.putExtra(Launch.EXTRA_PROFILE_NAME, name);
            if (prompt != null) out.putExtra(Launch.EXTRA_PROMPT, prompt);
            if (mode != null) out.putExtra(Launch.EXTRA_MODE, mode);
        }
        out.putExtra(Launch.EXTRA_TOKEN, LaunchAuth.token(this));
        out.putExtra(Launch.EXTRA_INTERNAL_WAKE, true);
        startActivity(out);
        finish();
    }
}
