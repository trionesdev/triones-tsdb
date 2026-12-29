package com.trionesdev.tsdb.mapping;

import java.io.Serializable;

/**
 * 指向实体属性的方法引用，如 {@code SensorData::getDeviceId} 或 record 的 {@code SensorData::deviceId}。
 * 只用于得知属性名，不会被调用，因此不能写成 {@code x -> x.getDeviceId()}。
 */
@FunctionalInterface
public interface PropertyRef<T, R> extends Serializable {
    R get(T entity);
}
