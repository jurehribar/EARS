package org.um.feri.ears.algorithms.so.de.jDElscop;

import org.um.feri.ears.algorithms.AlgorithmInfo;
import org.um.feri.ears.problems.NumberSolution;
import org.um.feri.ears.problems.Solution;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;

/**
 * jDElscop variant that records the parents of every trial vector for
 * exploration/exploitation analysis (enable it with {@code task.enableAncestorLogging()}).
 * <p>
 * Parents are the same as in jDElscopLogging from the exploration-and-exploitation project:
 * x_r1, x_r2, x_r3 for jDEbin and jDEexp, and x_r2, x_r3 for jDEbest
 * (the target vector and the global best are not included).
 * With {@code targetParentOnly = true} only the target vector is logged as the parent
 * (the "OldNew" variant, as in DELogging).
 */
public class jDElscopLogging extends jDElscop {

    private final boolean targetParentOnly;

    public jDElscopLogging() {
        this(100);
    }

    public jDElscopLogging(int popSize) {
        this(popSize, false);
    }

    public jDElscopLogging(int popSize, boolean targetParentOnly) {
        super(popSize);
        this.targetParentOnly = targetParentOnly;
        initLoggingInfo();
    }

    private void initLoggingInfo() {
        String id = "jDElscop" + (targetParentOnly ? "OldNew" : "") + "Logging";
        ai = new AlgorithmInfo(id, "jDElscop with ancestry logging",
                "jDElscop with trial-vector parent logging for exploration/exploitation analysis.");
    }

    public boolean isTargetParentOnly() {
        return targetParentOnly;
    }

    @Override
    protected void assignTrialParents(NumberSolution<Double> trial, Solution target, Solution... parents) {
        trial.parents = targetParentOnly
                ? new ArrayList<>(Collections.singletonList(target))
                : new ArrayList<>(Arrays.asList(parents));
    }
}
