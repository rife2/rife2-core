/*
 * Copyright 2001-2023 Geert Bevin (gbevin[remove] at uwyn dot com)
 * Licensed under the Apache License, Version 2.0 (the "License")
 */
package rife.database;

import rife.database.exceptions.BeanException;
import rife.database.exceptions.DatabaseException;
import rife.tools.BeanUtils;
import rife.tools.Convert;
import rife.tools.StringUtils;
import rife.tools.exceptions.BeanUtilsException;
import rife.tools.exceptions.ConversionException;
import rife.validation.ConstrainedUtils;

import java.beans.BeanInfo;
import java.beans.PropertyDescriptor;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.RecordComponent;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.*;

/**
 * This class allows a {@link ResultSet} to be easily processed into bean
 * instance.
 * <p>Multiple instances can be collected into a list when processing an
 * entire {@link ResultSet}, or as a single bean instance can be retrieved for
 * one row of a {@link ResultSet}. The default behavior is to not collect
 * instances.
 * <p>The bean class can also be a record, whose components are filled from
 * the columns with their names. A component without a column, or whose
 * column is {@code null}, gets {@code null}, an empty {@code Optional}, or the
 * default value of its type when it's a primitive one.
 *
 * @author JR Boyens (jboyens[remove] at uwyn dot com)
 * @author Geert Bevin (gbevin[remove] at uwyn dot com)
 * @since 1.0
 */
public class DbBeanFetcher<BeanType> extends DbRowProcessor {
    private Datasource datasource_ = null;
    private Class<BeanType> beanClass_ = null;
    private BeanType lastBeanInstance_ = null;
    private final HashMap<String, PropertyDescriptor> beanProperties_ = new HashMap<>();
    private final HashMap<String, String> columnAliases_ = new HashMap<>();
    private final HashMap<String, Integer> recordComponents_ = new HashMap<>();
    private List<Class<?>> recordTypes_ = null;
    private Constructor<BeanType> recordConstructor_ = null;
    private Set<String> optionalWrapProperties_ = null;
    private ArrayList<BeanType> collectedInstances_ = null;

    /**
     * Create a new DbBeanFetcher
     *
     * @param datasource the datasource to be used
     * @param beanClass  the type of bean that will be handled
     * @throws BeanException thrown if there is an error getting
     *                       information about the bean via the beanClass
     * @since 1.0
     */
    public DbBeanFetcher(Datasource datasource, Class<BeanType> beanClass)
    throws BeanException {
        this(datasource, beanClass, false);
    }

    /**
     * Create a new DbBeanFetcher
     *
     * @param datasource       the datasource to be used
     * @param beanClass        the type of bean that will be handled
     * @param collectInstances {@code true} if the fetcher should
     *                         collect the bean instances; {@code false} if otherwise
     * @throws BeanException thrown if there is an error getting
     *                       information about the bean via the beanClass
     * @since 1.0
     */

    public DbBeanFetcher(Datasource datasource, Class<BeanType> beanClass, boolean collectInstances)
    throws BeanException {
        if (null == datasource) throw new IllegalArgumentException("datasource can't be null.");
        if (null == beanClass) throw new IllegalArgumentException("beanClass can't be null.");

        BeanInfo bean_info = null;

        datasource_ = datasource;
        beanClass_ = beanClass;
        try {
            bean_info = BeanUtils.getBeanInfo(beanClass);
        } catch (BeanUtilsException e) {
            throw new BeanException("Couldn't introspect the bean with class '" + beanClass_.getName() + "'.", beanClass, e);
        }
        // a record is filled through its components, whatever getters it has
        var bean_properties = beanClass.isRecord() ? new PropertyDescriptor[0] : bean_info.getPropertyDescriptors();
        for (var bean_property : bean_properties) {
            var property_key = bean_property.getName().toLowerCase();
            beanProperties_.put(property_key, bean_property);

            // determine up front which setters expect their values wrapped in
            // an Optional, so that rows populate without any per-column checks
            // when the bean doesn't use Optional
            var write_method = bean_property.getWriteMethod();
            if (write_method != null &&
                write_method.getParameterCount() == 1 &&
                write_method.getParameterTypes()[0] == Optional.class) {
                if (null == optionalWrapProperties_) {
                    optionalWrapProperties_ = new HashSet<>();
                }
                optionalWrapProperties_.add(property_key);
            }
        }

        if (beanClass.isRecord()) {
            var components = beanClass.getRecordComponents();
            recordTypes_ = List.copyOf(BeanUtils.getRecordTypes(beanClass).values());
            for (var i = 0; i < components.length; i++) {
                recordComponents_.put(components[i].getName().toLowerCase(), i);
            }
            try {
                recordConstructor_ = beanClass.getDeclaredConstructor(Arrays.stream(components).map(RecordComponent::getType).toArray(Class[]::new));
                recordConstructor_.trySetAccessible();
            } catch (NoSuchMethodException e) {
                throw new BeanException("Couldn't find the constructor of the record with class '" + beanClass.getName() + "'.", beanClass, e);
            }
        }

        // map explicitly constrained column names back to their properties,
        // so that columns whose name can't be expressed as a property name
        // are populated too
        var constrained = ConstrainedUtils.getConstrainedInstance(beanClass);
        if (constrained != null) {
            for (var property : constrained.getConstrainedProperties()) {
                if (property.hasColumnName()) {
                    var column_alias = StringUtils.stripColumnQuotes(property.getColumnName()).toLowerCase();
                    var property_key = property.getPropertyName().toLowerCase();
                    if (columnAliases_.putIfAbsent(column_alias, property_key) != null) {
                        throw new BeanException("The column name '" + property.getColumnName() + "' is mapped by multiple properties of bean class '" + beanClass.getName() + "'.", beanClass);
                    }
                }
            }
        }

        if (collectInstances) {
            collectedInstances_ = new ArrayList<>();
        }

        assert datasource_ != null;
        assert beanClass_ != null;
        assert null == lastBeanInstance_;
    }


