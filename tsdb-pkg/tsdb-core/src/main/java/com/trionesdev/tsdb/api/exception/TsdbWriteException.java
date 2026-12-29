package com.trionesdev.tsdb.api.exception;

import com.trionesdev.tsdb.api.model.WriteResult;

/**
 * 写入因整批请求失败而中止。{@link #getResult()} 给出未写入（或结果未知）的点，其余点已写入。
 */
public class TsdbWriteException extends TsdbException {
    private final transient WriteResult result;

    public TsdbWriteException(WriteResult result, TsdbException cause) {
        super("Write aborted, " + result.failures().size() + " of " + result.total()
                + " points failed: " + cause.getMessage(), cause, cause.isRetryable());
        this.result = result;
    }

    public WriteResult getResult() {
        return result;
    }
}
