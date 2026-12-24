/*
 * Copyright 2001-2023 Geert Bevin (gbevin[remove] at uwyn dot com)
 * Licensed under the Apache License, Version 2.0 (the "License")
 */
package rife.tools;

import java.sql.Time;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;

import rife.config.RifeConfig;
import rife.engine.UploadedFile;
import rife.tools.exceptions.BeanUtilsException;
import rife.tools.exceptions.ConversionException;
import rife.tools.exceptions.FileUtilsErrorException;
import rife.validation.*;

import java.awt.Image;
import java.beans.BeanDescriptor;
import java.beans.BeanInfo;
import java.beans.EventSetDescriptor;
import java.beans.IndexedPropertyDescriptor;
import java.beans.IntrospectionException;
import java.beans.Introspector;
import java.beans.MethodDescriptor;
import java.beans.PropertyDescriptor;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.InputStream;
import java.lang.reflect.Array;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.text.DateFormat;
import java.text.DecimalFormat;
import java.text.Format;
import java.text.ParseException;
import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.concurrent.ConcurrentHashMap;

import static rife.tools.BeanUtils.Accessors.*;

/**
 * Utility class providing methods for working with Java beans.
 * <p>Since 1.10, bean properties can use {@code Optional} getters. Their
 * values will be unwrapped when they're read, an empty {@code Optional}
 * means the same as {@code null}, and the type of such a
 * property is the {@code Optional}'s value type. Since the standard
 * JavaBeans introspector drops a plain-typed setter that sits next to an
 * {@code Optional} getter, RIFE2 pairs them up again so that the property
 * simply behaves like a regular read-write property. A setter that declares
 * an {@code Optional} parameter will receive its values wrapped.
 *
 * @author Geert Bevin (gbevin[remove] at uwyn dot com)
 * @since 1.0
 */
public final class BeanUtils {
    /**
     * Enum used to specify which accessors to consider when retrieving a bean's properties.
     *
     * @since 1.0
     */
    public enum Accessors {
        GETTERS,
        SETTERS,
        GETTERS_SETTERS
    }

    private BeanUtils() {
        // no-op
    }

    private static final ConcurrentHashMap<Class<?>, BeanInfo> BEAN_INFO_CACHE = new ConcurrentHashMap<>();

    private static Object unwrapOptional(Object value) {
        if (value instanceof Optional<?> optional) {
            return optional.orElse(null);
        }
        return value;
    }

    // only unwrap what is declared as Optional so that a value that merely
    // happens to be one passes through untouched
    private static Object readPropertyValue(Method read, Object bean)
    throws IllegalAccessException, InvocationTargetException {
        var value = read.invoke(bean, (Object[]) null);
        if (read.getReturnType() == Optional.class) {
            return unwrapOptional(value);
        }
        return value;
    }

    private static final Map<Class<?>, Class<?>> BOXED_TYPES = Map.of(
        boolean.class, Boolean.class,
        byte.class, Byte.class,
        char.class, Character.class,
        short.class, Short.class,
        int.class, Integer.class,
        long.class, Long.class,
        float.class, Float.class,
        double.class, Double.class);

    private static Class<?> optionalValueType(Class<?> beanClass, Type genericType) {
        if (genericType instanceof ParameterizedType parameterized) {
            return erasedType(beanClass, parameterized.getActualTypeArguments()[0]);
        }
        return Object.class;
    }

    private static Class<?> erasedType(Class<?> beanClass, Type type) {
        return ClassUtils.erasedType(beanClass, type);
    }

    // enhanced descriptors already report their effective type, while the
    // fallbacks also cover raw descriptors that were built outside getBeanInfo
    private static Class<?> getEffectivePropertyType(Class<?> beanClass, PropertyDescriptor property) {
        if (property instanceof OptionalPropertyDescriptor) {
            return property.getPropertyType();
        }

        var read = property.getReadMethod();
        if (read != null) {
            if (read.getReturnType() == Optional.class) {
                return optionalValueType(beanClass, read.getGenericReturnType());
            }
            return read.getReturnType();
        }

        var write = property.getWriteMethod();
        if (write != null) {
            if (write.getParameterTypes()[0] == Optional.class) {
                return optionalValueType(beanClass, write.getGenericParameterTypes()[0]);
            }
            return write.getParameterTypes()[0];
        }

        return property.getPropertyType();
    }

    // the JavaBeans introspector refuses to pair a getter and a setter whose
    // types don't line up, so the plain-typed setter next to an Optional
    // getter is silently dropped and this recovers it by applying the same
    // rules as the introspector
    private static Method findSupplementalSetter(Class<?> beanClass, Method read) {
        if (!read.getName().startsWith("get") ||
            read.getName().length() <= 3) {
            return null;
        }

        var write_type = optionalValueType(beanClass, read.getGenericReturnType());
        var setter_name = "set" + read.getName().substring(3);
        Method primitive_counterpart = null;
        var candidates = new ArrayList<Method>();
        for (var candidate : beanClass.getMethods()) {
            if (!candidate.getName().equals(setter_name) ||
                candidate.getParameterCount() != 1 ||
                candidate.getReturnType() != void.class ||
                Modifier.isStatic(candidate.getModifiers()) ||
                !notValidationMethod(candidate)) {
                continue;
            }

            // reflection unboxes at invocation time, so primitives compare
            // through their boxed equivalents
            var declared = erasedType(beanClass, candidate.getGenericParameterTypes()[0]);
            if (declared == write_type) {
                // its signature is unique and it preserves the null that an
                // empty Optional carries
                return candidate;
            }
            var parameter = BOXED_TYPES.getOrDefault(declared, declared);
            if (parameter == write_type) {
                // the primitive counterpart is exact after boxing, but can't
                // receive null, so it only wins over mere subtypes
                primitive_counterpart = candidate;
            } else if (write_type.isAssignableFrom(parameter)) {
                candidates.add(candidate);
            }
        }
        if (primitive_counterpart != null) {
            return primitive_counterpart;
        }

        // the stable order makes incomparable overloads resolve
        // deterministically, and for the same resolved type the boxed
        // declaration sorts first and wins since it can carry the null of
        // an empty Optional
        candidates.sort(Comparator
            .comparing((Method candidate) -> resolvedSetterParameter(beanClass, candidate).getName())
            .thenComparing(candidate -> candidate.getParameterTypes()[0].isPrimitive())
            .thenComparing(candidate -> candidate.getParameterTypes()[0].getName()));
        Method setter = null;
        for (var candidate : candidates) {
            var parameter = resolvedSetterParameter(beanClass, candidate);
            if (write_type.isAssignableFrom(parameter) &&
                (setter == null || parameter != write_type)) {
                setter = candidate;
                write_type = parameter;
            }
        }
        return setter;
    }

    private static Class<?> resolvedSetterParameter(Class<?> beanClass, Method candidate) {
        var parameter = erasedType(beanClass, candidate.getGenericParameterTypes()[0]);
        return BOXED_TYPES.getOrDefault(parameter, parameter);
    }

    private static void invokeWriteMethod(Method writeMethod, Object bean, Object value)
    throws IllegalAccessException, InvocationTargetException {
        if (writeMethod.getParameterTypes()[0] == Optional.class &&
            !(value instanceof Optional)) {
            value = Optional.ofNullable(value);
        }
        writeMethod.invoke(bean, value);
    }

    /**
     * Gets the BeanInfo for the specified beanClass.
     * <p>The property descriptors describe {@code Optional} properties
     * directly, which means that
     * {@link PropertyDescriptor#getPropertyType()} will return the
     * {@code Optional}'s value type and that
     * {@link PropertyDescriptor#getWriteMethod()} will return the
     * plain-typed setter that the standard introspector dropped. This also
     * applies to properties that only have an {@code Optional} setter.
     *
     * @param beanClass The Class to get the BeanInfo for.
     * @return The BeanInfo for the specified beanClass.
     * @throws BeanUtilsException If an error occurs while introspecting the bean.
     * @since 1.0
     */
    public static BeanInfo getBeanInfo(Class<?> beanClass)
    throws BeanUtilsException {
        try {
            return BEAN_INFO_CACHE.computeIfAbsent(beanClass, k -> {
                try {
                    return enhanceBeanInfo(Introspector.getBeanInfo(beanClass), beanClass);
                } catch (IntrospectionException e) {
                    throw new InnerClassException(e);
                }
            });
        } catch (InnerClassException e) {
            throw new BeanUtilsException("Couldn't introspect the bean.", beanClass, e.getCause());
        }
    }

    // enhances the standard BeanInfo so that Optional properties describe
    // themselves and everything that consumes the descriptors afterwards is
    // correct without any Optional-specific handling
    private static BeanInfo enhanceBeanInfo(BeanInfo info, Class<?> beanClass)
    throws IntrospectionException {
        var descriptors = info.getPropertyDescriptors();
        if (null == descriptors) {
            return info;
        }

        PropertyDescriptor[] enhanced = null;
        for (var i = 0; i < descriptors.length; i++) {
            var descriptor = descriptors[i];
            if (descriptor instanceof IndexedPropertyDescriptor) {
                continue;
            }
            var read = descriptor.getReadMethod();
            var write = descriptor.getWriteMethod();
            if ((read != null && read.getReturnType() == Optional.class) ||
                (read == null && write != null && write.getParameterTypes()[0] == Optional.class)) {
                if (null == enhanced) {
                    // never mutate the array of the introspector's shared BeanInfo
                    enhanced = descriptors.clone();
                }
                enhanced[i] = new OptionalPropertyDescriptor(beanClass, descriptor);
            }
        }

        if (null == enhanced) {
            return info;
        }
        return new EnhancedBeanInfo(info, enhanced);
    }

    private static final ConcurrentHashMap<Class<?>, Map<String, Class<?>>> RECORD_TYPES_CACHE = new ConcurrentHashMap<>();

    /**
     * Gets the types of the components of a record, in their order.
     * <p>The type of an {@code Optional} component is the type of the value
     * that it holds. The getters that a record has beside its components
     * aren't part of this, those are what {@link #getBeanInfo} describes.
     *
     * @param recordClass the class of the record
     * @return the types of the components by their names
     * @see #getRecordValues
     * @since 1.11.0
     */
    public static Map<String, Class<?>> getRecordTypes(Class<?> recordClass) {
        if (null == recordClass) throw new IllegalArgumentException("recordClass can't be null.");
        if (!recordClass.isRecord()) throw new IllegalArgumentException("recordClass should be the class of a record.");

        return RECORD_TYPES_CACHE.computeIfAbsent(recordClass, k -> {
            var types = new LinkedHashMap<String, Class<?>>();
            for (var component : recordClass.getRecordComponents()) {
                types.put(component.getName(), component.getType() == Optional.class ? optionalValueType(recordClass, component.getGenericType()) : component.getType());
            }
            return Collections.unmodifiableMap(types);
        });
    }