    /**
     * Process a ResultSet row into a bean. Call this method on a {@link
     * ResultSet} and the resulting bean will be stored and be accessible
     * via {@link #getBeanInstance()}
     *
     * @param resultSet the {@link ResultSet} from which to process the
     *                  row
     * @return {@code true} if a bean instance was retrieved; or
     * <p>{@code false} if otherwise
     * @throws SQLException thrown when there is a problem processing
     *                      the row
     */
    public boolean processRow(ResultSet resultSet)
    throws SQLException {
        if (null == resultSet) throw new IllegalArgumentException("resultSet can't be null.");

        BeanType instance = null;
        var record_values = null == recordConstructor_ ? null : recordValues();
        try {
            if (null == record_values) {
                instance = beanClass_.getDeclaredConstructor().newInstance();
            }
        } catch (InvocationTargetException | InstantiationException e) {
            var e2 = new SQLException("Can't instantiate a bean with class '" + beanClass_.getName() + "' : " + e.getMessage());
            e2.initCause(e);
            throw e2;
        } catch (IllegalAccessException e) {
            var e2 = new SQLException("No permission to instantiate a bean with class '" + beanClass_.getName() + "' : " + e.getMessage());
            e2.initCause(e);
            throw e2;
        } catch (NoSuchMethodException e) {
            var e2 = new SQLException("No default constructor to instantiate a bean with class '" + beanClass_.getName() + "' : " + e.getMessage());
            e2.initCause(e);
            throw e2;
        }

        var meta = resultSet.getMetaData();

        String column_name;
        String column_label;

        // keep track of the columns that have been set as a bean property,
        // to prevent later results from overwriting earlier ones
        var processed_columns = new HashSet<String>();

        // go over all the columns and try to set them as bean properties
        for (var i = 1; i <= meta.getColumnCount(); i++) {
            column_name = meta.getColumnName(i).toLowerCase();
            column_label = meta.getColumnLabel(i).toLowerCase();
            // translate explicitly mapped column names to their properties
            column_name = columnAliases_.getOrDefault(column_name, column_name);
            column_label = columnAliases_.getOrDefault(column_label, column_label);
            if (hasProperty(column_name) && !processed_columns.contains(column_name)) {
                processed_columns.add(column_name);
                populateBeanProperty(instance, record_values, column_name, meta, resultSet, i);
            } else if (hasProperty(column_label) && !processed_columns.contains(column_label)) {
                processed_columns.add(column_label);
                populateBeanProperty(instance, record_values, column_label, meta, resultSet, i);
            }
        }

        if (record_values != null) {
            try {
                instance = recordConstructor_.newInstance(record_values);
            } catch (InvocationTargetException e) {
                throw new SQLException("The constructor of the record with class '" + beanClass_.getName() + "' has thrown an exception : " + e.getTargetException().getMessage(), e);
            } catch (ReflectiveOperationException | IllegalArgumentException e) {
                throw new SQLException("Can't instantiate a record with class '" + beanClass_.getName() + "' : " + e.getMessage(), e);
            }
        }

        lastBeanInstance_ = instance;

        if (collectedInstances_ != null) {
            collectedInstances_.add(instance);
        }

        return gotBeanInstance(instance);

    }

    private boolean hasProperty(String name) {
        return beanProperties_.containsKey(name) || recordComponents_.containsKey(name);
    }

    // what the components have that no column provides a value for
    private Object[] recordValues() {
        var types = recordConstructor_.getParameterTypes();
        var values = new Object[types.length];
        for (var i = 0; i < types.length; i++) {
            values[i] = types[i] == Optional.class ? Optional.empty() : types[i].isPrimitive() ? Convert.getDefaultValue(types[i]) : null;
        }
        return values;
    }

