package com.trionesdev.tsdb.api.query;

/** 空时间窗口的填充方式。除 {@link #NONE} 外都需要驱动具备相应能力。 */
public enum Fill {
    /** 不返回空窗口。 */
    NONE,
    NULL, PREVIOUS, LINEAR
}
