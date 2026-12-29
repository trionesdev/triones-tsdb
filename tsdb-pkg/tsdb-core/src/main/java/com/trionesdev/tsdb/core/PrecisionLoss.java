package com.trionesdev.tsdb.core;

/** 时间戳精度高于数据库精度时的处理方式。 */
public enum PrecisionLoss {
    /** 拒绝该点。 */
    REJECT,
    /** 截断。注意同一时间线上相近的点可能因此落到同一时间戳而相互覆盖。 */
    TRUNCATE
}
