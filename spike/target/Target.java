package space.opsio.kzfixture;

import android.app.Activity;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.widget.Button;

public class Target extends Activity {
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        Button sample = new Button(this);
        sample.setText("Test target • Tap to record interaction\nBack to return");
        sample.setOnClickListener(v -> record("tap"));
        setContentView(sample);
    }

    @Override public void onResume() {
        super.onResume();
        record("resume");
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) record("focus");
    }

    private void record(String event) {
        Log.i("KZSpike", event + " " + SystemClock.elapsedRealtime());
    }
}
