package com.lazydevs.agents.eval.calibration;

import java.util.List;

/**
 * Agreement between a judge and human labels on the same items (pass or fail), measured with Cohen's kappa,
 * which corrects raw agreement for the agreement expected by chance. A judge must reach the threshold
 * (0.7 by default) on its calibration set before it may gate a release.
 */
public record Agreement(int n, double accuracy, double kappa, int bothPass, int bothFail, int judgePassHumanFail,
                        int judgeFailHumanPass) {

    public static final double DEFAULT_THRESHOLD = 0.7;

    public record Pair(boolean judgePass, boolean humanPass) {}

    public static Agreement of(List<Pair> pairs) {
        int a = 0, b = 0, c = 0, d = 0;
        for (Pair p : pairs) {
            if (p.judgePass() && p.humanPass()) a++;
            else if (p.judgePass()) b++;
            else if (p.humanPass()) c++;
            else d++;
        }
        int n = a + b + c + d;
        if (n == 0) {
            return new Agreement(0, 0, 0, 0, 0, 0, 0);
        }
        double po = (double) (a + d) / n;
        double pJudgePass = (double) (a + b) / n;
        double pHumanPass = (double) (a + c) / n;
        double pe = pJudgePass * pHumanPass + (1 - pJudgePass) * (1 - pHumanPass);
        double kappa = pe >= 1.0 ? (po == 1.0 ? 1.0 : 0.0) : (po - pe) / (1 - pe);
        return new Agreement(n, po, kappa, a, d, b, c);
    }

    public boolean canGate(double threshold, int minItems) {
        return n >= minItems && kappa + 1e-9 >= threshold;
    }
}
