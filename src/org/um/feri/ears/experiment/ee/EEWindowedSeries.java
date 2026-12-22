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

    private EEWindowedSeries() {
    }

    /** Lower bound for the logarithmic best-error axis (an error of exactly 0 cannot be drawn on a log scale). */
    static final double LOG_FLOOR = 1e-16;

    static void write(Path seriesDir, String stem, List<EELogNode> nodes, double optimum) throws IOException {
        List<Window> windows = calculate(nodes, WINDOW_SIZE);
        writeBest(seriesDir.resolve(stem + "-window-best.dat"), windows, optimum);
        writeAllTypesNormalized(seriesDir.resolve(stem + "-window-all-types-normalized.dat"), windows);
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
            for (Window window : windows) {
                writer.write(String.format(Locale.US, "%d %.12f %.12f %.12f %.12f %.12f %.12f",
                        window.evaluationEnd(),
                        window.shareOfClassified(window.successfulExploration),
                        window.shareOfClassified(window.failedExploration),
                        window.shareOfClassified(window.deceptiveExploration),
                        window.shareOfClassified(window.successfulRejection),
                        window.shareOfClassified(window.successfulExploitation),
                        window.shareOfClassified(window.unsuccessfulExploitation)));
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
            writer.write("plot '" + explorationData + "' using 1:2 with lines linewidth 2 lc rgb 'blue' title 'Failed exploration', \\\n");
            writer.write("     '" + explorationData + "' using 1:3 with lines linewidth 2 lc rgb 'red' title 'Successful exploration', \\\n");
            writer.write("     '" + explorationData + "' using 1:4 with lines linewidth 2 lc rgb 'green' title 'Deceptive exploration', \\\n");
            writer.write("     '" + explorationData + "' using 1:5 with lines linewidth 2 lc rgb 'orange' title 'Successful rejection', \\\n");
            writer.write("     '" + overviewData + "' using 1:4 with lines linewidth 2 lc rgb 'black' title 'Successful exploitation', \\\n");
            writer.write("     '" + overviewData + "' using 1:5 with lines linewidth 2 lc rgb 'gray' title 'Unsuccessful exploitation', \\\n");
            writer.write(bestLines(bestData));
        }

        // Same six types, but as shares of all evaluations in the window (XPL + XPT = 1).
        String normalizedData = stem + "-window-all-types-normalized.dat";
        try (BufferedWriter writer = Files.newBufferedWriter(seriesDir.resolve(stem + "-window-all-types-normalized.plt"))) {
            writePlotHeader(writer, stem + "-window-all-types-normalized.png");
            writer.write(bestAxisSettings());
            writer.write("plot '" + normalizedData + "' using 1:6 with lines linewidth 2 lc rgb 'black' title 'SE_xpt', \\\n");
            writer.write("     '" + normalizedData + "' using 1:7 with lines linewidth 2 lc rgb 'gray' title 'UE_xpt', \\\n");
            writer.write("     '" + normalizedData + "' using 1:3 with lines linewidth 2 lc rgb 'blue' title 'FE_xpl', \\\n");
            writer.write("     '" + normalizedData + "' using 1:2 with lines linewidth 2 lc rgb 'red' title 'SE_xpl', \\\n");
            writer.write("     '" + normalizedData + "' using 1:4 with lines linewidth 2 lc rgb 'green' title 'DE_xpl', \\\n");
            writer.write("     '" + normalizedData + "' using 1:5 with lines linewidth 2 lc rgb 'orange' title 'SR_xpl', \\\n");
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

        double successfulExploitationRatio() { return ratioOrZero(successfulExploitation, exploitationCount()); }

        double unsuccessfulExploitationRatio() { return ratioOrZero(unsuccessfulExploitation, exploitationCount()); }

        double shareOfClassified(int count) {
            int classified = explorationCount() + exploitationCount();
            return classified == 0 ? 0.0 : (double) count / classified;
        }

        private int explorationCount() {
            return successfulExploration + failedExploration + deceptiveExploration + successfulRejection;
        }

        private int exploitationCount() {
            return successfulExploitation + unsuccessfulExploitation;
        }

        private static double ratio(int numerator, int denominator) {
            return (double) numerator / denominator;
        }

        private static double ratioOrZero(int numerator, int denominator) {
            return denominator == 0 ? 0.0 : ratio(numerator, denominator);
        }
    }
}
