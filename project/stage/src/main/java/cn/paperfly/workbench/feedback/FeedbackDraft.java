package cn.paperfly.workbench.feedback;

import java.util.UUID;
import org.json.JSONException;
import org.json.JSONObject;

/** Identical retries must preserve the exact device text shown at the first submission. */
public final class FeedbackDraft {
    private FeedbackDraft() {}

    public static String deviceText(JSONObject previous,String current) {
        String saved=previous.optString("device");
        return saved.isEmpty()?current:saved;
    }

    public static JSONObject snapshot(JSONObject previous,String kind,String body,String device) {
        if(body.equals(previous.optString("message")) && kind.equals(previous.optString("kind"))
                && device.equals(previous.optString("device")) && previous.has("nonce"))return previous;
        try {
            return new JSONObject().put("nonce",UUID.randomUUID().toString()).put("kind",kind)
                    .put("message",body).put("device",device);
        } catch(JSONException impossible){throw new IllegalStateException(impossible);}
    }

    static boolean matches(String stored,JSONObject submitted) {
        try {
            return submitted.has("nonce") && submitted.optString("nonce").equals(new JSONObject(stored).optString("nonce"));
        } catch(JSONException invalid){return false;}
    }
}
