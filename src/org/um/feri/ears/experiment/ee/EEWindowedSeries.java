package org.um.feri.ears.experiment.ee;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Writes the 100-evaluation window ratios used by the original
 * exploration-and-exploitation article pipeline.
 */
final class EEWindowedSeries {

    static final int WINDOW_SIZE = 100;
    /** Wider windows for the stacked-area plot; 100-evaluation windows alternate between DE and local search in MDE. */
    static final int STACKED_WINDOW_SIZE = 2000;

    private EEWindowedSeries() {
    }

    /** Lower bound for the logarithmic best-error axis (an error of exactly 0 cannot be drawn on a log scale). */
    static final double LOG_FLOOR = 1e-16;

    static void write(Path seriesDir, String stem, List<EELogNode> nodes, double optimum) throws IOException {
        List<Window> windows = calculate(nodes, WINDOW_SIZE);
        writeBest(seriesDir.resolve(stem + "-window-best.dat"), windows, optimum);
        writeAllTypesNormalized(seriesDir.resolve(stem + "-window-all-types-normalized.dat"), windows);
        writeAllTypesStacked(seriesDir.resolve(stem + "-window-all-types-normalized-stacked.dat"),
                calculate(nodes, STACKED_WINDOW_SIZE));
        writeExplorationRatios(seriesDir.resolve(stem + "-window-exploration-ratios.dat"), windows);
        writeExplorationExploitationRatios(
                seriesDir.resolve(stem + "-window-exploration-exploitation-ratios.dat"), windows);
        writeGnuplotScripts(seriesDir, stem);
    }

    static List<Window> calculate(List<EELogNode> nodes, int windowSize) {
        if (windowSize <= 0) {
            throw new IllegalArgumentException("Window size must be positive");
        }

        List<EELogNode> ordered = new ArrayList<>(nodes);
        ordered.sort(Comparator.comparingLong(EELogNode::getId));
        List<Window> windows = new ArrayList<>();

        int successfulExploration = 0;
        int failedExploration = 0;
        int deceptiveExploration = 0;
        int successfulRejection = 0;
        int successfulExploitation = 0;
        int unsuccessfulExploitation = 0;
        int nodesInWindow = 0;
        long processedNodes = 0;
        double bestFitness = Double.POSITIVE_INFINITY;

        for (EELogNode node : ordered) {
            nodesInWindow++;
            processedNodes++;
            bestFitness = Math.min(bestFitness, node.getFitness());
            switch (node.getType()) {
                case SUCCESSFUL_EXPLORATION:
                    successfulExploration++;
                    break;
                case FAILED_EXPLORATION:
                    failedExploration++;
                    break;
                case DECEPTIVE_EXPLORATION:
                    deceptiveExploration++;
                    break;
                case SUCCESSFUL_REJECTION:
                    successfulRejection++;
                    break;
                case SUCCESSFUL_EXPLOITATION:
                    successfulExploitation++;
                    break;
                case UNSUCCESSFUL_EXPLOITATION:
                    unsuccessfulExploitation++;
                    break;
                default:
                    break;
            }

            if (nodesInWindow == windowSize) {
                windows.add(new Window(processedNodes, nodesInWindow,
                        successfulExploration, failedExploration, deceptiveExploration, successfulRejection,
                        successfulExploitation, unsuccessfulExploitation, bestFitness));
                successfulExploration = 0;
                failedExploration = 0;
                deceptiveExploration = 0;
                successfulRejection = 0;
                successfulExploitation = 0;
                unsuccessfulExploitation = 0;
                nodesInWindow = 0;
            }
        }

        // The article pipeline emits complete 100-evaluation blocks only.
        return windows;
    }

    /**
     * Best-so-far fitness at the end of every window. best_error = best_fitness - f* (global optimum of the problem)
     * and is the value drawn on the logarithmic right axis of the window-all-types plot.
     */
    private static void writeBest(Path file, List<Window> windows, double optimum) throws IOException {
        try (BufferedWriter writer = Files.newBufferedWriter(file)) {
            writer.write("evaluation_end best_fitness best_error");
            writer.newLine();
            for (Window window : windows) {
                writer.write(String.format(Locale.US, "%d %.15e %.15e",
                        window.evaluationEnd(), window.bestFitness(), window.bestFitness() - optimum));
                writer.newLine();
            }
        }
    }