    /**
     * Gets the values of the components of a record, in their order.
     * <p>The value of an {@code Optional} component is what it holds, or
     * {@code null} when it's empty.
     *
     * @param record the record to get the values from
     * @return the values of the components by their names
     * @throws BeanUtilsException if an error occurs while reading a component
     * @see #getRecordTypes
     * @since 1.11.0
     */
    public static Map<String, Object> getRecordValues(Record record)
    throws BeanUtilsException {
        if (null == record) throw new IllegalArgumentException("record can't be null.");

        var values = new LinkedHashMap<String, Object>();
        for (var component : record.getClass().getRecordComponents()) {
            var accessor = component.getAccessor();
            // a record is often private to the class that uses it
            accessor.trySetAccessible();
            try {
                values.put(component.getName(), readPropertyValue(accessor, record));
            } catch (IllegalAccessException e) {
                throw new BeanUtilsException("No permission to read the component '" + component.getName() + "' of the record.", record.getClass(), e);
            } catch (InvocationTargetException e) {
                throw new BeanUtilsException("Reading the component '" + component.getName() + "' of the record has thrown an exception.", record.getClass(), e.getTargetException());
            }
        }
        return values;
    }

    private static final class OptionalPropertyDescriptor extends PropertyDescriptor {
        private final Method writeMethod_;
        private final Class<?> propertyType_;

        // the introspector refuses a write method whose type differs from the
        // getter's, so the descriptor is constructed with the getter alone and
        // provides the write method and property type through the overrides
        private OptionalPropertyDescriptor(Class<?> beanClass, PropertyDescriptor descriptor)
        throws IntrospectionException {
            super(descriptor.getName(), descriptor.getReadMethod(),
                  descriptor.getReadMethod() == null ? descriptor.getWriteMethod() : null);

            var read = descriptor.getReadMethod();
            if (read != null) {
                // prefer a plain-typed setter even when an Optional-typed one
                // is paired, so that the write method accepts the property's
                // effective type directly whenever the bean makes that possible
                var write = findSupplementalSetter(beanClass, read);
                if (null == write) {
                    write = descriptor.getWriteMethod();
                }
                writeMethod_ = write;
                propertyType_ = optionalValueType(beanClass, read.getGenericReturnType());
            } else {
                writeMethod_ = descriptor.getWriteMethod();
                propertyType_ = optionalValueType(beanClass, writeMethod_.getGenericParameterTypes()[0]);
            }

            setBound(descriptor.isBound());
            setConstrained(descriptor.isConstrained());
            setPropertyEditorClass(descriptor.getPropertyEditorClass());
            setDisplayName(descriptor.getDisplayName());
            setExpert(descriptor.isExpert());
            setHidden(descriptor.isHidden());
            setPreferred(descriptor.isPreferred());
            setShortDescription(descriptor.getShortDescription());
            var attributes = descriptor.attributeNames();
            while (attributes.hasMoreElements()) {
                var attribute = attributes.nextElement();
                setValue(attribute, descriptor.getValue(attribute));
            }
        }

        public synchronized Method getWriteMethod() {
            return writeMethod_;
        }

        public synchronized Class<?> getPropertyType() {
            return propertyType_;
        }
    }

    private record EnhancedBeanInfo(BeanInfo origin, PropertyDescriptor[] descriptors) implements BeanInfo {
        public BeanDescriptor getBeanDescriptor() { return origin.getBeanDescriptor(); }
        public EventSetDescriptor[] getEventSetDescriptors() { return origin.getEventSetDescriptors(); }
        public int getDefaultEventIndex() { return origin.getDefaultEventIndex(); }
        public PropertyDescriptor[] getPropertyDescriptors() { return descriptors; }
        public int getDefaultPropertyIndex() { return origin.getDefaultPropertyIndex(); }
        public MethodDescriptor[] getMethodDescriptors() { return origin.getMethodDescriptors(); }
        public BeanInfo[] getAdditionalBeanInfo() { return origin.getAdditionalBeanInfo(); }
        public Image getIcon(int iconKind) { return origin.getIcon(iconKind); }
    }

    private static boolean notValidationMethod(Method method) {
        return !method.getDeclaringClass().getPackageName().equals(MetaData.class.getPackageName());
    }

    /**
     * Validates the specified property using the given parameters.
     *
     * @param accessor           The Accessors to use when validating the property.
     * @param property           The PropertyDescriptor to validate.
     * @param includedProperties The properties that should be included.
     * @param excludedProperties The properties that should be excluded.
     * @param prefix             The prefix to apply to the property name.
     * @return The name of the property if it's valid and should be included, null otherwise.
     * @since 1.0
     */
    private static String validateProperty(Accessors accessor, PropertyDescriptor property, Collection<String> includedProperties, Collection<String> excludedProperties, String prefix) {
        String name = null;

        // only take properties into account that have both read and write accessors
        if ((GETTERS == accessor && property.getReadMethod() != null && notValidationMethod(property.getReadMethod())) ||
            (SETTERS == accessor && property.getWriteMethod() != null && notValidationMethod(property.getWriteMethod())) ||
            (GETTERS_SETTERS == accessor && property.getReadMethod() != null && notValidationMethod(property.getReadMethod()) && property.getWriteMethod() != null && notValidationMethod(property.getWriteMethod()))) {
            name = property.getName();

            // don't take the class and the metaClass property into account
            if (name.equals("class") ||
                name.equals("metaClass")) {
                return null;
            }

            // apply the prefix if it was provided
            if (prefix != null) {
                name = prefix + name;
            }

            // check if the property isn't explicitly included or if it should be excluded before adding it
            if ((null == includedProperties || includedProperties.contains(name)) &&
                (null == excludedProperties || !excludedProperties.contains(name))) {
                return name;
            }
        }
        return null;
    }

    /**
     * Gets the names of the properties of the specified beanClass that have both read and write accessors.
     *
     * @param beanClass          The Class to get the property names for.
     * @param includedProperties The properties that should be included.
     * @param excludedProperties The properties that should be excluded.
     * @param prefix             The prefix to apply to the property name.
     * @return A set containing the names of the properties.
     * @throws BeanUtilsException If an error occurs while introspecting the bean.
     * @since 1.0
     */
    public static Set<String> getPropertyNames(Class beanClass, String[] includedProperties, String[] excludedProperties, String prefix)
    throws BeanUtilsException {
        return getPropertyNames(GETTERS_SETTERS, beanClass, includedProperties, excludedProperties, prefix);
    }

    /**
     * Gets the names of the properties of the specified beanClass that have the specified accessors.
     *
     * @param accessors          The Accessors to use when retrieving the property names.
     * @param beanClass          The Class to get the property names for.
     * @param includedProperties The properties that should be included.
     * @param excludedProperties The properties that should be excluded.
     * @param prefix             The prefix to apply to the property name.
     * @return A set containing the names of the properties.
     * @throws BeanUtilsException If an error occurs while introspecting the bean.
     * @since 1.0
     */
    public static Set<String> getPropertyNames(Accessors accessors, Class beanClass, String[] includedProperties, String[] excludedProperties, String prefix)
    throws BeanUtilsException {
        if (null == beanClass) return Collections.emptySet();

        final var property_names = new LinkedHashSet<String>();

        processProperties(accessors, beanClass, includedProperties, excludedProperties, prefix, (name, descriptor) -> {
            property_names.add(name);

            return true;
        });

        return property_names;
    }

    /**
     * Processes the properties of a given bean class with provided accessors, including and excluding properties,
     * using the given prefix and calling the provided BeanPropertyProcessor with each valid property.
     *
     * @param beanClass          The class of the bean to process.
     * @param includedProperties An array of property names to include, or null if all properties should be included.
     * @param excludedProperties An array of property names to exclude, or null if no properties should be excluded.
     * @param prefix             A string to prepend to each property name when processing.
     * @param processor          The BeanPropertyProcessor to call for each valid property.
     * @throws BeanUtilsException If an error occurs while processing the properties, such as an invalid property name or an error invoking a property method.
     * @since 1.0
     */
    public static void processProperties(Class beanClass, String[] includedProperties, String[] excludedProperties, String prefix, BeanPropertyProcessor processor)
    throws BeanUtilsException {
        processProperties(GETTERS_SETTERS, beanClass, includedProperties, excludedProperties, prefix, processor);
    }

    /**
     * Processes the properties of a given bean class with the provided accessors, including and excluding properties,
     * using the given prefix and calling the provided BeanPropertyProcessor with each valid property.
     *
     * @param accessors          The Accessors to use when processing properties (either GETTERS_SETTERS or FIELDS).
     * @param beanClass          The class of the bean to process.
     * @param includedProperties An array of property names to include, or null if all properties should be included.
     * @param excludedProperties An array of property names to exclude, or null if no properties should be excluded.
     * @param prefix             A string to prepend to each property name when processing.
     * @param processor          The BeanPropertyProcessor to call for each valid property.
     * @throws BeanUtilsException If an error occurs while processing the properties, such as an invalid property name or an error invoking a property method.
     * @since 1.0
     */
    public static void processProperties(Accessors accessors, Class beanClass, String[] includedProperties, String[] excludedProperties, String prefix, BeanPropertyProcessor processor)
    throws BeanUtilsException {
        if (null == beanClass) return;
        if (null == processor) return;

        // obtain the BeanInfo class
        var bean_info = getBeanInfo(beanClass);

        // process the properties of the bean
        var bean_properties = bean_info.getPropertyDescriptors();
        if (bean_properties.length > 0) {
            String property_name = null;
            Collection<String> included_properties = null;
            Collection<String> excluded_properties = null;
            if (null != includedProperties &&
                includedProperties.length > 0) {
                included_properties = new ArrayList<>(Arrays.asList(includedProperties));
            }
            if (null != excludedProperties &&
                excludedProperties.length > 0) {
                excluded_properties = new ArrayList<>(Arrays.asList(excludedProperties));
            }

            // iterate over the properties of the bean
            for (var bean_property : bean_properties) {
                property_name = validateProperty(accessors, bean_property, included_properties, excluded_properties, prefix);

                // process the property if it was valid
                if (property_name != null) {
                    try {
                        if (!processor.gotProperty(property_name, bean_property)) {
                            break;
                        }
                    } catch (IllegalAccessException e) {
                        throw new BeanUtilsException("No permission to invoke a method of the property '" + property_name + "' of the bean.", beanClass, e);
                    } catch (IllegalArgumentException e) {
                        throw new BeanUtilsException("Invalid arguments while invoking a method of the property '" + property_name + "' on the bean.", beanClass, e);
                    } catch (InvocationTargetException e) {
                        throw new BeanUtilsException("A method of the property '" + property_name + "' of the bean has thrown an exception.", beanClass, e.getTargetException());
                    }
                }
            }
        }
    }

