package com.ghad.app;

import android.app.Activity;
import android.os.Bundle;
import android.widget.EditText;
import android.widget.Toast;

/** Plain text editor for the custom block and allow lists. */
public final class CustomListActivity extends Activity {

    private EditText editBlock;
    private EditText editAllow;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_custom_list);

        editBlock = findViewById(R.id.edit_block);
        editAllow = findViewById(R.id.edit_allow);

        editBlock.setText(Blocklist.readCustom(this, false));
        editAllow.setText(Blocklist.readCustom(this, true));

        findViewById(R.id.btn_back).setOnClickListener(v -> finish());
        findViewById(R.id.btn_save).setOnClickListener(v -> {
            Blocklist.writeCustom(this, false, editBlock.getText().toString());
            Blocklist.writeCustom(this, true, editAllow.getText().toString());
            Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show();
            finish();
        });
    }
}
