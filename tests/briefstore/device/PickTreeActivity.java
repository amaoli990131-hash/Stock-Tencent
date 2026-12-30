package cn.investdesk.mobile;

import android.app.Activity;
import android.content.*;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;

public final class PickTreeActivity extends Activity {
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        if (state != null) return;
        Uri initial = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents",
                "primary:Documents/" + getIntent().getStringExtra("folder"));
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                .putExtra(DocumentsContract.EXTRA_INITIAL_URI,initial)
                .putExtra(Intent.EXTRA_LOCAL_ONLY,true), 100);
    }
    @Override public void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request,result,data);
        if (result == RESULT_OK) {
            getContentResolver().takePersistableUriPermission(data.getData(),3);
            StoreInstrument.tree = data.getData();
        }
        finish();
        StoreInstrument.ready.countDown();
    }
}
