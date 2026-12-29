package io.weave.qa.coverage.harness;
import android.app.Activity;
import android.os.Bundle;
import android.widget.TextView;
public final class MainActivity extends Activity {
    @Override public void onCreate(Bundle b) {super.onCreate(b);TextView v=new TextView(this);v.setText("Benign owned test harness");setContentView(v);}
}
