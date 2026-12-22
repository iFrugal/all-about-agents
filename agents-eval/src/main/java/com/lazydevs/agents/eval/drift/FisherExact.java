package com.lazydevs.agents.eval.drift;

/**
 * Fisher's exact test on a 2x2 table, two-sided. Used to decide whether a change in pass rate is larger
 * than normal run-to-run variation. Exact, so it stays valid on the small samples a canary produces.
 */
public final class FisherExact {

    private FisherExact() {}

    /**
     * @param a baseline passes  @param b baseline fails
     * @param c current passes   @param d current fails
     */
    public static double twoSided(int a, int b, int c, int d) {
        int n = a + b + c + d;
        double[] logFact = new double[n + 1];
        for (int i = 1; i <= n; i++) {
            logFact[i] = logFact[i - 1] + Math.log(i);
        }
        int row1 = a + b;
        int col1 = a + c;
        double observed = logP(a, row1, col1, n, logFact);
        int lo = Math.max(0, col1 - (n - row1));
        int hi = Math.min(row1, col1);
        double p = 0;
        for (int x = lo; x <= hi; x++) {
            double lp = logP(x, row1, col1, n, logFact);
            if (lp <= observed + 1e-7) {
                p += Math.exp(lp);
            }
        }
        return Math.min(1.0, p);
    }

    private static double logP(int x, int row1, int col1, int n, double[] lf) {
        int row2 = n - row1;
        return lf[row1] + lf[row2] + lf[col1] + lf[n - col1]
                - lf[n] - lf[x] - lf[row1 - x] - lf[col1 - x] - lf[row2 - col1 + x];
    }
}