    /**
     * Gnuplot commands that add the best-so-far error (log scale, right axis) to a plot.
     * Style agreed for the convergence line: magenta, solid, with a white outline so it is visible on dark lines.
     */
    static String bestAxisSettings() {
        return "set ytics nomirror\n"
                + "set logscale y2\n"
                + "set format y2 '10^{%T}'\n"
                + "set y2tics\n"
                + "set y2label 'Best-so-far error f - f* (log)'\n";
    }

    static String bestLines(String bestData) {
        String using = "using 1:($3 > " + LOG_FLOOR + " ? $3 : " + LOG_FLOOR + ")";
        return "     '" + bestData + "' " + using + " axes x1y2 with lines linewidth 7 lc rgb 'white' notitle, \\\n"
                + "     '" + bestData + "' " + using + " axes x1y2 with lines linewidth 3.5 lc rgb '#ff00ff' title 'Best-so-far'\n";
    }

    /**
     * All six types as shares of all classified evaluations in the window (XPL + XPT = 1), so the true
     * exploration/exploitation proportion is visible. The existing window-all-types plot normalizes the
     * exploration types and the exploitation types separately (each group sums to 1).
     */
    private static void writeAllTypesNormalized(Path file, List<Window> windows) throws IOException {
        try (BufferedWriter writer = Files.newBufferedWriter(file)) {
            writer.write("evaluation_end successful_exploration failed_exploration deceptive_exploration successful_rejection successful_exploitation unsuccessful_exploitation");
            writer.newLine();
            // A group's lines are drawn only between its first and last non-empty window. Inside that range a
            // window without the group is a true 0 (0 / all evaluations); outside it the values are NaN, so
            // no line is drawn at 0 after the group has disappeared (e.g. after the last exploration).
            // Using NaN inside the range would hide isolated non-empty windows (gnuplot needs two neighbours).
            int firstXpl = -1, lastXpl = -1, firstXpt = -1, lastXpt = -1;
            for (int i = 0; i < windows.size(); i++) {
                if (windows.get(i).explorationCount() > 0) {
                    if (firstXpl < 0) firstXpl = i;
                    lastXpl = i;
                }
                if (windows.get(i).exploitationCount() > 0) {
                    if (firstXpt < 0) firstXpt = i;
                    lastXpt = i;
                }
            }
            for (int i = 0; i < windows.size(); i++) {
                Window window = windows.get(i);
                boolean xpl = firstXpl >= 0 && i >= firstXpl && i <= lastXpl;
                boolean xpt = firstXpt >= 0 && i >= firstXpt && i <= lastXpt;
                writer.write(String.format(Locale.US, "%d %.12f %.12f %.12f %.12f %.12f %.12f",
                        window.evaluationEnd(),
                        xpl ? window.shareOfClassified(window.successfulExploration) : Double.NaN,
                        xpl ? window.shareOfClassified(window.failedExploration) : Double.NaN,
                        xpl ? window.shareOfClassified(window.deceptiveExploration) : Double.NaN,
                        xpl ? window.shareOfClassified(window.successfulRejection) : Double.NaN,
                        xpt ? window.shareOfClassified(window.successfulExploitation) : Double.NaN,
                        xpt ? window.shareOfClassified(window.unsuccessfulExploitation) : Double.NaN));
                writer.newLine();
            }
        }
    }

