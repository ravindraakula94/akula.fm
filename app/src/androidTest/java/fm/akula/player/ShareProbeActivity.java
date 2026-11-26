package fm.akula.player;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.TextView;

public final class ShareProbeActivity extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        TextView result = new TextView(this);
        result.setText(getIntent().getType() + "\n" + getIntent().getStringExtra(Intent.EXTRA_TEXT));
        setContentView(result);
    }
}
