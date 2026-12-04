package io.asyncplus.projects.p4divide;

/** Requirement: sort the array in place (ascending). */
public interface Sorter {
    void sort(int[] a);

    /** Below this size, sort sequentially. Same for every implementation. */
    int THRESHOLD = 8_192;

    static void merge(int[] a, int[] tmp, int lo, int mid, int hi) {
        System.arraycopy(a, lo, tmp, lo, hi - lo);
        int i = lo;
        int j = mid;
        for (int k = lo; k < hi; k++) {
            if (i < mid && (j >= hi || tmp[i] <= tmp[j])) {
                a[k] = tmp[i++];
            } else {
                a[k] = tmp[j++];
            }
        }
    }
}
