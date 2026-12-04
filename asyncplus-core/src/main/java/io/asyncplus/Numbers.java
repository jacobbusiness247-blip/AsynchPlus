package io.asyncplus;

import java.math.BigDecimal;
import java.math.BigInteger;

/** Arithmetic on boxed numbers, used by the concurrent arithmetic operators. */
final class Numbers {
    private Numbers() {
    }

    enum Op { ADD, SUB, MUL, DIV, MOD }

    @SuppressWarnings("unchecked")
    static <T> T apply(Op op, T a, T b) {
        if (a instanceof Integer x && b instanceof Integer y) {
            return (T) (Integer) switch (op) {
                case ADD -> x + y;
                case SUB -> x - y;
                case MUL -> x * y;
                case DIV -> x / y;
                case MOD -> x % y;
            };
        }
        if (a instanceof Long x && b instanceof Long y) {
            return (T) (Long) switch (op) {
                case ADD -> x + y;
                case SUB -> x - y;
                case MUL -> x * y;
                case DIV -> x / y;
                case MOD -> x % y;
            };
        }
        if (a instanceof Double x && b instanceof Double y) {
            return (T) (Double) switch (op) {
                case ADD -> x + y;
                case SUB -> x - y;
                case MUL -> x * y;
                case DIV -> x / y;
                case MOD -> x % y;
            };
        }
        if (a instanceof BigInteger x && b instanceof BigInteger y) {
            return (T) switch (op) {
                case ADD -> x.add(y);
                case SUB -> x.subtract(y);
                case MUL -> x.multiply(y);
                case DIV -> x.divide(y);
                case MOD -> x.mod(y);
            };
        }
        if (a instanceof BigDecimal x && b instanceof BigDecimal y) {
            return (T) switch (op) {
                case ADD -> x.add(y);
                case SUB -> x.subtract(y);
                case MUL -> x.multiply(y);
                case DIV -> x.divide(y);
                case MOD -> x.remainder(y);
            };
        }
        if (op == Op.ADD && a instanceof String x) {
            return (T) (x + b);
        }
        throw new AsyncException("Unsupported operands for " + op + ": " + a + ", " + b);
    }

    @SuppressWarnings("unchecked")
    static <T> T negate(T a) {
        if (a instanceof Integer x) return (T) (Integer) (-x);
        if (a instanceof Long x) return (T) (Long) (-x);
        if (a instanceof Double x) return (T) (Double) (-x);
        if (a instanceof BigInteger x) return (T) x.negate();
        if (a instanceof BigDecimal x) return (T) x.negate();
        throw new AsyncException("Unsupported operand for negate: " + a);
    }
}