    /**
     * Processes the property values of a bean based on the provided parameters.
     *
     * @param bean               the bean whose properties will be processed
     * @param includedProperties an array of property names to include in the processing
     * @param excludedProperties an array of property names to exclude from the processing
     * @param prefix             a prefix to add to all processed property names
     * @param processor          a processor function that will handle each property value
     * @throws BeanUtilsException if an error occurs during property processing
     * @since 1.0
     */
    public static void processPropertyValues(final Object bean, String[] includedProperties, String[] excludedProperties, String prefix, final BeanPropertyValueProcessor processor)
    throws BeanUtilsException {
        processPropertyValues(GETTERS_SETTERS, bean, includedProperties, excludedProperties, prefix, processor);
    }

    /**
     * Processes the property values of a bean based on the provided parameters, using the specified Accessors enum value.
     *
     * @param accessors          the Accessors enum value to use for getting property values
     * @param bean               the bean whose properties will be processed
     * @param includedProperties an array of property names to include in the processing
     * @param excludedProperties an array of property names to exclude from the processing
     * @param prefix             a prefix to add to all processed property names
     * @param processor          a processor function that will handle each property value
     * @throws BeanUtilsException if an error occurs during property processing
     * @since 1.0
     */
    public static void processPropertyValues(Accessors accessors, final Object bean, String[] includedProperties, String[] excludedProperties, String prefix, final BeanPropertyValueProcessor processor)
    throws BeanUtilsException {
        if (null == bean) return;
        if (bean instanceof Class)
            throw new IllegalArgumentException("bean should be a bean instance, not a bean class.");

        // check if the bean is constrained
        final var constrained = ConstrainedUtils.makeConstrainedInstance(bean);

        processProperties(accessors, bean.getClass(), includedProperties, excludedProperties, prefix, (name, descriptor) -> {
            // obtain the value of the property
            var property_read_method = descriptor.getReadMethod();
            if (property_read_method != null) {
                ConstrainedProperty constrained_property = null;

                // get the corresponding constrained property, if it exists
                if (constrained != null) {
                    constrained_property = constrained.getConstrainedProperty(descriptor.getName());
                }

                // handle the property value
                processor.gotProperty(name, descriptor, readPropertyValue(property_read_method, bean), constrained_property);
            }

            return true;
        });
    }

    /**
     * Counts the number of properties that match the given criteria for a specified bean class.
     *
     * @param beanClass          the bean class to examine
     * @param includedProperties an array of property names to include in the count
     * @param excludedProperties an array of property names to exclude from the count
     * @param prefix             a prefix to add to all property names being counted
     * @return the number of properties that match the given criteria
     * @throws BeanUtilsException if an error occurs during property counting
     * @since 1.0
     */
    public static int countProperties(Class beanClass, String[] includedProperties, String[] excludedProperties, String prefix)
    throws BeanUtilsException {
        return countProperties(GETTERS_SETTERS, beanClass, includedProperties, excludedProperties, prefix);
    }

    /**
     * Counts the number of properties that match the given criteria for a specified bean class, using the specified Accessors enum value.
     *
     * @param accessors          the Accessors enum value to use for getting property values
     * @param beanClass          the bean class to examine
     * @param includedProperties an array of property names to include in the count
     * @param excludedProperties an array of property names to exclude from the count
     * @param prefix             a prefix to add to all property names being counted
     * @return the number of properties that match the given criteria
     * @throws BeanUtilsException if an error occurs during property counting
     * @since 1.0
     */
    public static int countProperties(Accessors accessors, Class beanClass, String[] includedProperties, String[] excludedProperties, String prefix)
    throws BeanUtilsException {
        if (null == beanClass) return 0;

        final var result = new int[]{0};

        processProperties(accessors, beanClass, includedProperties, excludedProperties, prefix, (name, descriptor) -> {
            result[0]++;
            return true;
        });

        return result[0];
    }

    /**
     * Returns the value of the property with the given name from the specified bean.
     * Throws an exception if the property does not exist or is not readable.
     * <p>The value of an {@code Optional} getter will be unwrapped, so that
     * an empty {@code Optional} results in {@code null}.
     *
     * @param bean The bean instance to retrieve the property value from.
     * @param name The name of the property to retrieve.
     * @return The value of the property.
     * @throws BeanUtilsException If the bean is null, is a class and not an instance, or if the property does not exist or is not readable.
     * @since 1.0
     */
    public static Object getPropertyValue(Object bean, String name)
    throws BeanUtilsException {
        if (null == bean) throw new IllegalArgumentException("bean can't be null.");
        if (bean instanceof Class)
            throw new IllegalArgumentException("bean should be a bean instance, not a bean class.");
        if (null == name) throw new IllegalArgumentException("name can't be null.");
        if (name.isEmpty()) throw new IllegalArgumentException("name can't be empty.");

        // obtain the BeanInfo class
        Class bean_class = bean.getClass();
        var bean_info = getBeanInfo(bean_class);

        // process the properties of the bean
        var bean_properties = bean_info.getPropertyDescriptors();
        if (bean_properties.length > 0) {
            String property_name = null;
            Method property_read_method = null;

            // iterate over the properties of the bean
            for (var bean_property : bean_properties) {
                property_name = bean_property.getName();

                // process the property if it was valid
                if (property_name.equals(name)) {
                    // obtain the value of the property
                    property_read_method = bean_property.getReadMethod();
                    if (null == property_read_method) {
                        throw new BeanUtilsException("The bean '" + bean_class + "' doesn't contain a getter for property '" + name + "'", bean_class);
                    }

                    try {
                        return readPropertyValue(property_read_method, bean);
                    } catch (IllegalAccessException e) {
                        throw new BeanUtilsException("No permission to invoke the '" + property_read_method.getName() + "' method on the bean.", bean_class, e);
                    } catch (IllegalArgumentException e) {
                        throw new BeanUtilsException("Invalid arguments while invoking the '" + property_read_method.getName() + "' method on the bean.", bean_class, e);
                    } catch (InvocationTargetException e) {
                        throw new BeanUtilsException("The '" + property_read_method.getName() + "' method of the bean has thrown an exception.", bean_class, e.getTargetException());
                    }
                }
            }
        }

        throw new BeanUtilsException("The bean '" + bean_class + "' doesn't contain property '" + name + "'", bean_class);
    }

    /**
     * Sets the value of the property with the given name in the specified bean.
     * Throws an exception if the property does not exist or is not writable.
     * <p>When the property only has an {@code Optional} getter, the
     * plain-typed setter that RIFE2 pairs with it will be used, while a
     * setter that declares an {@code Optional} parameter will receive the
     * value wrapped.
     *
     * @param bean  The bean instance to set the property value on.
     * @param name  The name of the property to set.
     * @param value The value to set the property to.
     * @throws BeanUtilsException If the bean is null, is a class and not an instance, or if the property does not exist or is not writable.
     * @since 1.0
     */
    public static void setPropertyValue(Object bean, String name, Object value)
    throws BeanUtilsException {
        if (null == bean) throw new IllegalArgumentException("bean can't be null.");
        if (bean instanceof Class)
            throw new IllegalArgumentException("bean should be a bean instance, not a bean class.");
        if (null == name) throw new IllegalArgumentException("name can't be null.");
        if (name.isEmpty()) throw new IllegalArgumentException("name can't be empty.");

        // obtain the BeanInfo class
        Class bean_class = bean.getClass();
        var bean_info = getBeanInfo(bean_class);

        // process the properties of the bean
        var bean_properties = bean_info.getPropertyDescriptors();
        if (bean_properties.length > 0) {
            String property_name = null;
            Method property_write_method = null;

            // iterate over the properties of the bean
            for (var bean_property : bean_properties) {
                property_name = bean_property.getName();

                // process the property if it was valid
                if (property_name.equals(name)) {
                    // obtain the write method of the property, falling back to
                    // the recovered setter of an Optional getter, and wrapping
                    // the value when the setter declares an Optional parameter
                    property_write_method = bean_property.getWriteMethod();
                    if (null == property_write_method &&
                        !(bean_property instanceof OptionalPropertyDescriptor) &&
                        bean_property.getReadMethod() != null &&
                        bean_property.getReadMethod().getReturnType() == Optional.class) {
                        property_write_method = findSupplementalSetter(bean_class, bean_property.getReadMethod());
                    }
                    try {
                        invokeWriteMethod(property_write_method, bean, value);
                        return;
                    } catch (IllegalAccessException e) {
                        throw new BeanUtilsException("No permission to invoke the '" + property_write_method.getName() + "' method on the bean.", bean_class, e);
                    } catch (IllegalArgumentException e) {
                        throw new BeanUtilsException("Invalid arguments while invoking the '" + property_write_method.getName() + "' method on the bean.", bean_class, e);
                    } catch (InvocationTargetException e) {
                        throw new BeanUtilsException("The '" + property_write_method.getName() + "' method of the bean has thrown an exception.", bean_class, e.getTargetException());
                    }
                }
            }
        }

        throw new BeanUtilsException("The bean '" + bean_class + "' doesn't contain property '" + name + "'", bean_class);
    }

    /**
     * Returns the class of a property of a bean, given its name.
     * <p>The type of an {@code Optional} property is the type of the value
     * that the {@code Optional} holds, and not {@code Optional} itself.
     *
     * @param beanClass the class of the bean to search for the property
     * @param name      the name of the property to retrieve the type
     * @return the class of the property
     * @throws BeanUtilsException       if the bean doesn't contain the specified property
     * @throws IllegalArgumentException if the bean class or the name are null or empty
     * @since 1.0
     */
    public static Class getPropertyType(Class beanClass, String name)
    throws BeanUtilsException {
        if (null == beanClass) throw new IllegalArgumentException("beanClass can't be null.");
        if (null == name) throw new IllegalArgumentException("name can't be null.");
        if (name.isEmpty()) throw new IllegalArgumentException("name can't be empty.");

        // obtain the BeanInfo class
        var bean_info = getBeanInfo(beanClass);

        // process the properties of the bean
        var bean_properties = bean_info.getPropertyDescriptors();
        if (bean_properties.length > 0) {
            String property_name = null;

            // iterate over the properties of the bean
            for (var bean_property : bean_properties) {
                property_name = bean_property.getName();

                // process the property if it was valid
                if (property_name.equals(name)) {
                    return getEffectivePropertyType(beanClass, bean_property);
                }
            }
        }

        throw new BeanUtilsException("The bean '" + beanClass + "' doesn't contain property '" + name + "'", beanClass);
    }

