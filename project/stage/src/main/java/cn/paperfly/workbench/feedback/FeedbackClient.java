package cn.paperfly.workbench.feedback;

import cn.paperfly.workbench.BuildConfig;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONObject;

/** Only the configured HTTPS origin may receive the installation credential. */
final class FeedbackClient {
    static final class ResponseError extends IOException {
        final int code;
        ResponseError(int code) { this.code = code; }
    }

    static void headers(java.net.URLConnection connection,String key){
        connection.setRequestProperty("Content-Type","application/json");
        connection.setRequestProperty("Authorization","Bearer "+key);
        connection.setRequestProperty("User-Agent","OpenWorkbench");
    }

    static JSONObject send(String path,String key,JSONObject body) throws Exception {
        HttpsURLConnection connection=(HttpsURLConnection)new URL(BuildConfig.FEEDBACK_ORIGIN+path).openConnection();
        try {
            connection.setUseCaches(false);
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(6000);
            connection.setReadTimeout(10000);
            connection.setRequestMethod("POST");
            headers(connection,key);
            connection.setDoOutput(true);
            byte[] bytes=body.toString().getBytes(StandardCharsets.UTF_8);
            connection.setFixedLengthStreamingMode(bytes.length);
            try(OutputStream out=connection.getOutputStream()){ out.write(bytes); }
            int code=connection.getResponseCode();
            if(code!=200 && code!=201)throw new ResponseError(code);
            try(InputStream in=connection.getInputStream()){
                ByteArrayOutputStream result=new ByteArrayOutputStream();
                byte[] buffer=new byte[4096];
                int count;
                while((count=in.read(buffer))!=-1){
                    if(result.size()+count>300000)throw new IOException();
                    result.write(buffer,0,count);
                }
                return new JSONObject(result.toString("UTF-8"));
            }
        } finally { connection.disconnect(); }
    }
}
