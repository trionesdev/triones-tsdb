package com.trionesdev.tsdb.mapping;

import com.trionesdev.tsdb.api.TsdbClient;
import com.trionesdev.tsdb.api.model.DataType;
import com.trionesdev.tsdb.api.model.Point;
import com.trionesdev.tsdb.api.model.WriteResult;
import com.trionesdev.tsdb.api.query.Filter;
import com.trionesdev.tsdb.api.query.Order;
import com.trionesdev.tsdb.api.query.TimeRange;
import com.trionesdev.tsdb.api.query.TsQuery;
import com.trionesdev.tsdb.api.schema.TableSchema;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * 在 {@link TsdbClient} 之上提供实体映射。线程安全；不持有连接，因此不需要关闭，客户端仍由创建者关闭。
 *
 * <p>映射规则：
 * <ul>
 *   <li>实体是带 {@link TsTable} 的普通类或 record，包含一个时间戳属性和若干标签，用 {@link TsColumn} 声明；
 *       其余属性都是字段，类型须为 {@link DataType} 中的类型或枚举（按名称存为字符串）。</li>
 *   <li>值为 null 的标签和字段不写入。基本类型没有 null，可能缺失的字段应使用包装类型。</li>
 *   <li>查询结果按列名对应属性，忽略大小写。没有对应属性的列被忽略，没有对应列的属性保持初始值。
 *       只用于接收查询结果的类不需要 {@link TsTable}。</li>
 *   <li>普通类须有无参构造方法才能用于查询，可以是私有的。</li>
 * </ul>
 */
public class TsdbTemplate {
    private final TsdbClient client;

    public TsdbTemplate(TsdbClient client) {
        this.client = Objects.requireNonNull(client, "client");
    }

    /** 底层客户端，用于本类未覆盖的操作。 */
    public TsdbClient client() {
        return client;
    }

    /**
     * 写入一个实体。
     *
     * @return 被数据库拒绝时不抛异常，调用方需要检查，见 {@link TsdbClient#write(String, List)}
     */
    public WriteResult save(Object entity) {
        return saveAll(List.of(entity));
    }

    /**
     * 批量写入，可以是不同的实体类，但必须属于同一个数据库。
     *
     * @return 失败下标对应 entities 的遍历顺序；调用方需要检查，见 {@link TsdbClient#write(String, List)}
     * @throws IllegalArgumentException 有实体不能转换（如时间为 null 或所有字段都为 null），此时一个都不会写入
     */
    public WriteResult saveAll(Collection<?> entities) {
        List<Point> points = new ArrayList<>(entities.size());
        String database = null;
        for (Object entity : entities) {
            int index = points.size();
            if (entity == null) {
                throw new IllegalArgumentException("Entity " + index + " is null");
            }
            String target = EntityMapping.of(entity.getClass()).database();
            if (index == 0) {
                database = target;
            } else if (!Objects.equals(database, target)) {
                throw new IllegalArgumentException("Entities of different databases cannot be saved together");
            }
            try {
                points.add(toPoint(entity));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("Entity " + index + ": " + e.getMessage(), e);
            }
        }
        return client.write(database, points);
    }

    /** 转换为数据点，可配合 {@link com.trionesdev.tsdb.core.BatchWriter} 使用。 */
    public Point toPoint(Object entity) {
        return EntityMapping.of(entity.getClass()).toPoint(entity);
    }

    /** 执行查询，返回实体。只选择了部分列时，其余属性保持初始值。 */
    public <T> List<T> list(TsQueryWrapper<T> wrapper) {
        return list(wrapper, wrapper.entityType());
    }

    /**
     * 执行查询并把每行转换为指定类型，用于聚合查询或只需要部分列的查询。
     *
     * @throws IllegalArgumentException 聚合结果在该类型中没有对应的属性
     */
    public <R> List<R> list(TsQueryWrapper<?> wrapper, Class<R> resultType) {
        TsQuery query = wrapper.toQuery();
        EntityMapping<R> mapping = EntityMapping.of(resultType);
        if (query.isAggregated()) {
            query.selections().forEach(selection -> {
                if (!mapping.hasColumn(selection.alias())) {
                    throw new IllegalArgumentException(resultType.getName()
                            + " has no property for the aggregated column '" + selection.alias() + "'");
                }
            });
        }
        return mapping.read(client.query(query));
    }

