/*
 * Copyright 2001-2023 Geert Bevin (gbevin[remove] at uwyn dot com)
 * Licensed under the Apache License, Version 2.0 (the "License")
 */
package rife.validation;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.math.BigDecimal;
import java.math.BigInteger;

import static org.junit.jupiter.api.Assertions.*;

public class TestValidationRuleLimitedLength {
    @Test
    void testInstantiation() {
        Bean bean = new Bean("123456");
        ValidationRuleLimitedLength rule = new ValidationRuleLimitedLength("property", 1, 6).setBean(bean);
        assertNotNull(rule);
    }

    @Test
    void testValid() {
        Bean bean = new Bean("123456");
        ValidationRuleLimitedLength rule = new ValidationRuleLimitedLength("property", 1, 6).setBean(bean);
        assertTrue(rule.validate());
    }

    @Test
    void testValidArray() {
        Bean bean = new Bean(new String[]{"123456", "FDF3", "9J"});
        ValidationRuleLimitedLength rule = new ValidationRuleLimitedLength("arrayProperty", 1, 6).setBean(bean);
        assertTrue(rule.validate());
    }

    @Test
    void testInvalid() {
        Bean bean = new Bean("123456");
        ValidationRuleLimitedLength rule = new ValidationRuleLimitedLength("property", 1, 4).setBean(bean);
        assertFalse(rule.validate());
    }

    @Test
    void testInvalidArray() {
        Bean bean = new Bean(new String[]{"123456", "FDF3", "9J"});
        ValidationRuleLimitedLength rule = new ValidationRuleLimitedLength("arrayProperty", 3, 6).setBean(bean);
        assertFalse(rule.validate());
    }

    public static class Content {
        private byte[] content_ = null;

        public Content(byte[] content) {
            content_ = content;
        }

        public void setContent(byte[] content) {
            content_ = content;
        }

        public byte[] getContent() {
            return content_;
        }
    }

    @Test
    @Timeout(5)
    void testBytesAreLimitedByTheirSize() {
        assertTrue(new ValidationRuleLimitedLength("content", 1, 3).setBean(new Content(new byte[]{100, 101, 102})).validate());
        assertFalse(new ValidationRuleLimitedLength("content", 1, 2).setBean(new Content(new byte[]{1, 2, 3})).validate());
        assertFalse(new ValidationRuleLimitedLength("content", 2, 4).setBean(new Content(new byte[]{1})).validate());
        assertTrue(new ValidationRuleLimitedLength("content", 0, 50_000_000).setBean(new Content(new byte[50_000_000])).validate());
    }

    @Test
    void testUnknownProperty() {
        Bean bean = new Bean("123456");
        ValidationRuleLimitedLength rule = new ValidationRuleLimitedLength("unknown_property", 1, 6).setBean(bean);
        assertTrue(rule.validate());
    }

    @Test
    void testGetError() {
        Bean bean = new Bean("123456");
        ValidationRuleLimitedLength rule = new ValidationRuleLimitedLength("property", 1, 4).setBean(bean);
        ValidationError error = rule.getError();
        assertEquals(ValidationError.IDENTIFIER_WRONG_LENGTH, error.getIdentifier());
        assertEquals("property", error.getSubject());
        assertEquals(rule.getSubject(), error.getSubject());
    }

    public class Bean {
        private String property_ = null;
        private String[] arrayProperty_ = null;

        public Bean(String property) {
            property_ = property;
        }

        public Bean(String[] arrayProperty) {
            arrayProperty_ = arrayProperty;
        }

        public void setArrayProperty(String[] arrayProperty) {
            arrayProperty_ = arrayProperty;
        }

        public String[] getArrayProperty() {
            return arrayProperty_;
        }

        public void setProperty(String property) {
            property_ = property;
        }

        public String getProperty() {
            return property_;
        }
    }

    public static class Fraction extends MetaData {
        private BigDecimal share_ = null;

        public void activateMetaData() {
            addConstraint(new ConstrainedProperty("share").precision(2).scale(2));
        }

        public void setShare(BigDecimal share) { share_ = share; }
        public BigDecimal getShare() { return share_; }
    }

    @Test
    void testAZeroHoldsNoDigitsBeforeThePoint() {
        var bean = new Fraction();
        var constraint = bean.getConstrainedProperty("share");
        var rule = new ValidationRuleLimitedLength("share", constraint.getMinLength(), constraint.getMaxLength());
        for (var fits : new String[]{"0", "0.00", "0.004", "0.99", "-0.99"}) {
            bean.setShare(new BigDecimal(fits));
            assertTrue(rule.setBean(bean).validate(), fits);
        }
        bean.setShare(new BigDecimal("1"));
        assertFalse(rule.setBean(bean).validate());
    }

    public static class Priced extends MetaData {
        private BigDecimal price_ = null;
        private BigDecimal amount_ = null;
        private Integer count_ = null;
        private Double ratio_ = null;