    /**
     * Returns the values of the properties of a bean as a map, given an optional prefix and inclusive/exclusive property filters.
     *
     * @param bean               the bean to get the properties from
     * @param includedProperties an array of the property names to include in the result map
     * @param excludedProperties an array of the property names to exclude from the result map
     * @param prefix             an optional prefix to add to the property names in the result map
     * @return a map containing the property values of the bean
     * @throws BeanUtilsException if there was an error while retrieving the property values
     * @since 1.0
     */
    public static Map<String, Object> getPropertyValues(Object bean, String[] includedProperties, String[] excludedProperties, String prefix)
    throws BeanUtilsException {
        return getPropertyValues(GETTERS_SETTERS, bean, includedProperties, excludedProperties, prefix);
    }

    /**
     * Returns the values of the properties of a bean as a map, given an optional prefix and inclusive/exclusive property filters and a custom set of accessors.
     *
     * @param accessors          the Accessors object to use to retrieve the property values
     * @param bean               the bean to get the properties from
     * @param includedProperties an array of the property names to include in the result map
     * @param excludedProperties an array of the property names to exclude from the result map
     * @param prefix             an optional prefix to add to the property names in the result map
     * @return a map containing the property values of the bean
     * @throws BeanUtilsException if there was an error while retrieving the property values
     * @since 1.0
     */
    public static Map<String, Object> getPropertyValues(Accessors accessors, Object bean, String[] includedProperties, String[] excludedProperties, String prefix)
    throws BeanUtilsException {
        final var property_values = new LinkedHashMap<String, Object>();

        processPropertyValues(accessors, bean, includedProperties, excludedProperties, prefix, (name, descriptor, value, constrainedProperty) -> {
            // store the property value
            property_values.put(name, value);
        });

        return property_values;
    }

    /**
     * Formats a property value based on the given format from a constrained property.
     * <p>A {@code null} value simply results in {@code null} without the
     * format being used. Note that the values of {@code Optional}
     * properties have already been unwrapped when RIFE2 reads them.
     *
     * @param propertyValue       the value of the property to format
     * @param constrainedProperty the constrained property that contains formatting info
     * @return the formatted value of the property; or {@code null} when the
     * value is {@code null}
     * @since 1.0
     */
    public static String formatPropertyValue(Object propertyValue, ConstrainedProperty constrainedProperty) {
        if (null == propertyValue) {
            return null;
        }

        if (propertyValue instanceof String) {
            return (String) propertyValue;
        }

        Format format = null;

        if (constrainedProperty != null &&
            constrainedProperty.isFormatted()) {
            format = constrainedProperty.getFormat();
        }

        // a sql time is a date without a day, which the time format is what
        // reads it back through
        if (propertyValue instanceof LocalTime ||
            propertyValue instanceof Time) {
            if (format == null) {
                format = RifeConfig.tools().getConcisePreciseTimeFormat();
            }
            try {
                return format.format(Convert.toDate(propertyValue));
            } catch (ConversionException e) {
                throw new RuntimeException(e);
            }
        } else if (propertyValue instanceof Date ||
            propertyValue instanceof Instant ||
            propertyValue instanceof LocalDateTime ||
            propertyValue instanceof LocalDate) {
            if (format == null) {
                format = RifeConfig.tools().getConcisePreciseDateFormat();
            }
            try {
                return format.format(Convert.toDate(propertyValue));
            } catch (ConversionException e) {
                throw new RuntimeException(e);
            }
        } else {
            if (format != null) {
                return format.format(propertyValue);
            }
        }

        if (constrainedProperty != null &&
            constrainedProperty.isFormatted()) {
            format = constrainedProperty.getFormat();
            return format.format(propertyValue);
        }

        return Convert.toString(propertyValue);
    }

    /**
     * Indicates whether a property of this type is read back through the
     * format of its constraints when a form submits it.
     * <p>The other types are assigned straight from the submitted text, so
     * writing them through a format would produce something that can't be
     * read back as the value it was written from. The type of an array is
     * decided by the type it holds.
     *
     * @param type the type of the property
     * @return {@code true} when the format is used to read a value of this
     * type back; or
     * <p>{@code false} when the submitted text is assigned as it is
     * @see #formatPropertyValueForInput(Object, Class, ConstrainedProperty)
     * @since 1.10
     */
    public static boolean parsesWithFormat(Class type) {
        if (null == type) {
            return false;
        }

        if (type.isArray()) {
            return parsesWithFormat(type.getComponentType());
        }

        return type != String.class &&
               type != char.class && type != Character.class &&
               type != boolean.class && type != Boolean.class &&
               type != StringBuffer.class && type != StringBuilder.class &&
               !type.isEnum();
    }

    /**
     * Writes a value the way its form field has to submit it back.
     * <p>The types that are read back through the format of their
     * constraints are written with it, while the ones that are assigned
     * straight from the submitted text are written plainly.
     *
     * @param propertyValue       the value to write
     * @param type                the type of the property
     * @param constrainedProperty the constraints of the property, or
     *                            {@code null}
     * @return the value, written the way it's read back
     * @see #parsesWithFormat(Class)
     * @since 1.10
     */
    public static String formatPropertyValueForInput(Object propertyValue, Class type, ConstrainedProperty constrainedProperty) {
        return formatPropertyValue(propertyValue, parsesWithFormat(type) ? constrainedProperty : null);
    }

    private static final Map<Class<?>, long[]> WHOLE_BOUNDS = Map.of(
        byte.class, new long[]{Byte.MIN_VALUE, Byte.MAX_VALUE},
        short.class, new long[]{Short.MIN_VALUE, Short.MAX_VALUE},
        int.class, new long[]{Integer.MIN_VALUE, Integer.MAX_VALUE},
        long.class, new long[]{Long.MIN_VALUE, Long.MAX_VALUE});

    // a decimal format reads a double whatever it was told to read, and no
    // exact decimal can be made of one
    private static BigDecimal exactDecimal(Number number, String text)
    throws ParseException {
        if (number instanceof BigDecimal decimal) {
            return decimal;
        }
        if (!Double.isFinite(number.doubleValue())) {
            throw new ParseException(text, 0);
        }

        return new BigDecimal(number.toString());
    }

    // reads a decimal through a format, keeping the digits that arrived
    private static BigDecimal parseWholeDecimal(Format format, String text)
    throws ParseException {
        if (parseWholeText(decimalReading(format), text) instanceof Number number) {
            return exactDecimal(number, text);
        }

        throw new ParseException(text, 0);
    }

    // a format reads a number of whatever width it saw fit, and assigning
    // that to a property of another width wraps it around or cuts off its
    // fraction, so a number that doesn't fit is refused instead
    private static Object parseWholeNumber(Format format, String text, Class<?> type)
    throws ParseException {
        var bounds = WHOLE_BOUNDS.get(type);
        if (null == bounds) {
            return parseWholeText(format, text);
        }

        // the digits are read as they arrive, since a double rounds away the
        // fraction of a large number before it can be seen that the property
        // has nowhere to keep it
        var value = parseWholeText(decimalReading(format), text);
        if (!(value instanceof Number number)) {
            return value;
        }

        try {
            var whole = exactDecimal(number, text).toBigIntegerExact();
            if (whole.compareTo(BigInteger.valueOf(bounds[0])) < 0 ||
                whole.compareTo(BigInteger.valueOf(bounds[1])) > 0) {
                throw new ParseException(text, 0);
            }
        } catch (ArithmeticException e) {
            // it holds a fraction the property has nowhere to keep
            throw new ParseException(text, 0);
        }

        return value;
    }

    // a decimal format reads a number as a double unless it's told
    // otherwise, which loses the digits a double has no room for before the
    // decimal is made of it
    private static Format decimalReading(Format format) {
        if (format instanceof DecimalFormat decimal) {
            // the property's format also writes its values, so it isn't
            // there to read decimals with
            var reading = (DecimalFormat) decimal.clone();
            reading.setParseBigDecimal(true);
            return reading;
        }

        return format;
    }

    // parseObject is happy with whatever it could make of the start of the
    // text, which would store a value that the rest of the submission was
    // thrown away for
    private static Object parseWholeText(Format format, String text)
    throws ParseException {
        var position = new ParsePosition(0);
        var result = format.parseObject(text, position);
        if (null == result ||
            position.getIndex() != text.length()) {
            throw new ParseException(text, position.getErrorIndex() < 0 ? position.getIndex() : position.getErrorIndex());
        }
        return result;
    }

    /**
     * Reads the value that a form field submitted, without assigning it to a
     * property afterwards.
     * <p>The types that are read back through the format of their constraints
     * are read with it, while the other types are read from the submitted
     * text the same way they're converted anywhere else. Text that the format
     * can't read is read that plain way too, since the values a property is
     * constrained to aren't always written the way its format writes them.
     * The type of an array is decided by the type it holds, since a field
     * submits one value at a time.
     * <p><b>The result is whatever the reading produced, which isn't
     * necessarily an instance of {@code type}.</b> A {@code DecimalFormat}
     * produces a {@code Long} for an {@code int} property and a
     * {@code SimpleDateFormat} produces a {@code Date} for a
     * {@code LocalDate} one, since it's the assignment to the property that
     * converts each type in its own way. If you need the property to be
     * filled in, use {@link #setUppercasedBeanProperty(String, String[],
     * String, Map, Object, Object)} instead. This method is meant for writing
     * the value out again through the format that reads it.
     *
     * @param text                the text to read the value from
     * @param type                the type of the property
     * @param constrainedProperty the constraints of the property, or
     *                            {@code null}
     * @return the value that the reading of the text produced
     * @throws ConversionException when the text can't be read at all
     * @see #parsesWithFormat(Class)
     * @see #formatPropertyValueForInput(Object, Class, ConstrainedProperty)
     * @since 1.10
     */
    public static Object parseInputValue(String text, Class type, ConstrainedProperty constrainedProperty)
    throws ConversionException {
        var held = type;
        while (held != null && held.isArray()) {
            held = held.getComponentType();
        }

        if (parsesWithFormat(held) &&
            constrainedProperty != null &&
            constrainedProperty.isFormatted()) {
            try {
                // a BigDecimal keeps the digits that were submitted, so it's
                // read with a format that produces one instead of the nearest
                // double
                var format = BigDecimal.class == held
                    ? decimalReading(constrainedProperty.getFormat())
                    : constrainedProperty.getFormat();
                return parseWholeText(format, text);
            } catch (ParseException e) {
                // read like any other text below
            }
        }

        return Convert.toType(text, held);
    }

