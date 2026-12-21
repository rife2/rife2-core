/*
 * Copyright 2001-2023 Geert Bevin (gbevin[remove] at uwyn dot com)
 * Licensed under the Apache License, Version 2.0 (the "License")
 */
package rife.validation;

import rife.tools.BeanUtils;
import rife.tools.exceptions.BeanUtilsException;

import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.math.RoundingMode;

import static rife.validation.ValidityChecks.checkLength;

public class ValidationRuleLimitedLength extends PropertyValidationRule {
    private final int min_;
    private final int max_;

    public ValidationRuleLimitedLength(String propertyName, int min, int max) {
        super(propertyName);

        min_ = min;
        max_ = max;
    }

    public boolean validate() {
        Object value;
        try {
            value = BeanUtils.getPropertyValue(getBean(), getPropertyName());
        } catch (BeanUtilsException e) {
            // an error occurred when obtaining the value of the property
            // just consider it valid to skip over it
            return true;
        }

        if (null == value) {
            return true;
        }

        // the content of a file is limited by its size in bytes
        if (value instanceof byte[] bytes) {
            return !(min_ > 0 && bytes.length < min_) && !(max_ >= 0 && bytes.length > max_);
        }

        ConstrainedProperty constrained_property = ConstrainedUtils.getConstrainedProperty(getBean(), getPropertyName());
        if (value.getClass().isArray()) {
            int length = Array.getLength(value);
            for (int i = 0; i < length; i++) {
                if (!fits(Array.get(value, i), constrained_property)) {
                    return false;
                }
            }

            return true;
        } else {
            return fits(value, constrained_property);
        }
    }

    private boolean fits(Object value, ConstrainedProperty property) {
        if (value instanceof Number number) {
            return fitsDigits(number, property);
        }
        return checkLength(BeanUtils.formatPropertyValue(value, property), min_, max_);
    }

    // the length of a number is its precision, which counts digits the way
    // the database column that it describes does, so neither the sign, the
    // decimal point nor the zeros that a scale pads it with are refused
    private boolean fitsDigits(Number number, ConstrainedProperty property) {
        BigDecimal decimal;
        try {
            decimal = number instanceof BigDecimal big ? big : new BigDecimal(number.toString());
        } catch (NumberFormatException e) {
            // not a number, nor infinity, holds any digits
            return true;
        }
        var scale = property == null ? -1 : property.getScale();
        try {
            decimal = decimal.abs().stripTrailingZeros();
        } catch (ArithmeticException e) {
            // only a value too large for its exponent to be held can't lose
            // its trailing zeros
            return max_ < 0;
        }
        // the digits are counted from the precision and the scale, since
        // writing out a value like 1E999999999 would take minutes
        var integer_digits = decimal.signum() == 0 ? 0 : Math.max(0, (long) decimal.precision() - decimal.scale());
        // with a scale, the column keeps that many digits after the point
        // and rounds the rest, which can carry into the integer part, and
        // leaves the other digits for the integer part
        if (scale >= 0 && decimal.signum() != 0) {
            var before_point = (long) decimal.precision() - decimal.scale();
            if (before_point < -scale) {
                // too small to round to anything but zero
                integer_digits = 0;
            } else if (before_point <= Math.max(max_, min_)) {
                // beyond the limits, a carry wouldn't change the outcome
                var rounded = decimal.setScale(scale, RoundingMode.HALF_UP).stripTrailingZeros();
                integer_digits = rounded.signum() == 0 ? 0 : Math.max(0, (long) rounded.precision() - rounded.scale());
            }
        }
        // a zero is still written with one digit
        var digits = Math.max(1, integer_digits + (scale >= 0 ? scale : Math.max(0, decimal.scale())));
        return !(min_ > 0 && digits < min_) && !(max_ >= 0 && digits > max_);
    }

    public ValidationError getError() {
        return new ValidationError.WRONG_LENGTH(getSubject());
    }
}
