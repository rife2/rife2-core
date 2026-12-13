/*
 * Copyright 2001-2023 Geert Bevin (gbevin[remove] at uwyn dot com)
 * Licensed under the Apache License, Version 2.0 (the "License")
 */
package rife.database.types;

import rife.tools.StringUtils;

import java.util.function.UnaryOperator;

public final class SqlArrays {
    private SqlArrays() {
        // no-op
    }

    public static String convertArray(Object[] array) {
        return convertArray(array, StringUtils::encodeSql);
    }

    /**
     * Converts an array to its SQL representation, encoding its text
     * elements with the provided encoder.
     *
     * @param array   the array to convert
     * @param encoder encodes the text of an element for inside a string literal
     * @return the SQL representation of the array
     * @since 1.11.0
     */
    public static String convertArray(Object[] array, UnaryOperator<String> encoder) {
        if (null == array) {
            return SqlNull.NULL.toString();
        } else {
            var result = new StringBuilder("{");

            for (var array_field : array) {
                if (null == array_field) {
                    result.append(SqlNull.NULL);
                } else if (array_field instanceof String) {
                    result.append("'").append(encoder.apply((String) array_field)).append("'");
                } else if (array_field instanceof StringBuilder) {
                    result.append("'").append(encoder.apply(array_field.toString())).append("'");
                } else if (array_field instanceof StringBuffer) {
                    result.append("'").append(encoder.apply(array_field.toString())).append("'");
                } else if (array_field instanceof Object[]) {
                    result.append(convertArray((Object[]) array_field, encoder));
                } else {
                    result.append(array_field);
                }
                result.append(",");
            }

            if (result.length() > 1) {
                result.setLength(result.length() - 1);
            }

            result.append("}");

            return result.toString();
        }
    }

    public static String convertArray(boolean[] array) {
        if (null == array) {
            return SqlNull.NULL.toString();
        } else {
            return "{" + StringUtils.join(array, ",") + "}";
        }
    }

    public static String convertArray(byte[] array) {
        if (null == array) {
            return SqlNull.NULL.toString();
        } else {
            return "{" + StringUtils.join(array, ",") + "}";
        }
    }

    public static String convertArray(double[] array) {
        if (null == array) {
            return SqlNull.NULL.toString();
        } else {
            return "{" + StringUtils.join(array, ",") + "}";
        }
    }

    public static String convertArray(float[] array) {
        if (null == array) {
            return SqlNull.NULL.toString();
        } else {
            return "{" + StringUtils.join(array, ",") + "}";
        }
    }

    public static String convertArray(int[] array) {
        if (null == array) {
            return SqlNull.NULL.toString();
        } else {
            return "{" + StringUtils.join(array, ",") + "}";
        }
    }

    public static String convertArray(long[] array) {
        if (null == array) {
            return SqlNull.NULL.toString();
        } else {
            return "{" + StringUtils.join(array, ",") + "}";
        }
    }

    public static String convertArray(short[] array) {
        if (null == array) {
            return SqlNull.NULL.toString();
        } else {
            return "{" + StringUtils.join(array, ",") + "}";
        }
    }

    public static String convertArray(char[] array) {
        if (null == array) {
            return SqlNull.NULL.toString();
        } else {
            return "{" + StringUtils.join(array, ",", "'") + "}";
        }
    }
}
