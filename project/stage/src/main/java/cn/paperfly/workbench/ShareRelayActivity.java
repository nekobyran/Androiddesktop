package cn.paperfly.workbench;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;

import cn.paperfly.workbench.model.TransferPayload;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Fallback share entry ("传到工作台窗口") for apps without native global drag-out.
 * Copies granted stream URIs on a background worker while this Activity holds the grant,
 * then hands the TransferPayload to the active StageActivity and finishes cleanly.
 */
public final class ShareRelayActivity extends Activity {
    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent intent = getIntent();
        if (intent == null) {
            finish();
            return;
        }
        String action = intent.getAction();
        if (!Intent.ACTION_SEND.equals(action) && !Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            finish();
            return;
        }
        long ticket = TransferRelayHub.begin();
        TransferImport cache = TransferRelayHub.cache(ticket);
        if (cache == null) {
            Toast.makeText(this, "请先打开纸飞工作台2.0 后再传到窗口", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        String text;
        List<Uri> sourceUris;
        String referrerPkg;
        try {
            CharSequence textSeq = intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
            text = textSeq == null ? null : textSeq.toString();
            if (text != null && text.length() > TransferPayload.MAX_TEXT_LENGTH) {
                showError("文字过长，请分批传输");
                return;
            }
            sourceUris = collectSourceUris(intent);
            Uri referrer = getReferrer();
            referrerPkg = referrer != null && "android-app".equals(referrer.getScheme()) ? referrer.getHost() : null;
        } catch (RuntimeException invalid) {
            showError("无法读取分享内容");
            return;
        }

        if (sourceUris.isEmpty()) {
            if (text == null || text.trim().isEmpty()) {
                Toast.makeText(this, "没有可传输的内容", Toast.LENGTH_SHORT).show();
                finish();
                return;
            }
            TransferPayload payload = new TransferPayload(
                    UUID.randomUUID().toString(),
                    TransferPayload.Kind.TEXT,
                    "text/plain",
                    text,
                    null,
                    TransferPolicy.summarize(TransferPayload.Kind.TEXT, text, 0, null),
                    referrerPkg,
                    null);
            TransferRelayHub.publish(ticket, payload, null);
            bringStageFrontIfDefaultDisplay();
            finish();
            overridePendingTransition(0, 0);
            return;
        }

        cache.capture(sourceUris, intent.getType(), text, referrerPkg, null, null, (payload, preview) -> {
            if (isDestroyed() || isFinishing() || !TransferRelayHub.current(ticket)) {
                cache.discard(payload.uris);
            } else {
                TransferRelayHub.publish(ticket, payload, preview);
                bringStageFrontIfDefaultDisplay();
            }
            finish();
            overridePendingTransition(0, 0);
        }, error -> {
            if (!isDestroyed() && !isFinishing() && TransferRelayHub.current(ticket)) showError(error);
            else finish();
        });
    }

    private void showError(String error) {
        Toast.makeText(this, error, Toast.LENGTH_SHORT).show();
        finish();
    }

    private void bringStageFrontIfDefaultDisplay() {
        try {
            android.view.Display display = WindowCompat.activityDisplay(this);
            if (display != null && display.getDisplayId() != android.view.Display.DEFAULT_DISPLAY) return;
            Intent stage = new Intent(this, StageActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(stage);
        } catch (RuntimeException ignored) {}
    }

    @SuppressWarnings("deprecation")
    private static List<Uri> collectSourceUris(Intent intent) {
        Set<Uri> unique = new LinkedHashSet<>();
        if (Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction())) {
            ArrayList<Uri> list = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (list != null) {
                for (Uri u : list) if (u != null) unique.add(u);
            }
        } else {
            Uri single = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (single != null) unique.add(single);
        }
        ClipData clip = intent.getClipData();
        if (clip != null) {
            for (int i = 0; i < clip.getItemCount(); i++) {
                Uri u = clip.getItemAt(i).getUri();
                if (u != null) unique.add(u);
            }
        }
        return new ArrayList<>(unique);
    }

    static Bitmap decodeThumbnail(File imageFile) {
        if (imageFile == null || !imageFile.isFile()) return null;
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(imageFile.getAbsolutePath(), bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
            int maxEdge = Math.max(bounds.outWidth, bounds.outHeight);
            int sample = 1;
            while (maxEdge / (sample * 2) >= 160) sample *= 2;
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            return BitmapFactory.decodeFile(imageFile.getAbsolutePath(), opts);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
