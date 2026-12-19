package org.um.feri.ears.algorithms.so.de.lshade;

import org.um.feri.ears.algorithms.AlgorithmInfo;
import org.um.feri.ears.problems.NumberSolution;
import org.um.feri.ears.problems.Solution;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;

/**
 * LSHADE variant that records the parents of every trial vector for
 * exploration/exploitation analysis (enable it with {@code task.enableAncestorLogging()}).
 * <p>
 * Parents are the same as in LSHADELogging from the exploration-and-exploitation project:
 * target, p-best, x_r1 and x_r2 (population or archive).
 * With {@code targetParentOnly = true} only the target vector is logged as the parent
 * (the "OldNew" variant, as in DELogging).
 */
public class LSHADELogging extends LSHADE {

    private final boolean targetParentOnly;

    public LSHADELogging() {
        super();
        this.targetParentOnly = false;
        initLoggingInfo();
    }

    public LSHADELogging(int initialPopSize) {
        this(initialPopSize, false);
    }

    public LSHADELogging(int initialPopSize, boolean targetParentOnly) {
        super(initialPopSize);
        this.targetParentOnly = targetParentOnly;
        initLoggingInfo();
    }

    private void initLoggingInfo() {
        String id = "LSHADE" + (targetParentOnly ? "OldNew" : "") + "Logging";
        ai = new AlgorithmInfo(id, "LSHADE with ancestry logging",
                "LSHADE with trial-vector parent logging for exploration/exploitation analysis.");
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
