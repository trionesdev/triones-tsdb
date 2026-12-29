package com.trionesdev.tsdb.api.exception;

import com.trionesdev.tsdb.api.Capability;

/** 当前驱动不支持所请求的能力。 */
public class UnsupportedCapabilityException extends TsdbException {
    private final Capability capability;

    public UnsupportedCapabilityException(String driver, Capability capability) {
        super("Driver '" + driver + "' does not support capability " + capability);
        this.capability = capability;
    }

    public Capability getCapability() {
        return capability;
    }
}