    private void populateBeanProperty(BeanType instance, Object[] recordValues, String propertyName, ResultSetMetaData meta, ResultSet resultSet, int columnIndex)
    throws SQLException {
        var property = beanProperties_.get(propertyName);
        var component = recordComponents_.get(propertyName);
        var write_method = null == component ? property.getWriteMethod() : null;
        var property_name = null == component ? property.getName() : propertyName;
        var property_type = null == component ? property.getPropertyType() : recordTypes_.get(component);
        if (write_method != null || component != null) {
            var method_name = null == write_method ? propertyName : write_method.getName();
            try {
                var column_type = meta.getColumnType(columnIndex);
                Object typed_object;
                try {
                    typed_object = datasource_.getSqlConversion().getTypedObject(resultSet, columnIndex, column_type, property_type);
                } catch (DatabaseException e) {
                    var e2 = new SQLException("Data conversion error while obtaining the typed object.");
                    e2.initCause(e);
                    throw e2;
                }

                // the sql conversion couldn't create a typed value, while a
                // null byte[] is already final and Derby can't read its
                // column a second time
                if (null == typed_object && property_type != byte[].class) {
                    // check if the object returned by the result set is of the same type hierarchy as the property type
                    var column_value = resultSet.getObject(columnIndex);
                    if (column_value != null &&
                        property_type.isAssignableFrom(column_value.getClass())) {
                        typed_object = column_value;
                    }
                    // otherwise try to call the property type's constructor with a string argument
                    else {
                        var column_string_value = resultSet.getString(columnIndex);
                        if (column_string_value != null) {
                            Constructor<?> constructor;
                            try {
                                constructor = property_type.getConstructor(String.class);
                            } catch (NoSuchMethodException ignored) {
                                // couldn't find a string argument constructor
                                constructor = null;
                            }

                            if (constructor != null) {
                                try {
                                    typed_object = constructor.newInstance((Object[]) new String[]{column_string_value});
                                } catch (SecurityException e) {
                                    throw new SQLException("No permission to obtain the String constructor of the property with name '" + property_name + "' and class '" + property_type.getName() + "' of the bean with class '" + beanClass_.getName() + "'.", e);
                                } catch (InstantiationException e) {
                                    throw new SQLException("Can't instantiate a new instance of the property with name '" + property_name + "' and class '" + property_type.getName() + "' of the bean with class '" + beanClass_.getName() + "'.", e);
                                }
                            } else {
                                try {
                                    typed_object = Convert.toType(column_string_value, property_type);
                                } catch (ConversionException e) {
                                    throw new SQLException("Unable to convert '" + column_string_value + "' nor could find a String constructor for the property with name '" + property_name + "' and class '" + property_type.getName() + "' of the bean with class '" + beanClass_.getName() + "'.", e);
                                }
                            }
                        }
                    }
                }

                // if the typed object isn't null, set the value
                if (typed_object != null) {
                    if (component != null) {
                        recordValues[component] = recordConstructor_.getParameterTypes()[component] == Optional.class ? Optional.of(typed_object) : typed_object;
                    } else if (optionalWrapProperties_ != null &&
                        optionalWrapProperties_.contains(propertyName)) {
                        write_method.invoke(instance, Optional.ofNullable(typed_object));
                    } else {
                        write_method.invoke(instance, typed_object);
                    }
                }
            } catch (IllegalAccessException e) {
                throw new SQLException("No permission to invoke the '" + method_name + "' method on the bean with class '" + beanClass_.getName() + "'.", e);
            } catch (IllegalArgumentException e) {
                throw new SQLException("Invalid arguments while invoking the '" + method_name + "' method on the bean with class '" + beanClass_.getName() + "'.", e);
            } catch (InvocationTargetException e) {
                throw new SQLException("The '" + method_name + "' method of the bean with class '" + beanClass_.getName() + "' has thrown an exception", e);
            } catch (SQLException e) {
                throw new SQLException("SQLException while invoking the '" + method_name + "' method of the bean with class '" + beanClass_.getName() + "'", e);
            }
        }
    }

    /**
     * Hook method that can be overloaded to receive new bean instances as
     * they are retrieved, without relying on the internal collection into
     * a list.
     *
     * @param instance the received bean instance
     * @return {@code true} if the bean fetcher should continue to
     * retrieve the next bean; or
     * <p>{@code false} if the retrieval should stop after this bean
     * @since 1.0
     */
    public boolean gotBeanInstance(BeanType instance) {
        return true;
    }

    /**
     * Get the last processed bean instance
     *
     * @return the last processed bean instance
     * @since 1.0
     */
    public BeanType getBeanInstance() {
        return lastBeanInstance_;
    }

    /**
     * Get the collected bean instances
     *
     * @return the collected bean instances
     * @since 1.0
     */
    public List<BeanType> getCollectedInstances() {
        return collectedInstances_;
    }
}
