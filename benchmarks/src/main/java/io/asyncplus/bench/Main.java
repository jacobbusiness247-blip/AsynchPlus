package io.asyncplus.bench;

/** Entry point: runs JMH with any arguments given (for example a benchmark name filter). */
public final class Main {
    private Main() {
    }

    public static void main(String[] args) throws Exception {
        org.openjdk.jmh.Main.main(args);
    }
}
