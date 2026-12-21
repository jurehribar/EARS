package org.um.feri.ears.experiment.ee;

public final class EEMetrics {

    private int successfulExploration;
    private int successfulRejection;
    private int deceptiveExploration;
    private int failedExploration;
    private int successfulExploitation;
    private int unsuccessfulExploitation;
    private int totalNodes;
    private int rootNodes;
    private long localSearchEvaluations;
    private double bestFitness = Double.POSITIVE_INFINITY;
    private long bestFitnessEvaluation;

    public void add(ExplorationType type) {
        switch (type) {
            case SUCCESSFUL_EXPLORATION:
                successfulExploration++;
                break;
            case SUCCESSFUL_REJECTION:
                successfulRejection++;
                break;
            case DECEPTIVE_EXPLORATION:
                deceptiveExploration++;
                break;
            case FAILED_EXPLORATION:
                failedExploration++;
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
    }

    public void observeNode(boolean root) {
        totalNodes++;
        if (root) {
            rootNodes++;
        }
    }

    public void addLocalSearchEvaluations(long evaluations) { localSearchEvaluations += evaluations; }
    /** Records a fitness value; the evaluation index is kept when the best fitness strictly improves. */
    public void observeFitness(double fitness, long evaluation) {
        if (fitness < bestFitness) {
            bestFitness = fitness;
            bestFitnessEvaluation = evaluation;
        }
    }

    public int getExploration() { return successfulExploration + successfulRejection + deceptiveExploration + failedExploration; }
    public int getExploitation() { return successfulExploitation + unsuccessfulExploitation; }
    public int getClassifiedEvents() { return getExploration() + getExploitation(); }

    public double ratio(int count, int denominator) { return denominator == 0 ? 0.0 : (double) count / denominator; }
    public double getExplorationRatio() { return ratio(rootNodes + getExploration(), totalNodes); }
    public double getExploitationRatio() { return 1.0 - getExplorationRatio(); }
    public double getSuccessfulExplorationRatio() { return ratio(successfulExploration, getExploration()); }
    public double getSuccessfulRejectionRatio() { return ratio(successfulRejection, getExploration()); }
    public double getDeceptiveExplorationRatio() { return ratio(deceptiveExploration, getExploration()); }
    public double getFailedExplorationRatio() { return ratio(failedExploration, getExploration()); }
    public double getSuccessfulExploitationRatio() { return ratio(successfulExploitation, getExploitation()); }
    public double getUnsuccessfulExploitationRatio() { return ratio(unsuccessfulExploitation, getExploitation()); }

    public int getSuccessfulExploration() { return successfulExploration; }
    public int getSuccessfulRejection() { return successfulRejection; }
    public int getDeceptiveExploration() { return deceptiveExploration; }
    public int getFailedExploration() { return failedExploration; }
    public int getSuccessfulExploitation() { return successfulExploitation; }
    public int getUnsuccessfulExploitation() { return unsuccessfulExploitation; }
    public long getLocalSearchEvaluations() { return localSearchEvaluations; }
    public double getBestFitness() { return bestFitness; }
    /** Evaluation index within the run (1-based) at which the best fitness was last improved (BestFitInFEs). */
    public double getBestFitnessEvaluation() { return bestFitnessEvaluation; }
}
