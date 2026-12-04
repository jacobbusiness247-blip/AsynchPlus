package io.asyncplus.fair.bank;

/** Sequential: one thread applies every transfer in order. */
public final class SequentialBank implements Bank {
    @Override
    public Result run(Workload w) {
        long[] bal = w.initialBalances();
        long applied = 0;
        long rejected = 0;
        for (int i = 0; i < w.transfers(); i++) {
            if (!Bank.fraudCheck(w, i)) {
                rejected++;
                continue;
            }
            int from = w.from(i);
            long amt = w.amount(i);
            if (bal[from] >= amt) {
                bal[from] -= amt;
                bal[w.to(i)] += amt;
                applied++;
            } else {
                rejected++;
            }
        }
        return new Result(bal, applied, rejected);
    }
}