    /**
     * Returns a map of property names and their corresponding types for the given bean class,
     * based on the included/excluded properties and prefix.
     *
     * @param beanClass          the class for which to retrieve property types
     * @param includedProperties the list of property names to include
     * @param excludedProperties the list of property names to exclude
     * @param prefix             the prefix to use when filtering properties
     * @return a map of property names and their corresponding types for the given bean class
     * @throws BeanUtilsException if an error occurs during property retrieval
     * @since 1.0
     */
    public static Map<String, Class> getPropertyTypes(Class beanClass, String[] includedProperties, String[] excludedProperties, String prefix)
    throws BeanUtilsException {
        return getPropertyTypes(GETTERS_SETTERS, beanClass, includedProperties, excludedProperties, prefix);
    }

    /**
     * Returns a map of property names and their corresponding types for the given bean class,
     * based on the included/excluded properties and prefix, using the specified accessors.
     *
     * @param accessors          the accessor type to use for property retrieval
     * @param beanClass          the class for which to retrieve property types
     * @param includedProperties the list of property names to include
     * @param excludedProperties the list of property names to exclude
     * @param prefix             the prefix to use when filtering properties
     * @return a map of property names and their corresponding types for the given bean class
     * @throws BeanUtilsException if an error occurs during property retrieval
     * @since 1.0
     */
    public static Map<String, Class> getPropertyTypes(Accessors accessors, Class beanClass, String[] includedProperties, String[] excludedProperties, String prefix)
    throws BeanUtilsException {
        if (null == beanClass) return Collections.emptyMap();

        final var property_types = new LinkedHashMap<String, Class>();

        processProperties(accessors, beanClass, includedProperties, excludedProperties, prefix, (name, descriptor) -> {
            // obtain and store the effective property type
            property_types.put(name, getEffectivePropertyType(beanClass, descriptor));

            return true;
        });

        return property_types;
    }

    /**
     * Retrieves a map of all the properties of a bean and their descriptors.
     * <p>The property names will be uppercased and an exception will be thrown
     * if two properties are equals case-insensitively.
     *
     * @param beanClass the class of the bean
     * @return the map of the bean properties
     * @throws rife.tools.exceptions.BeanUtilsException when an error
     *                                                  occurred while obtaining the bean properties
     * @see #setUppercasedBeanProperty(String, String[], String, Map, Object, Object)
     * @see #setUppercasedBeanProperty(String, UploadedFile, String, Map, Object)
     * @since 1.0
     */
    public static Map<String, PropertyDescriptor> getUppercasedBeanProperties(Class beanClass)
    throws BeanUtilsException {
        if (null == beanClass) throw new IllegalArgumentException("beanClass can't be null.");

        var bean_properties = new HashMap<String, PropertyDescriptor>();

        var bean_info = getBeanInfo(beanClass);
        var bean_properties_array = bean_info.getPropertyDescriptors();
        String bean_property_name;
        for (var bean_property : bean_properties_array) {
            // the same locale wherever this map is built or read, since a
            // locale of its own would file a property under one name and
            // look it up under another
            bean_property_name = bean_property.getName().toUpperCase(Locale.ROOT);
            if (bean_properties.containsKey(bean_property_name)) {
                throw new BeanUtilsException("Duplicate case insensitive bean property '" + bean_property_name + "' in bean '" + beanClass.getName() + "'.", beanClass);
            }
            bean_properties.put(bean_property_name, bean_property);
        }

        return bean_properties;
    }

    // the formats that dates and times are accepted in when a property has none:
    // the ones of the configuration, and the ones that a browser sends the
    // date, datetime-local and time fields of a form in
    private static List<DateFormat> inputFormats(Class<?> type) {
        var tools = RifeConfig.tools();
        if (Time.class.isAssignableFrom(type) || LocalTime.class.isAssignableFrom(type)) {
            return List.of(tools.getConcisePreciseTimeFormat(), tools.getDefaultInputTimeFormat(),
                browserFormat("HH:mm"), browserFormat("HH:mm:ss"), browserFormat("HH:mm:ss.SSS"));
        }
        return List.of(tools.getConcisePreciseDateFormat(), tools.getDefaultInputDateFormat(),
            browserFormat("yyyy-MM-dd'T'HH:mm:ss.SSS"), browserFormat("yyyy-MM-dd'T'HH:mm:ss"),
            browserFormat("yyyy-MM-dd'T'HH:mm"), browserFormat("yyyy-MM-dd"));
    }

    // a browser always sends the same digits and calendar, whatever language is
    // configured
    private static DateFormat browserFormat(String pattern) {
        var format = new SimpleDateFormat(pattern, Locale.ROOT);
        format.setTimeZone(RifeConfig.tools().getDefaultTimeZone());
        return format;
    }

    // null when the text could only be read in part, or as another date
    private static Object parseWholeDate(Format custom, Class<?> type, String text)
    throws ParseException {
        ParseException failed = null;
        var parsed = false;
        for (var format : null == custom ? inputFormats(type) : List.of(custom)) {
            try {
                var date = format.parseObject(text);
                if (text.equals(format.format(date))) {
                    return date;
                }
                parsed = true;
            } catch (ParseException e) {
                failed = null == failed ? e : failed;
            }
        }
        if (!parsed) {
            throw failed;
        }
        return null;
    }

    /**
     * Parses the textual representation of the date using a custom format, or by
     * relying on the standard date formats.
     *
     * @param date   the textual representation of the date
     * @param format the custom format that should be used for parsing the string
     *               representation of the date; or {@code null} if the default formats should
     *               be used
     * @return the parsed date
     * @throws ParseException if an error occurred when the date was parsed
     * @since 1.0
     */
    public Object parseDate(String date, Format format)
    throws ParseException {
        if (null == date) {
            return null;
        }

        Object result = null;
        if (null == format) {
            try {
                result = RifeConfig.tools().getConcisePreciseDateFormat().parseObject(date);
            } catch (ParseException e) {
                try {
                    result = RifeConfig.tools().getDefaultInputDateFormat().parseObject(date);
                } catch (ParseException e2) {
                    throw e;
                }
            }
        } else {
            result = format.parseObject(date);
        }

        return result;
    }