    /**
     * Cumulative shares of all classified evaluations in STACKED_WINDOW_SIZE windows, drawn as stacked areas:
     * column 2 = SE_xpl, 3 = +FE_xpl, 4 = +DE_xpl, 5 = +SR_xpl (= XPL), 6 = +SE_xpt, 7 = +UE_xpt (= 1).
     */
    private static void writeAllTypesStacked(Path file, List<Window> windows) throws IOException {
        try (BufferedWriter writer = Files.newBufferedWriter(file)) {
            writer.write("evaluation_end cum_se_xpl cum_fe_xpl cum_de_xpl cum_sr_xpl cum_se_xpt cum_ue_xpt");
            writer.newLine();
            boolean first = true;
            for (Window window : windows) {
                double c1 = window.shareOfClassified(window.successfulExploration);
                double c2 = c1 + window.shareOfClassified(window.failedExploration);
                double c3 = c2 + window.shareOfClassified(window.deceptiveExploration);
                double c4 = c3 + window.shareOfClassified(window.successfulRejection);
                double c5 = c4 + window.shareOfClassified(window.successfulExploitation);
                double c6 = c5 + window.shareOfClassified(window.unsuccessfulExploitation);
                if (first) {
                    // repeat the first window at its start so the areas begin at evaluation 0
                    writer.write(String.format(Locale.US, "%d %.12f %.12f %.12f %.12f %.12f %.12f",
                            window.evaluationEnd() - window.nodeCount, c1, c2, c3, c4, c5, c6));
                    writer.newLine();
                    first = false;
                }
                writer.write(String.format(Locale.US, "%d %.12f %.12f %.12f %.12f %.12f %.12f",
                        window.evaluationEnd(), c1, c2, c3, c4, c5, c6));
                writer.newLine();
            }
        }
    }

    private static void writeExplorationRatios(Path file, List<Window> windows) throws IOException {
        try (BufferedWriter writer = Files.newBufferedWriter(file)) {
            writer.write("evaluation_end failed_exploration successful_exploration deceptive_exploration successful_rejection");
            writer.newLine();
            for (Window window : windows) {
                writer.write(String.format(Locale.US, "%d %.12f %.12f %.12f %.12f",
                        window.evaluationEnd(), window.failedExplorationRatio(),
                        window.successfulExplorationRatio(), window.deceptiveExplorationRatio(),
                        window.successfulRejectionRatio()));
                writer.newLine();
            }
        }
    }

    private static void writeExplorationExploitationRatios(Path file, List<Window> windows) throws IOException {
        try (BufferedWriter writer = Files.newBufferedWriter(file)) {
            writer.write("evaluation_end exploration exploitation successful_exploitation unsuccessful_exploitation");
            writer.newLine();
            for (Window window : windows) {
                writer.write(String.format(Locale.US, "%d %.12f %.12f %.12f %.12f",
                        window.evaluationEnd(), window.explorationRatio(), window.exploitationRatio(),
                        window.successfulExploitationRatio(), window.unsuccessfulExploitationRatio()));
                writer.newLine();
            }
        }
    }

