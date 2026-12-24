/*
 * Copyright 2001-2023 Geert Bevin (gbevin[remove] at uwyn dot com)
 * Licensed under the Apache License, Version 2.0 (the "License")
 */
package rife.database.queries;

import rife.database.Datasource;
import rife.database.exceptions.BeanException;
import rife.database.exceptions.DbQueryException;
import rife.database.types.SqlNull;
import rife.tools.BeanUtils;
import rife.tools.exceptions.BeanUtilsException;
import rife.validation.Constrained;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

public abstract class QueryHelper {
    /**
     * Retrieves the database column name that a bean property maps to.
     * <p>This method will return the explicit column name when the property
     * has been constrained with one, otherwise the column name is simply the
     * property name. This makes it possible to use column names that can't
     * be expressed as bean property names.
     *
     * @param constrained  the constrained bean to look the property up in;
     *                     or {@code null} when the bean isn't constrained
     * @param propertyName the name of the bean property
     * @return the column name to use for the property
     * @since 1.10
     */
    public static String getColumnName(Constrained constrained, String propertyName) {
        if (constrained != null) {
            var property = constrained.getConstrainedProperty(propertyName);
            if (property != null && property.hasColumnName()) {
                return property.getColumnName();
            }
        }
        return propertyName;
    }

    // an empty list of included fields is none, as it is for beans
    private static <Value> Map<String, Value> filterRecord(Map<String, Value> components, String[] includedFields, String[] excludedFields) {
        var filtered = new LinkedHashMap<>(components);
        if (includedFields != null && includedFields.length > 0) {
            filtered.keySet().retainAll(Arrays.asList(includedFields));
        }
        if (excludedFields != null) {
            Arrays.asList(excludedFields).forEach(filtered::remove);
        }
        return filtered;
    }

    public static Set<String> getBeanPropertyNames(Class beanClass, String[] excludedFields)
    throws DbQueryException {
        try {
            if (beanClass.isRecord()) {
                return filterRecord(BeanUtils.getRecordTypes(beanClass), null, excludedFields).keySet();
            }
            return BeanUtils.getPropertyNames(beanClass, null, excludedFields, null);
        } catch (BeanUtilsException e) {
            throw new BeanException("Error while obtaining bean property names.", beanClass, e);
        }
    }

    public static Map<String, String> getBeanPropertyValues(Object bean, String[] includedFields, String[] excludedFields, Datasource datasource)
    throws DbQueryException {
        Map<String, String> property_values_sql = new LinkedHashMap<>();

        if (bean != null) {
            Map<String, Object> property_values = null;
            Set<Map.Entry<String, Object>> property_values_entries = null;

            try {
                property_values = bean instanceof Record record ?
                    filterRecord(BeanUtils.getRecordValues(record), includedFields, excludedFields) :
                    BeanUtils.getPropertyValues(bean, includedFields, excludedFields, null);
            } catch (BeanUtilsException e) {
                throw new BeanException("Error while obtaining bean property values.", bean.getClass(), e);
            }
            property_values_entries = property_values.entrySet();

            // convert the property values to strings that are usable in sql statements
            for (Map.Entry<String, Object> property_value_entry : property_values_entries) {
                // exclude null values
                if (property_value_entry.getValue() != null) {
                    String value = datasource.getSqlConversion().getSqlValue(property_value_entry.getValue());
                    // exclude some more null values
                    if (!value.equals(SqlNull.NULL.toString())) {
                        property_values_sql.put(property_value_entry.getKey(), value);
                    }
                }
            }
        }

        assert property_values_sql != null;

        return property_values_sql;
    }

    public static Map<String, Class> getBeanPropertyTypes(Class beanClass, String[] includedFields, String[] excludedFields)
    throws DbQueryException {
        try {
            if (beanClass.isRecord()) {
                return (Map) filterRecord(BeanUtils.getRecordTypes(beanClass), includedFields, excludedFields);
            }
            return BeanUtils.getPropertyTypes(beanClass, includedFields, excludedFields, null);
        } catch (BeanUtilsException e) {
            throw new BeanException("Error while obtaining bean property types.", beanClass, e);
        }
    }
}
