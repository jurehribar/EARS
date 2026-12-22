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
 * Per-evaluation relative fitness and relative basin values with scatter plots, following the
 * RelativeFit / RelativeBasin graphs of the exploration-and-exploitation predecessor
 * (EARSExploreGraphsExplTypeDEPaper). Every point is one evaluation, coloured by its
 * exploration/exploitation type; the best-so-far line is drawn on the logarithmic right axis.
 */
final class EERelativeSeries {

    private EERelativeSeries() {
    }

    static void write(Path seriesDir, String stem, List<EELogNode> nodes) throws IOException {
        writeData(seriesDir.resolve(stem + "-relative.dat"), nodes);
        writeGnuplotScripts(seriesDir, stem);
    }

    private static void writeData(Path file, List<EELogNode> nodes) throws IOException {
        List<EELogNode> ordered = new ArrayList<>(nodes);
        ordered.sort(Comparator.comparingLong(EELogNode::getId));
        try (BufferedWriter writer = Files.newBufferedWriter(file)) {
            writer.write("# evaluation type relative_fitness relative_basin");
            writer.newLine();
            long evaluation = 0;
            for (EELogNode node : ordered) {
                evaluation++; // evaluation index within the run (log IDs continue across runs)
                String code = typeCode(node.getType());
                if (code == null || Double.isNaN(node.getRelativeFitness())) {
                    continue;
                }
                writer.write(String.format(Locale.US, "%d %s %.8e %.8e", evaluation, code,
                        node.getRelativeFitness(), node.getRelativeBasin()));
                writer.newLine();
            }
        }
    }

    static String typeCode(ExplorationType type) {
        switch (type) {
            case SUCCESSFUL_EXPLORATION: return "SE";
            case FAILED_EXPLORATION: return "FE";
            case DECEPTIVE_EXPLORATION: return "DE";
            case SUCCESSFUL_REJECTION: return "SR";
            case SUCCESSFUL_EXPLOITATION: return "SX";
            case UNSUCCESSFUL_EXPLOITATION: return "UX";
            default: return null;
        }
    }

    private static void writeGnuplotScripts(Path seriesDir, String stem) throws IOException {
        String data = stem + "-relative.dat";
        String bestData = stem + "-window-best.dat";

        // Exploration types, relative fitness (paper figure: blue = failed, red = successful exploration).
        try (BufferedWriter writer = Files.newBufferedWriter(seriesDir.resolve(stem + "-relative-fitness.plt"))) {
            writeHeader(writer, stem + "-relative-fitness.png", "Relative fitness (child vs. parent)");
            writer.write("plot " + points(data, 3, "FE", "blue", "Failed exploration").substring(5));
            writer.write(points(data, 3, "SR", "orange", "Successful rejection"));
            writer.write(points(data, 3, "DE", "green", "Deceptive exploration"));
            writer.write(points(data, 3, "SE", "red", "Successful exploration"));
            writer.write(EEWindowedSeries.bestLines(bestData));
        }

        // Exploitation types, relative fitness.
        try (BufferedWriter writer = Files.newBufferedWriter(seriesDir.resolve(stem + "-relative-fitness-exploitation.plt"))) {
            writeHeader(writer, stem + "-relative-fitness-exploitation.png", "Relative fitness (child vs. parent)");
            writer.write("plot " + points(data, 3, "UX", "gray", "Unsuccessful exploitation").substring(5));
            writer.write(points(data, 3, "SX", "black", "Successful exploitation"));
            writer.write(EEWindowedSeries.bestLines(bestData));
        }

        // Exploration types, relative basin (attractor fitness of child vs. parent).
        try (BufferedWriter writer = Files.newBufferedWriter(seriesDir.resolve(stem + "-relative-basin.plt"))) {
            writeHeader(writer, stem + "-relative-basin.png", "Relative basin (attractor of child vs. parent)");
            writer.write("plot " + points(data, 4, "FE", "blue", "Failed exploration").substring(5));
            writer.write(points(data, 4, "SR", "orange", "Successful rejection"));
            writer.write(points(data, 4, "DE", "green", "Deceptive exploration"));
            writer.write(points(data, 4, "SE", "red", "Successful exploration"));
            writer.write(EEWindowedSeries.bestLines(bestData));
        }
    }

    private static String points(String data, int column, String code, String color, String title) {
        return "     '" + data + "' using 1:(strcol(2) eq '" + code + "' ? $" + column + " : 1/0)"
                + " with points pointtype 5 pointsize 0.2 lc rgb '" + color + "' title '" + title + "', \\\n";
    }

    private static void writeHeader(BufferedWriter writer, String outputFile, String yLabel) throws IOException {
        writer.write("set term pngcairo size 1200,800\n");
        writer.write("set output '" + outputFile + "'\n");
        writer.write("set xlabel 'Evaluation index'\n");
        writer.write("set ylabel '" + yLabel + "'\n");
        writer.write("set yrange [0:1.02]\n");
        writer.write("set ytics 0,0.1,1\n");
        writer.write("set grid ytics lc rgb '#dddddd' linewidth 1\n");
        writer.write("set key off\n");
        writer.write(EEWindowedSeries.bestAxisSettings());
    }
}