    private static void writeGnuplotScripts(Path seriesDir, String stem) throws IOException {
        String explorationData = stem + "-window-exploration-ratios.dat";
        String overviewData = stem + "-window-exploration-exploitation-ratios.dat";
        String bestData = stem + "-window-best.dat";

        try (BufferedWriter writer = Files.newBufferedWriter(seriesDir.resolve(stem + "-window-exploration-types.plt"))) {
            writePlotHeader(writer, stem + "-window-exploration-types.png");
            writer.write(bestAxisSettings());
            writer.write("plot '" + explorationData + "' using 1:2 with lines linewidth 2 lc rgb 'blue' title 'FailedExpl', \\\n");
            writer.write("     '" + explorationData + "' using 1:3 with lines linewidth 2 lc rgb 'red' title 'SuccesExpl', \\\n");
            writer.write("     '" + explorationData + "' using 1:4 with lines linewidth 2 lc rgb 'green' title 'DeceptiveExpl', \\\n");
            writer.write("     '" + explorationData + "' using 1:5 with lines linewidth 2 lc rgb 'orange' title 'SuccesfullReject', \\\n");
            writer.write(bestLines(bestData));
        }

        try (BufferedWriter writer = Files.newBufferedWriter(seriesDir.resolve(stem + "-window-xpl-xpt.plt"))) {
            writePlotHeader(writer, stem + "-window-xpl-xpt.png");
            writer.write(bestAxisSettings());
            writer.write("plot '" + overviewData + "' using 1:2 with lines linewidth 2 lc rgb 'red' title 'Exploration', \\\n");
            writer.write("     '" + overviewData + "' using 1:3 with lines linewidth 2 lc rgb 'blue' title 'Exploitation', \\\n");
            writer.write(bestLines(bestData));
        }

        try (BufferedWriter writer = Files.newBufferedWriter(seriesDir.resolve(stem + "-window-exploitation-types.plt"))) {
            writePlotHeader(writer, stem + "-window-exploitation-types.png");
            writer.write(bestAxisSettings());
            writer.write("plot '" + overviewData + "' using 1:4 with lines linewidth 2 lc rgb 'black' title 'Successful exploitation', \\\n");
            writer.write("     '" + overviewData + "' using 1:5 with lines linewidth 2 lc rgb 'gray' title 'Unsuccessful exploitation', \\\n");
            writer.write(bestLines(bestData));
        }

        // Article-style view: all six exploration/exploitation outcome ratios
        // are displayed together using the color convention from the paper.
        try (BufferedWriter writer = Files.newBufferedWriter(seriesDir.resolve(stem + "-window-all-types.plt"))) {
            writePlotHeader(writer, stem + "-window-all-types.png");
            writer.write(bestAxisSettings());
            // Same fixed drawing order as window-all-types-normalized: UE_xpt, SE_xpt, SR_xpl, FE_xpl, SE_xpl, DE_xpl.
            writer.write("plot '" + overviewData + "' using 1:5 with lines linewidth 2 lc rgb 'gray' title 'Unsuccessful exploitation', \\\n");
            writer.write("     '" + overviewData + "' using 1:4 with lines linewidth 2 lc rgb 'black' title 'Successful exploitation', \\\n");
            writer.write("     '" + explorationData + "' using 1:5 with lines linewidth 2 lc rgb 'orange' title 'Successful rejection', \\\n");
            writer.write("     '" + explorationData + "' using 1:2 with lines linewidth 2 lc rgb 'blue' title 'Failed exploration', \\\n");
            writer.write("     '" + explorationData + "' using 1:3 with lines linewidth 2 lc rgb 'red' title 'Successful exploration', \\\n");
            writer.write("     '" + explorationData + "' using 1:4 with lines linewidth 2 lc rgb 'green' title 'Deceptive exploration', \\\n");
            writer.write(bestLines(bestData));
        }

        // Same six types, but as shares of all evaluations in the window (XPL + XPT = 1).
        String normalizedData = stem + "-window-all-types-normalized.dat";
        try (BufferedWriter writer = Files.newBufferedWriter(seriesDir.resolve(stem + "-window-all-types-normalized.plt"))) {
            writePlotHeader(writer, stem + "-window-all-types-normalized.png");
            writer.write(bestAxisSettings());
            // Drawing order agreed with prof. Mernik: the usually most frequent types first, the rarest last (on top):
            // UE_xpt, SE_xpt, then SR_xpl, FE_xpl, SE_xpl, DE_xpl. The order is fixed so plots stay comparable.
            writer.write("plot '" + normalizedData + "' using 1:7 with lines linewidth 2 lc rgb 'gray' title 'UE_xpt', \\\n");
            writer.write("     '" + normalizedData + "' using 1:6 with lines linewidth 2 lc rgb 'black' title 'SE_xpt', \\\n");
            writer.write("     '" + normalizedData + "' using 1:5 with lines linewidth 2 lc rgb 'orange' title 'SR_xpl', \\\n");
            writer.write("     '" + normalizedData + "' using 1:3 with lines linewidth 2 lc rgb 'blue' title 'FE_xpl', \\\n");
            writer.write("     '" + normalizedData + "' using 1:2 with lines linewidth 2 lc rgb 'red' title 'SE_xpl', \\\n");
            writer.write("     '" + normalizedData + "' using 1:4 with lines linewidth 2 lc rgb 'green' title 'DE_xpl', \\\n");
            writer.write(bestLines(bestData));
        }

        // Stacked areas of the same shares in wider windows (STACKED_WINDOW_SIZE), bottom to top:
        // SE_xpl, FE_xpl, DE_xpl, SR_xpl, SE_xpt, UE_xpt.
        String stackedData = stem + "-window-all-types-normalized-stacked.dat";
        try (BufferedWriter writer = Files.newBufferedWriter(seriesDir.resolve(stem + "-window-all-types-normalized-stacked.plt"))) {
            writePlotHeader(writer, stem + "-window-all-types-normalized-stacked.png");
            writer.write("set xlabel 'Evaluation index (" + STACKED_WINDOW_SIZE + "-evaluation windows)'\n");
            writer.write("set ylabel 'Share of all evaluations'\n");
            writer.write("set yrange [0:1]\n");
            writer.write(bestAxisSettings());
            writer.write("plot '" + stackedData + "' using 1:(0):2 with filledcurves lc rgb 'red' title 'SE_xpl', \\\n");
            writer.write("     '" + stackedData + "' using 1:2:3 with filledcurves lc rgb 'blue' title 'FE_xpl', \\\n");
            writer.write("     '" + stackedData + "' using 1:3:4 with filledcurves lc rgb 'green' title 'DE_xpl', \\\n");
            writer.write("     '" + stackedData + "' using 1:4:5 with filledcurves lc rgb 'orange' title 'SR_xpl', \\\n");
            writer.write("     '" + stackedData + "' using 1:5:6 with filledcurves lc rgb 'black' title 'SE_xpt', \\\n");
            writer.write("     '" + stackedData + "' using 1:6:7 with filledcurves lc rgb '#bbbbbb' title 'UE_xpt', \\\n");
            writer.write(bestLines(bestData));
        }
    }

