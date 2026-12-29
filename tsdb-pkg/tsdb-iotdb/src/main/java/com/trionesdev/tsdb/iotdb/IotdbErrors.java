package com.trionesdev.tsdb.iotdb;

import com.trionesdev.tsdb.api.exception.TsdbException;
import org.apache.iotdb.rpc.IoTDBConnectionException;
import org.apache.iotdb.rpc.StatementExecutionException;
import org.apache.iotdb.rpc.TSStatusCode;

import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** 原生异常到统一异常的转换。 */
final class IotdbErrors {
    /** 由负载、选主或内部通信引起，稍后可能恢复的状态码。 */
    private static final Set<Integer> RETRYABLE = Stream.of(
            TSStatusCode.DISPATCH_ERROR,
            TSStatusCode.WRITE_PROCESS_REJECT,
            TSStatusCode.MPP_MEMORY_NOT_ENOUGH,
            TSStatusCode.INTERNAL_REQUEST_TIME_OUT,
            TSStatusCode.INTERNAL_REQUEST_RETRY_ERROR,
            TSStatusCode.TOO_MANY_CONCURRENT_QUERIES_ERROR,
            TSStatusCode.QUERY_EXECUTION_MEMORY_NOT_ENOUGH,
            TSStatusCode.REGION_LEADER_CHANGE_ERROR,
            TSStatusCode.RATIS_READ_UNAVAILABLE,
            TSStatusCode.PLAN_FAILED_NETWORK_PARTITION
    ).map(TSStatusCode::getStatusCode).collect(Collectors.toUnmodifiableSet());

    /** 登录被拒等服务端错误也会以连接异常抛出，状态码只出现在消息开头，如 "801: Authentication failed."。 */
    private static final Pattern STATUS_PREFIX = Pattern.compile("^(\\d{3,4}): ");

    private IotdbErrors() {
    }

    static boolean isRetryable(StatementExecutionException e) {
        return RETRYABLE.contains(e.getStatusCode());
    }

    private static boolean isRetryable(IoTDBConnectionException e) {
        Matcher matcher = STATUS_PREFIX.matcher(String.valueOf(e.getMessage()));
        return !matcher.find() || RETRYABLE.contains(Integer.valueOf(matcher.group(1)));
    }

    static TsdbException translate(Exception e) {
        if (e instanceof TsdbException known) {
            return known;
        }
        boolean retryable = (e instanceof IoTDBConnectionException c && isRetryable(c))
                || (e instanceof StatementExecutionException s && isRetryable(s));
        return new TsdbException("IoTDB: " + e.getMessage(), e, retryable);
    }
}
