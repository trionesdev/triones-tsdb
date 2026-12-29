package com.trionesdev.tsdb.mapping;

import java.lang.invoke.MethodType;
import java.lang.invoke.SerializedLambda;
import java.lang.reflect.Method;

/** 解析方法引用。每处方法引用对应一个类，因此按类缓存。 */
final class PropertyRefs {
    /**
     * @param type   方法引用中写明的类，如 {@code SensorData::getTime} 的 SensorData，即使方法继承自父类
     * @param method 方法名
     */
    private record Target(Class<?> type, String method) {
    }

    private static final ClassValue<Target[]> CACHE = new ClassValue<>() {
        @Override
        protected Target[] computeValue(Class<?> type) {
            return new Target[1];
        }
    };

    private PropertyRefs() {
    }

    static EntityMapping.Property resolve(PropertyRef<?, ?> reference) {
        // 重复解析的结果相同，因此不需要加锁
        Target[] cached = CACHE.get(reference.getClass());
        Target target = cached[0];
        if (target == null) {
            target = parse(reference);
            cached[0] = target;
        }
        return EntityMapping.of(target.type()).propertyOfAccessor(target.method());
    }

    private static Target parse(PropertyRef<?, ?> reference) {
        SerializedLambda lambda;
        Class<?> type;
        try {
            // 编译器为可序列化的 lambda 生成的方法
            Method writeReplace = reference.getClass().getDeclaredMethod("writeReplace");
            writeReplace.setAccessible(true);
            lambda = (SerializedLambda) writeReplace.invoke(reference);
            type = MethodType.fromMethodDescriptorString(lambda.getInstantiatedMethodType(),
                    reference.getClass().getClassLoader()).parameterType(0);
        } catch (ReflectiveOperationException | ClassCastException e) {
            throw new IllegalArgumentException("Expected a method reference such as SensorData::getDeviceId", e);
        }
        if (lambda.getImplMethodName().startsWith("lambda$")) {
            throw new IllegalArgumentException("Use a method reference such as "
                    + type.getSimpleName() + "::getDeviceId instead of a lambda expression");
        }
        return new Target(type, lambda.getImplMethodName());
    }
}
