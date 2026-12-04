package io.asyncplus.fair.uts;

import static io.asyncplus.Async.*;

import io.asyncplus.Expr;
import java.util.ArrayList;
import java.util.List;

/** AsyncPlus: count(stack) = explored chunk + sum of count(piece) over the leftover pieces. */
public final class AsyncPlusUts implements Uts {
    private final int budget;
    private final int parts;

    public AsyncPlusUts(int budget, int parts) {
        this.budget = budget;
        this.parts = parts;
    }

    @Override
    public long count(Params p) {
        return 1 + work(Uts.rootStack(p), p).run();
    }

    private Expr<Long> work(long[] stack, Params p) {
        return compute(() -> Uts.explore(stack, budget, p)).then(c -> {
            List<Expr<Long>> all = new ArrayList<>();
            all.add(of(c.count()));
            for (long[] piece : c.split(parts)) {
                all.add(work(piece, p));
            }
            return sum(all);
        });
    }
}