        public void activateMetaData() {
            addConstraint(new ConstrainedProperty("price").precision(5).scale(2));
            addConstraint(new ConstrainedProperty("amount").precision(4));
            addConstraint(new ConstrainedProperty("count").maxLength(3));
            addConstraint(new ConstrainedProperty("ratio").precision(3));
        }

        public void setPrice(BigDecimal price) { price_ = price; }
        public BigDecimal getPrice() { return price_; }
        public void setAmount(BigDecimal amount) { amount_ = amount; }
        public BigDecimal getAmount() { return amount_; }
        public void setCount(Integer count) { count_ = count; }
        public Integer getCount() { return count_; }
        public void setRatio(Double ratio) { ratio_ = ratio; }
        public Double getRatio() { return ratio_; }
    }

    private static boolean validates(Priced bean, String property) {
        var constraint = bean.getConstrainedProperty(property);
        return new ValidationRuleLimitedLength(property, constraint.getMinLength(), constraint.getMaxLength()).setBean(bean).validate();
    }

    @Test
    void testANumberIsLimitedInItsDigitsLikeItsColumn() {
        var bean = new Priced();

        // a NUMERIC(5, 2) holds 999.99 at the most, which is written with
        // more characters than the precision without having more digits
        bean.setPrice(new BigDecimal("100.00"));
        assertTrue(validates(bean, "price"));
        bean.setPrice(new BigDecimal("-999.99"));
        assertTrue(validates(bean, "price"));
        bean.setPrice(new BigDecimal("0.5"));
        assertTrue(validates(bean, "price"));
        bean.setPrice(new BigDecimal("1000"));
        assertFalse(validates(bean, "price"));
        bean.setPrice(new BigDecimal("1000.00"));
        assertFalse(validates(bean, "price"));

        // without a scale, every digit counts, those after the point too
        bean.setAmount(new BigDecimal("12.34"));
        assertTrue(validates(bean, "amount"));
        bean.setAmount(new BigDecimal("12.345"));
        assertFalse(validates(bean, "amount"));
        bean.setAmount(new BigDecimal("1200"));
        assertTrue(validates(bean, "amount"));

        // and the sign of a whole number isn't a digit either
        bean.setCount(-999);
        assertTrue(validates(bean, "count"));
        bean.setCount(1000);
        assertFalse(validates(bean, "count"));

        // a value that the column would round past its precision doesn't fit
        bean.setPrice(new BigDecimal("999.995"));
        assertFalse(validates(bean, "price"));
        bean.setPrice(new BigDecimal("999.994"));
        assertTrue(validates(bean, "price"));

        bean.setRatio(Double.NaN);
        assertTrue(validates(bean, "ratio"));
        bean.setRatio(12.5);
        assertTrue(validates(bean, "ratio"));
        bean.setRatio(1234.0);
        assertFalse(validates(bean, "ratio"));
    }

    public static class Counted extends MetaData {
        private int count_ = 0;

        public void activateMetaData() {
            addConstraint(new ConstrainedProperty("count").minLength(1).maxLength(3));
        }

        public void setCount(int count) { count_ = count; }
        public int getCount() { return count_; }
    }

    @Test
    void testAZeroIsWrittenWithOneDigit() {
        var bean = new Counted();
        var rule = new ValidationRuleLimitedLength("count", 1, 3);
        assertTrue(rule.setBean(bean).validate());
        bean.setCount(1000);
        assertFalse(rule.setBean(bean).validate());
    }

    @Test
    @Timeout(5)
    void testAHugeExponentIsCountedWithoutWritingItOut() {
        var bean = new Priced();
        var constraint = bean.getConstrainedProperty("price");
        var rule = new ValidationRuleLimitedLength("price", constraint.getMinLength(), constraint.getMaxLength());
        for (var refused : new String[]{"1E999999999", "1E3000000", "-1E10000000", "1E+2147483647", "1000E+2147483647"}) {
            bean.setPrice(new BigDecimal(refused));
            assertFalse(rule.setBean(bean).validate(), refused);
        }
        // 10E+2147483648, built from its parts since Java 17 can't parse an exponent past the range of an int
        bean.setPrice(new BigDecimal(BigInteger.TEN, Integer.MIN_VALUE));
        assertFalse(rule.setBean(bean).validate());
        // what rounds to zero at the scale of the column fits
        bean.setPrice(new BigDecimal("1E-999999999"));
        assertTrue(rule.setBean(bean).validate());

        // without a scale, every digit counts
        var amount = bean.getConstrainedProperty("amount");
        var amount_rule = new ValidationRuleLimitedLength("amount", amount.getMinLength(), amount.getMaxLength());
        for (var refused : new String[]{"1E+2147483647", "1000E+2147483647", "1E-999999999"}) {
            bean.setAmount(new BigDecimal(refused));
            assertFalse(amount_rule.setBean(bean).validate(), refused);
        }
    }
}