    /**
     * Set the value of a bean property from an array of strings.
     * <p>The values will be converted to the type of the property, which for
     * an {@code Optional} property is the type of the value that it holds.
     * When the property only has an {@code Optional} getter, the plain-typed
     * setter that RIFE2 pairs with it will be used, while a setter that
     * declares an {@code Optional} parameter will receive the converted
     * value wrapped. When an empty value comes from the empty bean and the
     * setter takes a primitive parameter, the property will be left
     * untouched since a primitive can't hold an absent value.
     *
     * @param propertyName       the name of the property
     * @param propertyValues     the values that will be set, can be {@code null}
     * @param propertyNamePrefix the prefix that the propertyName parameter
     *                           should have, can be {@code null}
     * @param beanProperties     the map of the uppercased bean property names and
     *                           their descriptors
     * @param beanInstance       the bean instance whose property should be updated
     * @param emptyBean          this bean instance will be used to set the value of the
     *                           property in case the propertyValues parameter is empty or null, can be
     *                           {@code null}
     * @throws rife.tools.exceptions.BeanUtilsException when an error
     *                                                  occurred while setting the bean property
     * @see #getUppercasedBeanProperties(Class)
     * @see #setUppercasedBeanProperty(String, UploadedFile, String, Map, Object)
     * @since 1.0
     */
    public static void setUppercasedBeanProperty(String propertyName, String[] propertyValues, String propertyNamePrefix, Map<String, PropertyDescriptor> beanProperties, Object beanInstance, Object emptyBean)
    throws BeanUtilsException {
        if (null == propertyName) throw new IllegalArgumentException("propertyName can't be null.");
        if (null == beanProperties) throw new IllegalArgumentException("beanProperties can't be null.");
        if (null == beanInstance) throw new IllegalArgumentException("beanInstance can't be null.");

        Class bean_class = beanInstance.getClass();

        String name_upper = null;
        PropertyDescriptor property = null;
        Method write_method = null;
        Class property_type = null;

        if (propertyNamePrefix != null) {
            if (!propertyName.startsWith(propertyNamePrefix)) {
                return;
            }

            propertyName = propertyName.substring(propertyNamePrefix.length());
        }
        name_upper = propertyName.toUpperCase(Locale.ROOT);

        if (beanProperties.containsKey(name_upper)) {
            if (null == emptyBean &&
                (null == propertyValues ||
                    0 == propertyValues.length)) {
                return;
            }

            property = beanProperties.get(name_upper);

            write_method = property.getWriteMethod();
            if (null == write_method) {
                // an enhanced descriptor already tried to recover a setter,
                // so only scan for descriptors that were built externally
                var read_method = property.getReadMethod();
                if (!(property instanceof OptionalPropertyDescriptor) &&
                    read_method != null && read_method.getReturnType() == Optional.class) {
                    write_method = findSupplementalSetter(bean_class, read_method);
                }
                if (null == write_method) {
                    return;
                }
            }

            property_type = getEffectivePropertyType(bean_class, property);
            if (null == property_type) {
                return;
            }

            Validated validated = null;
            if (beanInstance instanceof Validated) {
                validated = (Validated) beanInstance;
            }

            var constrained = ConstrainedUtils.makeConstrainedInstance(beanInstance);
            ConstrainedProperty constrained_property = null;
            if (constrained != null) {
                constrained_property = constrained.getConstrainedProperty(property.getName());
                if (constrained_property != null && !constrained_property.isEditable()) {
                    return;
                }
            }

            try {
                // handle the assignment of empty values to properties
                // in case an empty template bean has been provided
                if (emptyBean != null &&
                    (null == propertyValues ||
                        0 == propertyValues.length ||
                        null == propertyValues[0] ||
                            propertyValues[0].isEmpty())) {
                    var read_method = property.getReadMethod();
                    // a setter-only property has nothing to read from the
                    // empty bean, so its null value will give an Optional
                    // setter an empty Optional
                    var empty_value = read_method == null ? null : readPropertyValue(read_method, emptyBean);
                    // a primitive setter can't receive an absent value, so
                    // leave the property untouched instead of failing the
                    // population
                    if (empty_value != null ||
                        !write_method.getParameterTypes()[0].isPrimitive()) {
                        invokeWriteMethod(write_method, beanInstance, empty_value);
                    }
                }
                // assign the value normally
                else {
                    // process an array property
                    if (property_type.isArray()) {
                        var component_type = property_type.getComponentType();
                        if (component_type == String.class) {
                            invokeWriteMethod(write_method, beanInstance, propertyValues);
                        } else if (component_type == int.class) {
                            var parameter_values_typed = new int[propertyValues.length];
                            for (var i = 0; i < propertyValues.length; i++) {
                                if (propertyValues[i] != null && !propertyValues[i].isEmpty()) {
                                    if (constrained_property != null && constrained_property.isFormatted()) {
                                        parameter_values_typed[i] = Convert.toInt(parseWholeNumber(constrained_property.getFormat(), propertyValues[i], int.class));
                                    } else {
                                        parameter_values_typed[i] = Convert.toInt(propertyValues[i]);
                                    }
                                }
                            }
                            invokeWriteMethod(write_method, beanInstance, parameter_values_typed);
                        } else if (component_type == Integer.class) {
                            var parameter_values_typed = new Integer[propertyValues.length];
                            for (var i = 0; i < propertyValues.length; i++) {
                                if (propertyValues[i] != null && !propertyValues[i].isEmpty()) {
                                    if (constrained_property != null && constrained_property.isFormatted()) {
                                        parameter_values_typed[i] = Convert.toInt(parseWholeNumber(constrained_property.getFormat(), propertyValues[i], int.class));
                                    } else {
                                        parameter_values_typed[i] = Convert.toInt(propertyValues[i]);
                                    }
                                }
                            }
                            invokeWriteMethod(write_method, beanInstance, parameter_values_typed);
                        } else if (component_type == char.class) {
                            var parameter_values_typed = new char[propertyValues.length];
                            for (var i = 0; i < propertyValues.length; i++) {
                                if (propertyValues[i] != null && !propertyValues[i].isEmpty()) {
                                    // an array element holds a single
                                    // character too
                                    if (1 == propertyValues[i].length()) {
                                        parameter_values_typed[i] = propertyValues[i].charAt(0);
                                    } else if (validated != null) {
                                        validated.addValidationError(new ValidationError.INVALID(propertyName).erroneousValue(propertyValues[i]));
                                    }
                                }
                            }
                            invokeWriteMethod(write_method, beanInstance, parameter_values_typed);
                        } else if (component_type == Character.class) {
                            var parameter_values_typed = new Character[propertyValues.length];
                            for (var i = 0; i < propertyValues.length; i++) {
                                if (propertyValues[i] != null && !propertyValues[i].isEmpty()) {
                                    // an array element holds a single
                                    // character too
                                    if (1 == propertyValues[i].length()) {
                                        parameter_values_typed[i] = propertyValues[i].charAt(0);
                                    } else if (validated != null) {
                                        validated.addValidationError(new ValidationError.INVALID(propertyName).erroneousValue(propertyValues[i]));
                                    }
                                }
                            }
                            invokeWriteMethod(write_method, beanInstance, parameter_values_typed);
                        } else if (component_type == boolean.class) {
                            var parameter_values_typed = new boolean[propertyValues.length];
                            for (var i = 0; i < propertyValues.length; i++) {
                                if (propertyValues[i] != null && !propertyValues[i].isEmpty()) {
                                    parameter_values_typed[i] = StringUtils.convertToBoolean(propertyValues[i]);
                                }
                            }
                            invokeWriteMethod(write_method, beanInstance, parameter_values_typed);
                        } else if (component_type == Boolean.class) {
                            var parameter_values_typed = new Boolean[propertyValues.length];
                            for (var i = 0; i < propertyValues.length; i++) {
                                if (propertyValues[i] != null && !propertyValues[i].isEmpty()) {
                                    parameter_values_typed[i] = StringUtils.convertToBoolean(propertyValues[i]);
                                }
                            }
                            invokeWriteMethod(write_method, beanInstance, parameter_values_typed);
                        } else if (component_type == byte.class) {
                            var parameter_values_typed = new byte[propertyValues.length];
                            for (var i = 0; i < propertyValues.length; i++) {
                                if (propertyValues[i] != null && !propertyValues[i].isEmpty()) {
                                    if (constrained_property != null && constrained_property.isFormatted()) {
                                        parameter_values_typed[i] = Convert.toByte(parseWholeNumber(constrained_property.getFormat(), propertyValues[i], byte.class));
                                    } else {
                                        parameter_values_typed[i] = Convert.toByte(propertyValues[i]);
                                    }
                                }
                            }
                            invokeWriteMethod(write_method, beanInstance, parameter_values_typed);
                        } else if (component_type == Byte.class) {
                            var parameter_values_typed = new Byte[propertyValues.length];
                            for (var i = 0; i < propertyValues.length; i++) {
                                if (propertyValues[i] != null && !propertyValues[i].isEmpty()) {
                                    if (constrained_property != null && constrained_property.isFormatted()) {
                                        parameter_values_typed[i] = Convert.toByte(parseWholeNumber(constrained_property.getFormat(), propertyValues[i], byte.class));
                                    } else {
                                        parameter_values_typed[i] = Convert.toByte(propertyValues[i]);
                                    }
                                }
                            }
                            invokeWriteMethod(write_method, beanInstance, parameter_values_typed);
                        } else if (component_type == double.class) {
                            var parameter_values_typed = new double[propertyValues.length];
                            for (var i = 0; i < propertyValues.length; i++) {
                                if (propertyValues[i] != null && !propertyValues[i].isEmpty()) {
                                    if (constrained_property != null && constrained_property.isFormatted()) {
                                        parameter_values_typed[i] = Convert.toDouble(parseWholeText(constrained_property.getFormat(), propertyValues[i]));
                                    } else {
                                        parameter_values_typed[i] = Convert.toDouble(propertyValues[i]);
                                    }
                                }
                            }
                            invokeWriteMethod(write_method, beanInstance, parameter_values_typed);
                        } else if (component_type == Double.class) {
                            var parameter_values_typed = new Double[propertyValues.length];
                            for (var i = 0; i < propertyValues.length; i++) {
                                if (propertyValues[i] != null && !propertyValues[i].isEmpty()) {
                                    if (constrained_property != null && constrained_property.isFormatted()) {
                                        parameter_values_typed[i] = Convert.toDouble(parseWholeText(constrained_property.getFormat(), propertyValues[i]));
                                    } else {
                                        parameter_values_typed[i] = Convert.toDouble(propertyValues[i]);
                                    }
                                }
                            }
                            invokeWriteMethod(write_method, beanInstance, parameter_values_typed);
                        } else if (component_type == float.class) {
                            var parameter_values_typed = new float[propertyValues.length];
                            for (var i = 0; i < propertyValues.length; i++) {
                                if (propertyValues[i] != null && !propertyValues[i].isEmpty()) {
                                    if (constrained_property != null && constrained_property.isFormatted()) {
                                        parameter_values_typed[i] = Convert.toFloat(parseWholeText(constrained_property.getFormat(), propertyValues[i]));
                                    } else {
                                        parameter_values_typed[i] = Convert.toFloat(propertyValues[i]);
                                    }
                                }
                            }
                            invokeWriteMethod(write_method, beanInstance, parameter_values_typed);
                        } else if (component_type == Float.class) {
                            var parameter_values_typed = new Float[propertyValues.length];
                            for (var i = 0; i < propertyValues.length; i++) {
                                if (propertyValues[i] != null && !propertyValues[i].isEmpty()) {
                                    if (constrained_property != null && constrained_property.isFormatted()) {
                                        parameter_values_typed[i] = Convert.toFloat(parseWholeText(constrained_property.getFormat(), propertyValues[i]));
                                    } else {
                                        parameter_values_typed[i] = Convert.toFloat(propertyValues[i]);
                                    }
                                }
                            }
                            invokeWriteMethod(write_method, beanInstance, parameter_values_typed);
                        } else if (component_type == long.class) {
                            var parameter_values_typed = new long[propertyValues.length];
                            for (var i = 0; i < propertyValues.length; i++) {
                                if (propertyValues[i] != null && !propertyValues[i].isEmpty()) {
                                    if (constrained_property != null && constrained_property.isFormatted()) {
                                        parameter_values_typed[i] = Convert.toLong(parseWholeNumber(constrained_property.getFormat(), propertyValues[i], long.class));
                                    } else {
                                        parameter_values_typed[i] = Convert.toLong(propertyValues[i]);
                                    }
                                }
                            }
                            invokeWriteMethod(write_method, beanInstance, parameter_values_typed);
                        } else if (component_type == Long.class) {
                            var parameter_values_typed = new Long[propertyValues.length];
                            for (var i = 0; i < propertyValues.length; i++) {
                                if (propertyValues[i] != null && !propertyValues[i].isEmpty()) {
                                    if (constrained_property != null && constrained_property.isFormatted()) {
                                        parameter_values_typed[i] = Convert.toLong(parseWholeNumber(constrained_property.getFormat(), propertyValues[i], long.class));
                                    } else {
                                        parameter_values_typed[i] = Convert.toLong(propertyValues[i]);
                                    }
                                }
                            }
                            invokeWriteMethod(write_method, beanInstance, parameter_values_typed);
                        } else if (component_type == short.class) {
                            var parameter_values_typed = new short[propertyValues.length];
                            for (var i = 0; i < propertyValues.length; i++) {
                                if (propertyValues[i] != null && !propertyValues[i].isEmpty()) {
                                    if (constrained_property != null && constrained_property.isFormatted()) {
                                        parameter_values_typed[i] = Convert.toShort(parseWholeNumber(constrained_property.getFormat(), propertyValues[i], short.class));
                                    } else {
                                        parameter_values_typed[i] = Convert.toShort(propertyValues[i]);
                                    }
                                }
                            }
                            invokeWriteMethod(write_method, beanInstance, parameter_values_typed);
                        } else if (component_type == Short.class) {
                            var parameter_values_typed = new Short[propertyValues.length];
                            for (var i = 0; i < propertyValues.length; i++) {
                                if (propertyValues[i] != null && !propertyValues[i].isEmpty()) {
                                    if (constrained_property != null && constrained_property.isFormatted()) {
                                        parameter_values_typed[i] = Convert.toShort(parseWholeNumber(constrained_property.getFormat(), propertyValues[i], short.class));
                                    } else {
                                        parameter_values_typed[i] = Convert.toShort(propertyValues[i]);
                                    }
                                }
                            }
                            invokeWriteMethod(write_method, beanInstance, parameter_values_typed);
                        } else if (component_type == BigDecimal.class) {
                            var parameter_values_typed = new BigDecimal[propertyValues.length];
                            for (var i = 0; i < propertyValues.length; i++) {
                                if (propertyValues[i] != null && !propertyValues[i].isEmpty()) {
                                    if (constrained_property != null && constrained_property.isFormatted()) {
                                        parameter_values_typed[i] = parseWholeDecimal(constrained_property.getFormat(), propertyValues[i]);
                                    } else {
                                        parameter_values_typed[i] = new BigDecimal(propertyValues[i]);
                                    }
                                }
                            }
                            invokeWriteMethod(write_method, beanInstance, parameter_values_typed);
                        } else if (component_type == StringBuffer.class) {
                            var parameter_values_typed = new StringBuffer[propertyValues.length];
                            for (var i = 0; i < propertyValues.length; i++) {
                                if (propertyValues[i] != null && !propertyValues[i].isEmpty()) {
                                    parameter_values_typed[i] = new StringBuffer(propertyValues[i]);
                                }
                            }
                            invokeWriteMethod(write_method, beanInstance, parameter_values_typed);
                        } else if (component_type == StringBuilder.class) {
                            var parameter_values_typed = new StringBuilder[propertyValues.length];
                            for (var i = 0; i < propertyValues.length; i++) {
                                if (propertyValues[i] != null && !propertyValues[i].isEmpty()) {
                                    parameter_values_typed[i] = new StringBuilder(propertyValues[i]);
                                }
                            }
                            invokeWriteMethod(write_method, beanInstance, parameter_values_typed);
                        } else if (Date.class.isAssignableFrom(component_type) ||
                            Instant.class.isAssignableFrom(component_type) ||
                            LocalDateTime.class.isAssignableFrom(component_type) ||
                            LocalDate.class.isAssignableFrom(component_type) ||
                            Time.class.isAssignableFrom(component_type) ||
                            LocalTime.class.isAssignableFrom(component_type)) {
                            Format custom_format = null;
                            if (constrained_property != null &&
                                constrained_property.isFormatted()) {
                                custom_format = constrained_property.getFormat();
                            }

                            try {
                                var parameter_values_typed = Array.newInstance(component_type, propertyValues.length);
                                for (var i = 0; i < propertyValues.length; i++) {
                                    if (propertyValues[i] != null && !propertyValues[i].isEmpty()) {
                                        var parameter_value_typed = parseWholeDate(custom_format, component_type, propertyValues[i]);
                                        if (parameter_value_typed != null) {
                                            // the sql types are dates of
                                            // their own and have to be
                                            // decided first
                                            if (Timestamp.class.isAssignableFrom(component_type)) {
                                                Array.set(parameter_values_typed, i, Convert.toSqlTimestamp(parameter_value_typed));
                                            } else if (java.sql.Date.class.isAssignableFrom(component_type)) {
                                                Array.set(parameter_values_typed, i, Convert.toSqlDate(parameter_value_typed));
                                            } else if (Time.class.isAssignableFrom(component_type)) {
                                                Array.set(parameter_values_typed, i, Convert.toSqlTime(parameter_value_typed));
                                            } else if (Date.class.isAssignableFrom(component_type)) {
                                                Array.set(parameter_values_typed, i, Convert.toDate(parameter_value_typed));
                                            } else if (Instant.class.isAssignableFrom(component_type)) {
                                                Array.set(parameter_values_typed, i, Convert.toInstant(parameter_value_typed));
                                            } else if (LocalDateTime.class.isAssignableFrom(component_type)) {
                                                Array.set(parameter_values_typed, i, Convert.toLocalDateTime(parameter_value_typed));
                                            } else if (LocalDate.class.isAssignableFrom(component_type)) {
                                                Array.set(parameter_values_typed, i, Convert.toLocalDate(parameter_value_typed));
                                            } else if (LocalTime.class.isAssignableFrom(component_type)) {
                                                Array.set(parameter_values_typed, i, Convert.toLocalTime(parameter_value_typed));
                                            }
                                        } else {
                                            if (validated != null) {
                                                validated.addValidationError(new ValidationError.INVALID(propertyName).erroneousValue(propertyValues[i]));
                                            }
                                        }
                                    }
                                }
                                invokeWriteMethod(write_method, beanInstance, parameter_values_typed);
                            } catch (ParseException e) {
                                if (validated != null) {
                                    validated.addValidationError(new ValidationError.INVALID(propertyName).erroneousValue(propertyValues[0]));
                                }
                            }
                        } else if (component_type.isEnum()) {
                            var parameter_values_typed = Array.newInstance(component_type, propertyValues.length);
                            for (var i = 0; i < propertyValues.length; i++) {
                                if (propertyValues[i] != null && !propertyValues[i].isEmpty()) {
                                    try {
                                        Array.set(parameter_values_typed, i, Enum.valueOf(component_type, propertyValues[i]));
                                    } catch (IllegalArgumentException e) {
                                        // don't throw an exception for this since any invalid copy/paste of an URL
                                        // will give a general exception, just set the value to null and it will
                                        // not be set to the property
                                        if (validated != null) {
                                            validated.addValidationError(new ValidationError.INVALID(propertyName).erroneousValue(propertyValues[i]));
                                        }
                                    }
                                }
                            }
                            invokeWriteMethod(write_method, beanInstance, parameter_values_typed);
                        } else if (constrained_property != null && constrained_property.isFormatted()) {
                            var parameter_values_typed = Array.newInstance(component_type, propertyValues.length);
                            for (var i = 0; i < propertyValues.length; i++) {
                                if (propertyValues[i] != null && !propertyValues[i].isEmpty()) {
                                    try {
                                        Array.set(parameter_values_typed, i, parseWholeText(constrained_property.getFormat(), propertyValues[i]));
                                    } catch (ParseException e) {
                                        if (validated != null) {
                                            validated.addValidationError(new ValidationError.INVALID(propertyName).erroneousValue(propertyValues[0]));
                                        }
                                    }
                                }
                            }
                            invokeWriteMethod(write_method, beanInstance, parameter_values_typed);
                        }
                    }
                    // process an object or a primitive type
                    else if (propertyValues[0] != null && !propertyValues[0].isEmpty()) {
                        Object parameter_value_typed = null;
                        if (property_type == String.class) {
                            parameter_value_typed = propertyValues[0];
                        } else if (property_type == int.class ||
                            property_type == Integer.class) {
                            if (constrained_property != null && constrained_property.isFormatted()) {
                                parameter_value_typed = Convert.toInt(parseWholeNumber(constrained_property.getFormat(), propertyValues[0], int.class));
                            } else {
                                parameter_value_typed = Convert.toInt(propertyValues[0]);
                            }
                        } else if (property_type == char.class ||
                            property_type == Character.class) {
                            // a single character property holds one, so
                            // longer text is reported instead of being
                            // shortened
                            if (1 == propertyValues[0].length()) {
                                parameter_value_typed = propertyValues[0].charAt(0);
                            } else {
                                parameter_value_typed = null;

                                if (validated != null) {
                                    validated.addValidationError(new ValidationError.INVALID(propertyName).erroneousValue(propertyValues[0]));
                                }
                            }
                        } else if (property_type == boolean.class ||
                            property_type == Boolean.class) {
                            parameter_value_typed = Convert.toBoolean(StringUtils.convertToBoolean(propertyValues[0]));
                        } else if (property_type == byte.class ||
                            property_type == Byte.class) {
                            if (constrained_property != null && constrained_property.isFormatted()) {
                                parameter_value_typed = Convert.toByte(parseWholeNumber(constrained_property.getFormat(), propertyValues[0], byte.class));
                            } else {
                                parameter_value_typed = Convert.toByte(propertyValues[0]);
                            }
                        } else if (property_type == double.class ||
                            property_type == Double.class) {
                            if (constrained_property != null && constrained_property.isFormatted()) {
                                parameter_value_typed = Convert.toDouble(parseWholeText(constrained_property.getFormat(), propertyValues[0]));
                            } else {
                                parameter_value_typed = Convert.toDouble(propertyValues[0]);
                            }
                        } else if (property_type == float.class ||
                            property_type == Float.class) {
                            if (constrained_property != null && constrained_property.isFormatted()) {
                                parameter_value_typed = Convert.toFloat(parseWholeText(constrained_property.getFormat(), propertyValues[0]));
                            } else {
                                parameter_value_typed = Convert.toFloat(propertyValues[0]);
                            }
                        } else if (property_type == long.class ||
                            property_type == Long.class) {
                            if (constrained_property != null && constrained_property.isFormatted()) {
                                parameter_value_typed = Convert.toLong(parseWholeNumber(constrained_property.getFormat(), propertyValues[0], long.class));
                            } else {
                                parameter_value_typed = Convert.toLong(propertyValues[0]);
                            }
                        } else if (property_type == short.class ||
                            property_type == Short.class) {
                            if (constrained_property != null && constrained_property.isFormatted()) {
                                parameter_value_typed = Convert.toShort(parseWholeNumber(constrained_property.getFormat(), propertyValues[0], short.class));
                            } else {
                                parameter_value_typed = Convert.toShort(propertyValues[0]);
                            }
                        } else if (property_type == BigDecimal.class) {
                            if (constrained_property != null && constrained_property.isFormatted()) {
                                parameter_value_typed = parseWholeDecimal(constrained_property.getFormat(), propertyValues[0]);
                            } else {
                                parameter_value_typed = new BigDecimal(propertyValues[0]);
                            }
                        } else if (property_type == StringBuffer.class) {
                            parameter_value_typed = new StringBuffer(propertyValues[0]);
                        } else if (property_type == StringBuilder.class) {
                            parameter_value_typed = new StringBuilder(propertyValues[0]);
                        } else if (Date.class.isAssignableFrom(property_type) ||
                            Instant.class.isAssignableFrom(property_type) ||
                            LocalDateTime.class.isAssignableFrom(property_type) ||
                            LocalDate.class.isAssignableFrom(property_type) ||
                            Time.class.isAssignableFrom(property_type) ||
                            LocalTime.class.isAssignableFrom(property_type)) {
                            Format custom_format = null;
                            if (constrained_property != null &&
                                constrained_property.isFormatted()) {
                                custom_format = constrained_property.getFormat();
                            }

                            try {
                                parameter_value_typed = parseWholeDate(custom_format, property_type, propertyValues[0]);
                                if (parameter_value_typed != null) {
                                    // the sql types are dates of their own
                                    // and have to be decided first
                                    if (Timestamp.class.isAssignableFrom(property_type)) {
                                        parameter_value_typed = Convert.toSqlTimestamp(parameter_value_typed);
                                    } else if (java.sql.Date.class.isAssignableFrom(property_type)) {
                                        parameter_value_typed = Convert.toSqlDate(parameter_value_typed);
                                    } else if (Time.class.isAssignableFrom(property_type)) {
                                        parameter_value_typed = Convert.toSqlTime(parameter_value_typed);
                                    } else if (Date.class.isAssignableFrom(property_type)) {
                                        parameter_value_typed = Convert.toDate(parameter_value_typed);
                                    } else if (Instant.class.isAssignableFrom(property_type)) {
                                        parameter_value_typed = Convert.toInstant(parameter_value_typed);
                                    } else if (LocalDateTime.class.isAssignableFrom(property_type)) {
                                        parameter_value_typed = Convert.toLocalDateTime(parameter_value_typed);
                                    } else if (LocalDate.class.isAssignableFrom(property_type)) {
                                        parameter_value_typed = Convert.toLocalDate(parameter_value_typed);
                                    } else if (LocalTime.class.isAssignableFrom(property_type)) {
                                        parameter_value_typed = Convert.toLocalTime(parameter_value_typed);
                                    }
                                } else {
                                    if (validated != null) {
                                        validated.addValidationError(new ValidationError.INVALID(propertyName).erroneousValue(propertyValues[0]));
                                    }
                                }
                            } catch (ParseException e) {
                                if (validated != null) {
                                    validated.addValidationError(new ValidationError.INVALID(propertyName).erroneousValue(propertyValues[0]));
                                }
                            }
                        } else if (property_type.isEnum()) {
                            try {
                                parameter_value_typed = Enum.valueOf(property_type, propertyValues[0]);
                            } catch (IllegalArgumentException e) {
                                parameter_value_typed = null;

                                if (validated != null) {
                                    validated.addValidationError(new ValidationError.INVALID(propertyName).erroneousValue(propertyValues[0]));
                                }
                            }
                        } else if (constrained_property != null && constrained_property.isFormatted()) {
                            try {
                                parameter_value_typed = parseWholeText(constrained_property.getFormat(), propertyValues[0]);
                            } catch (ParseException e) {
                                // don't throw an exception for this since any invalid copy/paste of an URL
                                // will give a general exception, just set the value to null and it will
                                // not be set to the property
                                parameter_value_typed = null;

                                if (validated != null) {
                                    validated.addValidationError(new ValidationError.INVALID(propertyName).erroneousValue(propertyValues[0]));
                                }
                            }
                        } else {
                            // every other type is read the way it's
                            // converted anywhere else, so a property a form
                            // can show is one a submission can fill in
                            try {
                                parameter_value_typed = Convert.toType(propertyValues[0], property_type);
                            } catch (ConversionException e) {
                                parameter_value_typed = null;

                                if (validated != null) {
                                    validated.addValidationError(new ValidationError.INVALID(propertyName).erroneousValue(propertyValues[0]));
                                }
                            }
                        }

                        if (parameter_value_typed != null) {
                            invokeWriteMethod(write_method, beanInstance, parameter_value_typed);
                        }
                    }
                }
            } catch (ParseException e) {
                if (validated != null) {
                    validated.addValidationError(new ValidationError.NOT_NUMERIC(propertyName).erroneousValue(propertyValues[0]));
                } else {
                    throw new BeanUtilsException("The '" + propertyName + "' property of the bean with class '" + bean_class.getName() + "' couldn't be populated due to a parsing error.", bean_class, e);
                }
            } catch (ConversionException e) {
                if (validated != null) {
                    validated.addValidationError(new ValidationError.NOT_NUMERIC(propertyName).erroneousValue(propertyValues[0]));
                } else {
                    throw new BeanUtilsException("The '" + propertyName + "' property of the bean with class '" + bean_class.getName() + "' couldn't be populated due to conversion error.", bean_class, e);
                }
            } catch (IllegalAccessException e) {
                throw new BeanUtilsException("No permission to invoke the '" + write_method.getName() + "' method on the bean with class '" + bean_class.getName() + "'.", bean_class, e);
            } catch (IllegalArgumentException e) {
                throw new BeanUtilsException("Invalid arguments while invoking the '" + write_method.getName() + "' method on the bean with class '" + bean_class.getName() + "'.", bean_class, e);
            } catch (InvocationTargetException e) {
                throw new BeanUtilsException("The '" + write_method.getName() + "' method of the bean with class '" + bean_class.getName() + "' has thrown an exception.", bean_class, e);
            }
        }
    }

