package io.asyncplus.projects.p4divide;

import static io.asyncplus.Async.*;

import io.asyncplus.Expr;

/** AsyncPlus version: the arithmetic tree maps one-to-one onto concurrent operators. */
public final class AsyncPlusTreeEvaluator implements TreeEvaluator {
    @Override
    public long eval(ExprTree t) {
        return toExpr(t).run();
    }

    private static Expr<Long> toExpr(ExprTree t) {
        if (t.size() <= THRESHOLD) {
            return compute(() -> TreeEvaluator.evalSequential(t));
        }
        return defer(() -> switch (t) {
            case ExprTree.Add a -> plus(toExpr(a.left()), toExpr(a.right())).map(v -> v % ExprTree.MOD);
            case ExprTree.Mul m -> combine(toExpr(m.left()), toExpr(m.right()),
                    (x, y) -> Math.floorMod(x * y, ExprTree.MOD));
            case ExprTree.Leaf l -> of(l.value());
        });
    }
}
