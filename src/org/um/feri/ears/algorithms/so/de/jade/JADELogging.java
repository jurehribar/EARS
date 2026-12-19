package org.um.feri.ears.algorithms.so.de.jade;

import org.um.feri.ears.algorithms.AlgorithmInfo;
import org.um.feri.ears.problems.NumberSolution;
import org.um.feri.ears.problems.Solution;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;

/**
 * JADE variant that records the parents of every trial vector for
 * exploration/exploitation analysis (enable it with {@code task.enableAncestorLogging()}).
 * <p>
 * Parents are the same as in JADELogging from the exploration-and-exploitation project:
 * target x_i, x_r1, x_r2 (population or archive) and the selected p-best.
 * With {@code targetParentOnly = true} only the target vector is logged as the parent
 * (the "OldNew" variant, as in DELogging).
 */
public class JADELogging extends JADE {

    private final boolean targetParentOnly;

    public JADELogging() {
        this(30);
    }

    public JADELogging(int popSize) {
        this(popSize, .05, .1);
    }

    public JADELogging(int popSize, double p, double c) {
        this(popSize, p, c, false);
    }

    public JADELogging(int popSize, double p, double c, boolean targetParentOnly) {
        super(popSize, p, c);
        this.targetParentOnly = targetParentOnly;
        initLoggingInfo();
    }

    private void initLoggingInfo() {
        String id = "JADE" + (targetParentOnly ? "OldNew" : "") + "Logging";
        ai = new AlgorithmInfo(id, "JADE with ancestry logging",
                "JADE with trial-vector parent logging for exploration/exploitation analysis.");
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