    /**
     * Set the value of a bean property from an uploaded file.
     *
     * @param propertyName       the name of the property
     * @param propertyFile       the file that will be set, can be {@code null}
     * @param propertyNamePrefix the prefix that the propertyName parameter
     *                           should have, can be {@code null}
     * @param beanProperties     the map of the uppercased bean property names and
     *                           their descriptors
     * @param beanInstance       the bean instance whose property should be updated
     * @throws rife.tools.exceptions.BeanUtilsException when an error
     *                                                  occurred while setting the bean property
     * @see #getUppercasedBeanProperties(Class)
     * @see #setUppercasedBeanProperty(String, String[], String, Map, Object, Object)
     * @since 1.0
     */
    public static void setUppercasedBeanProperty(String propertyName, UploadedFile propertyFile, String propertyNamePrefix, Map<String, PropertyDescriptor> beanProperties, Object beanInstance)
    throws BeanUtilsException {
        if (null == propertyName) throw new IllegalArgumentException("propertyName can't be null.");
        if (null == beanProperties) throw new IllegalArgumentException("beanProperties can't be null.");
        if (null == beanInstance) throw new IllegalArgumentException("beanInstance can't be null.");

        Class bean_class = beanInstance.getClass();

        String name_upper = null;
        PropertyDescriptor property = null;
        Method write_method = null;
        Class property_type = null;

        if (propertyNamePrefix != null) {
            if (!propertyName.startsWith(propertyNamePrefix)) {
                return;
            }

            propertyName = propertyName.substring(propertyNamePrefix.length());
        }
        name_upper = propertyName.toUpperCase(Locale.ROOT);

        if (beanProperties.containsKey(name_upper)) {
            if (null == propertyFile) {
                return;
            }

            property = beanProperties.get(name_upper);

            write_method = property.getWriteMethod();
            if (null == write_method) {
                // an enhanced descriptor already tried to recover a setter,
                // so only scan for descriptors that were built externally
                var read_method = property.getReadMethod();
                if (!(property instanceof OptionalPropertyDescriptor) &&
                    read_method != null && read_method.getReturnType() == Optional.class) {
                    write_method = findSupplementalSetter(bean_class, read_method);
                }
                if (null == write_method) {
                    return;
                }
            }

            property_type = getEffectivePropertyType(bean_class, property);
            if (null == property_type) {
                return;
            }

            Validated validated = null;
            if (beanInstance instanceof Validated) {
                validated = (Validated) beanInstance;
            }

            var constrained = ConstrainedUtils.makeConstrainedInstance(beanInstance);
            if (constrained != null) {
                // the property name is looked up through the resolved
                // descriptor since the parameter name only has to match it
                // case-insensitively
                var constrained_property = constrained.getConstrainedProperty(property.getName());
                if (constrained_property != null && !constrained_property.isEditable()) {
                    return;
                }
            }

            try {
                if (propertyFile.wasSizeExceeded()) {
                    if (validated != null) {
                        validated.addValidationError(new ValidationError.WRONG_LENGTH(propertyName));
                    }
                } else {
                    Object parameter_value_typed = null;
                    if (property_type == InputStream.class) {
                        parameter_value_typed = new FileInputStream(propertyFile.getFile());
                    } else if (property_type == String.class) {
                        parameter_value_typed = FileUtils.readString(propertyFile.getFile());
                    } else if (property_type == byte[].class) {
                        parameter_value_typed = FileUtils.readBytes(propertyFile.getFile());
                    }

                    if (parameter_value_typed != null) {
                        if (constrained != null) {
                            // fill in the property name automatically if none has been provided
                            // in the constraints
                            var constrained_property = constrained.getConstrainedProperty(propertyName);
                            if (constrained_property != null &&
                                propertyFile.getName() != null) {
                                if (null == constrained_property.getName()) {
                                    // if the filename exceeds the maximum length, reduce it intelligently
                                    var file_name = propertyFile.getName();
                                    if (file_name.length() > 100) {
                                        int reduction_index;
                                        var min_reduction_index = file_name.length() - 100;
                                        var slash_index = file_name.lastIndexOf('/');
                                        if (slash_index > min_reduction_index) {
                                            reduction_index = slash_index + 1;
                                        } else {
                                            var backslash_index = file_name.lastIndexOf('\\');
                                            if (backslash_index > min_reduction_index) {
                                                reduction_index = backslash_index + 1;
                                            } else {
                                                reduction_index = min_reduction_index;
                                            }
                                        }
                                        file_name = file_name.substring(reduction_index);
                                    }

                                    constrained_property.setName(file_name);
                                }
                            }
                        }

                        invokeWriteMethod(write_method, beanInstance, parameter_value_typed);
                    }
                }
            } catch (FileUtilsErrorException | FileNotFoundException e) {
                throw new BeanUtilsException("The '" + propertyName + "' property of the bean with class '" + bean_class.getName() + "' couldn't be populated due to an unexpected problem during file reading.", bean_class, e);
            } catch (IllegalAccessException e) {
                throw new BeanUtilsException("No permission to invoke the '" + write_method.getName() + "' method on the bean with class '" + bean_class.getName() + "'.", bean_class, e);
            } catch (IllegalArgumentException e) {
                throw new BeanUtilsException("Invalid arguments while invoking the '" + write_method.getName() + "' method on the bean with class '" + bean_class.getName() + "'.", bean_class, e);
            } catch (InvocationTargetException e) {
                throw new BeanUtilsException("The '" + write_method.getName() + "' method of the bean with class '" + bean_class.getName() + "' has thrown an exception.", bean_class, e);
            }
        }
    }
}
