package io.asyncplus.showcase;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/** Small timing helper: 2 warm-up runs, median of 5 timed runs, then one run with thread sampling. */
final class Bench {
    private Bench() {
    }

    static int cores() {
        return Runtime.getRuntime().availableProcessors();
    }

    static <T> T time(String problem, String style, Supplier<T> body, java.util.function.Predicate<T> check,
                      String extra) {
        List<Double> ms = new ArrayList<>();
        T last = null;
        boolean ok = true;
        for (int i = 0; i < 7; i++) {
            long t0 = System.nanoTime();
            last = body.get();
            double d = (System.nanoTime() - t0) / 1e6;
            if (i >= 2) {
                ms.add(d);
            }
            ok &= check.test(last);
        }
        ms.sort(null);
        ThreadUsage.Result u;
        try (ThreadUsage tu = new ThreadUsage(1.0)) {
            body.get();
            u = tu.result();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        System.out.printf("%d,%s,%s,%.1f,%.1f,%d,%.2f,%d,%s,%s%n", cores(), problem, style, ms.get(2), ms.get(0),
                u.peakBusy(), u.meanBusy(), u.threadsThatWorked(), ok ? "ok" : "WRONG", extra);
        System.out.flush();
        return last;
    }

    static void header() {
        System.out.println("cores,problem,style,median_ms,min_ms,peak_busy_threads,mean_busy_threads,threads_that_worked,check,notes");
    }
}
