package com.lazydevs.agents.eval.dataset;

import java.util.List;

/** Thrown when a dataset has malformed rows. Every problem names its line number. */
public class DatasetException extends IllegalArgumentException {
    private static final long serialVersionUID = 1L;
    private final List<String> problems;

    public DatasetException(List<String> problems) {
        this("Dataset", problems);
    }

    /** @param dataset what to call the dataset, such as its file name */
    public DatasetException(String dataset, List<String> problems) {
        super(dataset + " has " + problems.size() + " problem(s):\n  " + String.join("\n  ", problems));
        this.problems = List.copyOf(problems);
    }

    public List<String> problems() {
        return problems;
    }
}
