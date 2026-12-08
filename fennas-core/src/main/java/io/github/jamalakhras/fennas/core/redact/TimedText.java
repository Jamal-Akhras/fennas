package io.github.jamalakhras.fennas.core.redact;

final class TimedText implements CharSequence {

    private static final int CHECK_EVERY = 1024;

    private final String detector;
    private final String text;
    private final ScanBudget budget;
    private int reads;

    TimedText(String detector, String text, ScanBudget budget) {
        this.detector = detector;
        this.text = text;
        this.budget = budget;
    }

    @Override
    public char charAt(int index) {
        if (++reads % CHECK_EVERY == 0 && budget.spent()) {
            throw new ScanTimeoutException(detector);
        }
        return text.charAt(index);
    }

    @Override
    public int length() {
        return text.length();
    }

    @Override
    public CharSequence subSequence(int start, int end) {
        return text.subSequence(start, end);
    }

    @Override
    public String toString() {
        return text;
    }
}