    /** 执行查询并把每行转换为指定类型，该类型不必是实体类，可以只包含聚合结果。 */
    public <T> List<T> query(TsQuery query, Class<T> resultType) {
        return EntityMapping.of(resultType).read(client.query(query));
    }

    /**
     * 执行查询并把每行转换为 Map，用于列不固定或不想为结果定义类的查询。键是列名而不是属性名；
     * 值是数据库返回的类型，不转换为属性的类型，见 {@link com.trionesdev.tsdb.api.query.Row#toMap()}。
     */
    public List<Map<String, Object>> listMaps(TsQueryWrapper<?> wrapper) {
        return queryMaps(wrapper.toQuery());
    }

    /** 执行查询并把每行转换为 Map，见 {@link #listMaps}。 */
    public List<Map<String, Object>> queryMaps(TsQuery query) {
        return client.query(query).toMaps();
    }

    /** 在客户端的默认数据库上执行原生查询，见 {@link #nativeQuery(String, String, Class)}。 */
    public <T> List<T> nativeQuery(String statement, Class<T> resultType) {
        return nativeQuery(null, statement, resultType);
    }

    /**
     * 执行原生查询并把每行转换为指定类型，该类型不必是实体类。语句原样执行，不要拼接不可信的输入。
     *
     * <p>按结果的列名对应属性，没有对应列的属性保持初始值，因此列名不同时须在语句中用 AS 起别名。
     *
     * @param database 为 null 时使用客户端的默认数据库；不使用结果类型的 {@link TsTable} 指定的数据库
     */
    public <T> List<T> nativeQuery(String database, String statement, Class<T> resultType) {
        return EntityMapping.of(resultType).read(client.nativeQuery(database, statement));
    }

    /** 查询时间范围内的全部实体，按时间升序。结果全部载入内存，数据量大时请用 {@link #selectFrom} 加 limit。 */
    public <T> List<T> find(Class<T> entityType, TimeRange range, Filter... filters) {
        return query(selectFrom(entityType).range(range).where(filters).build(), entityType);
    }

    /**
     * 查询时间范围内时间最晚的一个实体，没有数据时为空。
     *
     * <p>只返回一个，而不是每个标签值各一个；多行时间相同时返回哪一行不确定。
     */
    public <T> Optional<T> findLast(Class<T> entityType, TimeRange range, Filter... filters) {
        TsQuery query = selectFrom(entityType).range(range).where(filters).orderByTime(Order.DESC).limit(1).build();
        return query(query, entityType).stream().findFirst();
    }

    /** 开始一个查询，已设置实体的表和数据库，选择列由调用方指定，适合聚合查询。 */
    public TsQuery.Builder from(Class<?> entityType) {
        EntityMapping<?> mapping = EntityMapping.of(entityType);
        return TsQuery.from(mapping.database(), mapping.schema().table());
    }

    /** 开始一个原始数据查询，已选择实体的全部标签和字段。 */
    public TsQuery.Builder selectFrom(Class<?> entityType) {
        TableSchema schema = EntityMapping.of(entityType).schema();
        return from(entityType).selectTag(schema.tags().toArray(String[]::new))
                .select(schema.fields().keySet().toArray(String[]::new));
    }

    /**
     * 按实体建表，已存在时不做任何事（不比较结构）。
     *
     * @throws IllegalArgumentException 实体的 {@link TsTable} 没有指定数据库
     */
    public void createTable(Class<?> entityType) {
        String database = EntityMapping.of(entityType).database();
        if (database == null) {
            throw new IllegalArgumentException(entityType.getName()
                    + " does not specify a database, use createTable(database, entityType)");
        }
        createTable(database, entityType);
    }

    /** 在指定的数据库中按实体建表。 */
    public void createTable(String database, Class<?> entityType) {
        client.schema().createTable(database, EntityMapping.of(entityType).schema());
    }
}
