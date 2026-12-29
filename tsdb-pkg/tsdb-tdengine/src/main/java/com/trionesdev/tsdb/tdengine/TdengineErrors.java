package com.trionesdev.tsdb.tdengine;

import com.taosdata.jdbc.TSDBErrorNumbers;
import com.trionesdev.tsdb.api.exception.TsdbException;

import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** TDengine 错误码到统一异常的转换。服务端错误码形如 0x8000xxxx，只比较低 16 位。 */
final class TdengineErrors {
    static final int DATABASE_NOT_EXIST = 0x0388;
    static final int TABLE_NOT_EXIST = 0x2603;

    /** 连接已不可用。 */
    private static final Set<Integer> CONNECTION_LOST = Set.of(
            TSDBErrorNumbers.ERROR_CONNECTION_CLOSED,
            TSDBErrorNumbers.ERROR_SQLCLIENT_EXCEPTION_ON_CONNECTION_CLOSED,
            TSDBErrorNumbers.ERROR_RESTFUL_CLIENT_IOEXCEPTION,
            TSDBErrorNumbers.ERROR_CONNECTION_TIMEOUT,
            TSDBErrorNumbers.ERROR_WS_MSG_NEED_RESEND);

    /** 连接可用，但集群网络异常、正在选主或负载过高，稍后可能恢复。 */
    private static final Set<Integer> SERVER_BUSY = Set.of(
            0x000B, 0x0018, 0x0019, 0x0020, 0x0021, 0x0022, 0x0023,
            0x0531,
            0x0903, 0x090C, 0x0911, 0x0914, 0x0916, 0x0917, 0x0918);

    private static final Pattern CODE_PREFIX = Pattern.compile("\\(0x([0-9a-fA-F]{1,8})\\)");

    private TdengineErrors() {
    }

    /**
     * 沿异常链找到第一个错误码；连接池会把真正的原因包在里面。
     * 登录失败时客户端不设置错误码，只在消息开头写出，形如 (0x357):auth failure。
     */
    static int code(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (!(t instanceof SQLException sql)) {
                continue;
            }
            if (sql.getErrorCode() != 0) {
                return sql.getErrorCode() & 0xFFFF;
            }
            Matcher prefix = CODE_PREFIX.matcher(String.valueOf(sql.getMessage()));
            if (prefix.lookingAt()) {
                return (int) (Long.parseLong(prefix.group(1), 16) & 0xFFFF);
            }
        }
        return 0;
    }

    static boolean isConnectionLost(SQLException e) {
        return CONNECTION_LOST.contains(code(e));
    }

    static boolean isRetryable(SQLException e) {
        int code = code(e);
        // 没有错误码的 SQLTransientConnectionException 表示连接池在限定时间内没有取得连接
        return CONNECTION_LOST.contains(code) || SERVER_BUSY.contains(code)
                || (code == 0 && e instanceof SQLTransientConnectionException);
    }

    static TsdbException translate(SQLException e) {
        Throwable reason = e instanceof SQLTransientConnectionException && e.getCause() != null ? e.getCause() : e;
        return new TsdbException("TDengine: " + reason.getMessage(), e, isRetryable(e));
    }
}
