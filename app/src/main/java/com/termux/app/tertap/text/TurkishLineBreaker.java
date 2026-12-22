package com.termux.app.tertap.text;

import java.util.*;

/** Width is supplied by TextPaint in the app and a deterministic ruler in JVM tests. */
public final class TurkishLineBreaker {
    public interface Measure { float width(String text, int start, int end); }

    public static final class Run {
        public final int start, end;
        public final float x, width;
        public final boolean hyphen;

        Run(int start, int end, float x, float width, boolean hyphen) {
            this.start = start;
            this.end = end;
            this.x = x;
            this.width = width;
            this.hyphen = hyphen;
        }
    }

    public static final class Line {
        public final List<Run> runs = new ArrayList<>();
        private final float left;
        private float used;

        Line(float indent) { left = used = indent; }

        void add(int start, int end, float x, float width, boolean dash) {
            runs.add(new Run(start, end, x, width, dash));
            used = x + width;
        }

        public float position(int index, float width, char align, boolean last) {
            float slack = Math.max(0, width - used);
            float x = runs.get(index).x;
            if (align == 'R') return x + slack;
            if (align == 'C') return x + slack / 2;
            if (align == 'J' && !last && runs.size() > 1) return x + slack * index / (runs.size() - 1);
            return x;
        }
    }

    private final TurkishHyphenator patterns;
    private final Measure measure;

    public TurkishLineBreaker(TurkishHyphenator patterns, Measure measure) {
        this.patterns = patterns;
        this.measure = measure;
    }

    public List<Line> wrap(String text, float width, float indent, boolean enabled) {
        List<Line> lines = new ArrayList<>();
        Line line = new Line(Math.min(indent, Math.max(0, width - 1)));
        float dashWidth = measure.width("-", 0, 1);
        int pos = 0;
        while (pos < text.length()) {
            int gap = pos;
            while (pos < text.length() && Character.isWhitespace(text.charAt(pos))) pos++;
            if (pos == text.length()) break;
            int start = pos;
            while (pos < text.length() && !Character.isWhitespace(text.charAt(pos))) pos++;
            int end = pos;
            List<Integer> cuts = null;
            int cutIndex = 0;
            for (int from = start; from < end;) {
                float x = line.used;
                if (!line.runs.isEmpty() || gap == 0 && from == start)
                    x += measure.width(text, gap, start);
                int fit = fittingEnd(text, from, end, width - x);
                if (fit == end) {
                    line.add(from, end, x, measure.width(text, from, end), false);
                    break;
                }
                int best = from;
                boolean dash = false;
                if (enabled) {
                    if (cuts == null) cuts = patterns.breaks(text.substring(start, end));
                    while (cutIndex < cuts.size() && start + cuts.get(cutIndex) < from + 2) cutIndex++;
                    for (int i = cutIndex; i < cuts.size(); i++) {
                        int cut = start + cuts.get(i);
                        if (cut > fit) break;
                        boolean needs = TurkishHyphenator.needsHyphen(text, cut);
                        if (x + measure.width(text, from, cut) + (needs ? dashWidth : 0) <= width) {
                            best = cut;
                            dash = needs;
                        }
                    }
                }
                if (best == from && line.runs.isEmpty()) {
                    // Even a viewport narrower than one glyph must make progress.
                    best = fit > from ? fit : text.offsetByCodePoints(from, 1);
                    if (fit == from) x = line.left;
                }
                if (best > from) {
                    line.add(from, best, x, measure.width(text, from, best) + (dash ? dashWidth : 0), dash);
                    from = best;
                }
                lines.add(line);
                line = new Line(0);
            }
        }
        if (!line.runs.isEmpty() || lines.isEmpty()) lines.add(line);
        return lines;
    }

    // Limit measurement to a line-sized prefix even for very long unbroken tokens.
    private int fittingEnd(String text, int start, int end, float room) {
        int lo = start, hi = Math.min(start + 16, end);
        while (measure.width(text, start, hi) <= room) {
            if (hi == end) return hi;
            lo = hi;
            hi = Math.min(end, hi + hi - start);
        }
        while (hi - lo > 1) {
            int mid = lo + (hi - lo) / 2;
            if (measure.width(text, start, mid) <= room) lo = mid;
            else hi = mid;
        }
        if (lo > start && Character.isLowSurrogate(text.charAt(lo))) lo--;
        return lo;
    }
}
