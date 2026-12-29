package com.trionesdev.tsdb.mapping;

import com.trionesdev.tsdb.api.model.DataType;
import com.trionesdev.tsdb.api.model.Point;
import com.trionesdev.tsdb.api.query.QueryResult;
import com.trionesdev.tsdb.api.query.Row;
import com.trionesdev.tsdb.api.schema.TableSchema;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Modifier;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 一个类与表或查询结果之间的映射，由反射得出并按类缓存。 */
final class EntityMapping<T> {
    private static final ClassValue<EntityMapping<?>> CACHE = new ClassValue<>() {
        @Override
        protected EntityMapping<?> computeValue(Class<?> type) {
            return new EntityMapping<>(type);
        }
    };

    enum Role { TIME, TAG, FIELD }

    record Property(Field field, String column, Role role) {
        Object get(Object entity) {
            try {
                return field.get(entity);
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    private final Class<T> type;
    private final TsTable table;
    /** 键为小写列名。 */
    private final Map<String, Property> properties = new LinkedHashMap<>();
    private final Constructor<T> constructor;
    /** record 构造参数对应的小写列名，被忽略的为 null；普通类为 null。 */
    private final List<String> parameters;
    private final TableSchema schema;

    @SuppressWarnings("unchecked")
    static <T> EntityMapping<T> of(Class<T> type) {
        return (EntityMapping<T>) CACHE.get(type);
    }

    private EntityMapping(Class<T> type) {
        this.type = type;
        this.table = type.getAnnotation(TsTable.class);
        Map<String, String> columnsByName = new HashMap<>();
        for (Field field : fields(type)) {
            Property property = property(field);
            if (property == null) {
                continue;
            }
            String key = property.column().toLowerCase(Locale.ROOT);
            if (properties.putIfAbsent(key, property) != null) {
                throw invalid("has more than one property for column '" + property.column() + "'");
            }
            columnsByName.put(field.getName(), key);
        }
        if (type.isRecord()) {
            RecordComponent[] components = type.getRecordComponents();
            this.parameters = Arrays.stream(components).map(c -> columnsByName.get(c.getName())).toList();
            this.constructor = constructor(Arrays.stream(components).map(RecordComponent::getType)
                    .toArray(Class<?>[]::new));
        } else {
            this.parameters = null;
            this.constructor = constructor();
        }
        this.schema = table == null ? null : createSchema();
    }

    private static List<Field> fields(Class<?> type) {
        List<Field> result = new ArrayList<>();
        if (type.getSuperclass() != null && type.getSuperclass() != Object.class) {
            result.addAll(fields(type.getSuperclass()));
        }
        for (Field field : type.getDeclaredFields()) {
            int modifiers = field.getModifiers();
            if (!Modifier.isStatic(modifiers) && !Modifier.isTransient(modifiers) && !field.isSynthetic()) {
                result.add(field);
            }
        }
        return result;
    }

    /** @return 不参与映射时为 null */
    private Property property(Field field) {
        TsColumn column = field.getAnnotation(TsColumn.class);
        String name = column == null ? "" : column.name();
        boolean tag = column != null && column.tag();
        boolean timestamp = column != null && column.timestamp();
        boolean ignore = column != null && column.ignore();
        if ((tag ? 1 : 0) + (timestamp ? 1 : 0) + (ignore ? 1 : 0) > 1) {
            throw invalid("property '" + field.getName() + "' can only be one of tag, timestamp and ignore");
        }
        if (timestamp && !name.isEmpty()) {
            throw invalid("property '" + field.getName() + "' is the timestamp, its column cannot be renamed");
        }
        if (ignore) {
            return null;
        }
        field.setAccessible(true);
        if (timestamp || (!tag && name.isEmpty() && field.getName().equalsIgnoreCase(Point.TIME))) {
            return new Property(field, Point.TIME, Role.TIME);
        }
        return new Property(field, name.isEmpty() ? field.getName() : name, tag ? Role.TAG : Role.FIELD);
    }

    /** 查询用的类必须能创建实例；只写入的类没有合适的构造方法也可以，因此推迟到读取时报错。 */
    private Constructor<T> constructor(Class<?>... parameterTypes) {
        if (Modifier.isAbstract(type.getModifiers())) {
            return null;
        }
        try {
            Constructor<T> found = type.getDeclaredConstructor(parameterTypes);
            found.setAccessible(true);
            return found;
        } catch (NoSuchMethodException e) {
            return null;
        }
    }

    private TableSchema createSchema() {
        List<String> tags = new ArrayList<>();
        Map<String, DataType> fields = new LinkedHashMap<>();
        boolean timed = false;
        for (Property property : properties.values()) {
            Class<?> javaType = property.field().getType();
            boolean supported = switch (property.role()) {
                case TIME -> ValueConverter.isTimeType(javaType);
                case TAG -> ValueConverter.isTagType(javaType);
                case FIELD -> ValueConverter.fieldType(javaType) != null;
            };
            if (!supported) {
                throw invalid("property '" + property.field().getName() + "' has unsupported type "
                        + javaType.getName() + ", use @TsColumn(ignore = true) to exclude it");
            }
            switch (property.role()) {
                case TIME -> timed = true;
                case TAG -> tags.add(property.column());
                case FIELD -> fields.put(property.column(), ValueConverter.fieldType(javaType));
            }
        }
        if (!timed) {
            throw invalid("needs a timestamp property");
        }
        if (fields.isEmpty()) {
            throw invalid("needs at least one field");
        }
        return new TableSchema(table.value(), tags, fields);
    }

    /** @throws IllegalArgumentException 没有该列 */
    Property propertyOfColumn(String column) {
        Property property = properties.get(column.toLowerCase(Locale.ROOT));
        if (property == null) {
            throw invalid("has no column '" + column + "'");
        }
        return property;
    }

    /** 按 getter、boolean 的 is 方法或 record 访问方法查找属性。 */
    Property propertyOfAccessor(String method) {
        // 先按原名查找：record 访问方法与属性同名，Lombok 也会为属性 isOnline 生成 isOnline()
        Property property = propertyNamed(method);
        for (String prefix : List.of("get", "is")) {
            if (property == null && method.startsWith(prefix) && method.length() > prefix.length()) {
                String name = method.substring(prefix.length());
                property = propertyNamed(Character.toLowerCase(name.charAt(0)) + name.substring(1));
                if (property == null) {
                    // 如 getURL() 对应属性 URL
                    property = propertyNamed(name);
                }
            }
        }
        if (property == null) {
            throw invalid("has no mapped property for method " + method + "()");
        }
        return property;
    }

    private Property propertyNamed(String name) {
        for (Property property : properties.values()) {
            if (property.field().getName().equals(name)) {
                return property;
            }
        }
        return null;
    }

    boolean hasColumn(String column) {
        return properties.containsKey(column.toLowerCase(Locale.ROOT));
    }

    /** 表结构。 */
    TableSchema schema() {
        if (schema == null) {
            throw invalid("has no @TsTable annotation");
        }
        return schema;
    }

    /** @return 未指定时为 null */
    String database() {
        schema();
        return table.database().isEmpty() ? null : table.database();
    }

    Point toPoint(Object entity) {
        Point.Builder point = Point.builder(schema().table());
        for (Property property : properties.values()) {
            Object value = property.get(entity);
            if (value == null) {
                if (property.role() == Role.TIME) {
                    throw invalid("time must not be null");
                }
                continue;
            }
            switch (property.role()) {
                case TIME -> point.timestamp(ValueConverter.toInstant(value));
                case TAG -> point.tag(property.column(), ValueConverter.toTag(value));
                case FIELD -> point.field(property.column(), ValueConverter.toField(value));
            }
        }
        return point.build();
    }

    List<T> read(QueryResult result) {
        if (constructor == null) {
            throw invalid("cannot be instantiated, it needs to be a record or have a no-argument constructor");
        }
        List<String> columns = result.columns().stream().map(column -> column.name().toLowerCase(Locale.ROOT)).toList();
        List<T> entities = new ArrayList<>(result.rows().size());
        for (Row row : result) {
            Map<String, Object> values = new HashMap<>();
            for (int i = 0; i < columns.size(); i++) {
                Property property = properties.get(columns.get(i));
                if (property != null) {
                    values.putIfAbsent(columns.get(i), convert(property, row.values().get(i)));
                }
            }
            entities.add(create(values));
        }
        return entities;
    }

    private Object convert(Property property, Object value) {
        Class<?> javaType = property.field().getType();
        if (value == null) {
            if (javaType.isPrimitive()) {
                throw invalid("column '" + property.column() + "' is null but property '"
                        + property.field().getName() + "' is primitive, use " + ValueConverter.wrap(javaType).getSimpleName());
            }
            return null;
        }
        try {
            return ValueConverter.fromDatabase(value, javaType);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(type.getName() + " column '" + property.column() + "': "
                    + e.getMessage(), e);
        }
    }

    /** @param values 结果中有对应属性的列；其余属性保持类中的初始值 */
    private T create(Map<String, Object> values) {
        try {
            if (parameters != null) {
                Object[] arguments = new Object[parameters.size()];
                for (int i = 0; i < arguments.length; i++) {
                    arguments[i] = values.get(parameters.get(i));
                    if (arguments[i] == null && constructor.getParameterTypes()[i].isPrimitive()) {
                        throw invalid("component '" + type.getRecordComponents()[i].getName()
                                + "' is primitive but the result has no such column");
                    }
                }
                return constructor.newInstance(arguments);
            }
            T entity = constructor.newInstance();
            for (Map.Entry<String, Object> value : values.entrySet()) {
                properties.get(value.getKey()).field().set(entity, value.getValue());
            }
            return entity;
        } catch (InvocationTargetException e) {
            throw new IllegalArgumentException("Constructor of " + type.getName() + " failed: "
                    + e.getCause(), e.getCause());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private IllegalArgumentException invalid(String problem) {
        return new IllegalArgumentException(type.getName() + " " + problem);
    }
}