    private static void writePlotHeader(BufferedWriter writer, String outputFile) throws IOException {
        writer.write("set term pngcairo size 1200,800\n");
        writer.write("set output '" + outputFile + "'\n");
        writer.write("set xlabel 'Evaluation index (100-evaluation windows)'\n");
        writer.write("set ylabel 'Ratio'\n");
        // Keep ratios at exactly 0 and 1 visibly separated from the plot border.
        writer.write("set yrange [-0.02:1.02]\n");
        writer.write("set ytics 0,0.2,1\n");
        writer.write("set grid ytics lc rgb '#dddddd' linewidth 1\n");
        // No legend on the plots: colours and symbols are described once in the text (as in the published articles).
        writer.write("set key off\n");
    }

    static final class Window {
        private final long evaluationEnd;
        private final int nodeCount;
        private final int successfulExploration;
        private final int failedExploration;
        private final int deceptiveExploration;
        private final int successfulRejection;
        private final int successfulExploitation;
        private final int unsuccessfulExploitation;
        private final double bestFitness;

        Window(long evaluationEnd, int nodeCount, int successfulExploration, int failedExploration,
               int deceptiveExploration, int successfulRejection, int successfulExploitation,
               int unsuccessfulExploitation, double bestFitness) {
            this.bestFitness = bestFitness;
            this.evaluationEnd = evaluationEnd;
            this.nodeCount = nodeCount;
            this.successfulExploration = successfulExploration;
            this.failedExploration = failedExploration;
            this.deceptiveExploration = deceptiveExploration;
            this.successfulRejection = successfulRejection;
            this.successfulExploitation = successfulExploitation;
            this.unsuccessfulExploitation = unsuccessfulExploitation;
        }

        long evaluationEnd() { return evaluationEnd; }

        double bestFitness() { return bestFitness; }

        double explorationRatio() { return ratio(explorationCount(), nodeCount); }

        double exploitationRatio() { return 1.0 - explorationRatio(); }

        double successfulExplorationRatio() { return ratio(successfulExploration, explorationCount()); }

        double failedExplorationRatio() { return ratio(failedExploration, explorationCount()); }

        double deceptiveExplorationRatio() { return ratio(deceptiveExploration, explorationCount()); }

        double successfulRejectionRatio() { return ratio(successfulRejection, explorationCount()); }

        // NaN (not drawn by gnuplot) when the window has no exploitation, the same as the exploration ratios
        // when the window has no exploration: XPT = 0 must not be shown as SE_xpt = UE_xpt = 0.
        double successfulExploitationRatio() { return ratio(successfulExploitation, exploitationCount()); }

        double unsuccessfulExploitationRatio() { return ratio(unsuccessfulExploitation, exploitationCount()); }

        double shareOfClassified(int count) {
            int classified = explorationCount() + exploitationCount();
            return classified == 0 ? 0.0 : (double) count / classified;
        }

        int explorationCount() {
            return successfulExploration + failedExploration + deceptiveExploration + successfulRejection;
        }

        int exploitationCount() {
            return successfulExploitation + unsuccessfulExploitation;
        }

        private static double ratio(int numerator, int denominator) {
            return (double) numerator / denominator;
        }

    }
}
