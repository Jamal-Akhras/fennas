package io.github.jamalakhras.fennas.server.admin;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

final class ConfigDiff {

    private static final int CONTEXT = 3;
    private static final long MAX_CELLS = 4_000_000;

    private ConfigDiff() {}

    static String of(String before, String after) {
        if (before.equals(after)) {
            return "";
        }
        List<String> old = lines(before);
        List<String> next = lines(after);
        int start = 0;
        while (start < old.size() && start < next.size() && old.get(start).equals(next.get(start))) {
            start++;
        }
        int end = 0;
        while (end < old.size() - start
                && end < next.size() - start
                && old.get(old.size() - 1 - end).equals(next.get(next.size() - 1 - end))) {
            end++;
        }
        List<Line> all = new ArrayList<>();
        old.subList(0, start).forEach(line -> all.add(new Line(' ', line)));
        all.addAll(changes(old.subList(start, old.size() - end), next.subList(start, next.size() - end)));
        old.subList(old.size() - end, old.size()).forEach(line -> all.add(new Line(' ', line)));
        return hunks(all);
    }

    private static List<String> lines(String text) {
        List<String> lines = new ArrayList<>(Arrays.asList(text.split("\n", -1)));
        if (lines.getLast().isEmpty()) {
            lines.removeLast();
        }
        return lines;
    }

    private static List<Line> changes(List<String> old, List<String> next) {
        List<Line> lines = new ArrayList<>();
        if ((long) old.size() * next.size() > MAX_CELLS) {
            old.forEach(line -> lines.add(new Line('-', line)));
            next.forEach(line -> lines.add(new Line('+', line)));
            return lines;
        }
        int[][] common = new int[old.size() + 1][next.size() + 1];
        for (int i = old.size() - 1; i >= 0; i--) {
            for (int j = next.size() - 1; j >= 0; j--) {
                common[i][j] = old.get(i).equals(next.get(j))
                        ? common[i + 1][j + 1] + 1
                        : Math.max(common[i + 1][j], common[i][j + 1]);
            }
        }
        int i = 0;
        int j = 0;
        while (i < old.size() && j < next.size()) {
            if (old.get(i).equals(next.get(j))) {
                lines.add(new Line(' ', old.get(i)));
                i++;
                j++;
            } else if (common[i + 1][j] >= common[i][j + 1]) {
                lines.add(new Line('-', old.get(i++)));
            } else {
                lines.add(new Line('+', next.get(j++)));
            }
        }
        while (i < old.size()) {
            lines.add(new Line('-', old.get(i++)));
        }
        while (j < next.size()) {
            lines.add(new Line('+', next.get(j++)));
        }
        return lines;
    }

    private static String hunks(List<Line> lines) {
        int size = lines.size();
        boolean[] shown = new boolean[size];
        int[] oldBefore = new int[size + 1];
        int[] newBefore = new int[size + 1];
        for (int i = 0; i < size; i++) {
            char sign = lines.get(i).sign();
            oldBefore[i + 1] = oldBefore[i] + (sign == '+' ? 0 : 1);
            newBefore[i + 1] = newBefore[i] + (sign == '-' ? 0 : 1);
            if (sign != ' ') {
                for (int near = Math.max(0, i - CONTEXT); near <= Math.min(size - 1, i + CONTEXT); near++) {
                    shown[near] = true;
                }
            }
        }
        StringBuilder diff = new StringBuilder();
        int i = 0;
        while (i < size) {
            if (!shown[i]) {
                i++;
                continue;
            }
            int from = i;
            StringBuilder body = new StringBuilder();
            while (i < size && shown[i]) {
                body.append(lines.get(i).sign()).append(lines.get(i).text()).append('\n');
                i++;
            }
            diff.append("@@ -")
                    .append(range(oldBefore[from], oldBefore[i] - oldBefore[from]))
                    .append(" +")
                    .append(range(newBefore[from], newBefore[i] - newBefore[from]))
                    .append(" @@\n")
                    .append(body);
        }
        return diff.toString();
    }

    private static String range(int before, int count) {
        return (count == 0 ? before : before + 1) + "," + count;
    }

    private record Line(char sign, String text) {}
}
