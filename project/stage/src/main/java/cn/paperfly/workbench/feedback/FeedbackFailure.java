package cn.paperfly.workbench.feedback;

import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import javax.net.ssl.SSLException;

/** Messages for a persisted submission. Never expose credentials, server bodies or exception text. */
final class FeedbackFailure {
    private FeedbackFailure() {}

    static String submission(Exception error) {
        if (error instanceof FeedbackClient.ResponseError) {
            int code = ((FeedbackClient.ResponseError) error).code;
            if (code == 429) return "提交次数过多，草稿已保留。请稍后再试。";
            if (code == 409) return "提交编号已有记录，草稿已保留。请先查看「我的反馈」。";
            if (code == 400 || code == 413) return "服务未接受这条反馈（" + code + "），草稿已保留。请检查内容和长度。";
            if (code >= 400 && code < 500 && code != 408) {
                return "反馈请求被拒绝（" + code + "），草稿已保留。可通过「联系作者」提供错误码。";
            }
            if (code >= 500 && code < 600) return uncertain("反馈服务暂时异常（" + code + "）");
            if (code == 408) return uncertain("反馈请求超时");
        }
        if (error instanceof UnknownHostException || error instanceof ConnectException
                || error instanceof NoRouteToHostException) {
            return "无法连接反馈服务，草稿已保留。请检查网络，或通过「联系作者」反馈。";
        }
        if (error instanceof SSLException) return uncertain("安全连接异常");
        if (error instanceof SocketTimeoutException) return uncertain("等待反馈服务超时");
        return uncertain("未能确认提交结果");
    }

    private static String uncertain(String reason) {
        return reason + "，草稿已保留。请先查看「我的反馈」，没有记录再用原内容重试。";
    }
}
