package com.termux.app.tertap.text;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Liang pattern trie. All public offsets count UTF-16 units in the original token. */
public final class TurkishHyphenator {
    private static final Locale TR = new Locale("tr", "TR");
    private static final int MIN = 2;
    // Explicit project exception requested as elek-trik. The upstream
    // patterns alone give elekt-rik. Keys are lower-case Turkish words.
    private static final Map<String, Integer> EXCEPTIONS = Collections.singletonMap("elektrik", 4);
    private static final class Node {
        final Map<Character, Node> children = new HashMap<>();
        byte[] weights;
    }

    private final Node root = new Node();

    public TurkishHyphenator(InputStream input) throws IOException {
        this(new InputStreamReader(input, StandardCharsets.UTF_8));
    }

    public TurkishHyphenator(Reader input) throws IOException {
        BufferedReader reader = new BufferedReader(input);
        String line;
        while ((line = reader.readLine()) != null) {
            int comment = line.indexOf('%');
            if (comment >= 0) line = line.substring(0, comment);
            for (String pattern : line.trim().split("\\s+")) {
                if (!pattern.isEmpty()) add(pattern);
            }
        }
        if (root.children.isEmpty()) throw new IOException("Empty hyphenation table");
    }

    private void add(String pattern) {
        Node node = root;
        int gap = 0;
        byte[] weights = new byte[pattern.length() + 1];
        for (int i = 0; i < pattern.length(); i++) {
            char c = pattern.charAt(i);
            if (c >= '0' && c <= '9') weights[gap] = (byte) (c - '0');
            else {
                Node child = node.children.get(c);
                if (child == null) node.children.put(c, child = new Node());
                node = child;
                gap++;
            }
        }
        if (node.weights == null) node.weights = new byte[gap + 1];
        for (int i = 0; i <= gap; i++)
            node.weights[i] = (byte) Math.max(node.weights[i], weights[i]);
    }

    private void match(String part, int base, List<Integer> result) {
        String word = part.toLowerCase(TR);
        String padded = "." + word + ".";
        byte[] scores = new byte[padded.length() + 1];
        for (int i = 0; i < padded.length(); i++) {
            Node node = root;
            for (int j = i; j < padded.length(); j++) {
                node = node.children.get(padded.charAt(j));
                if (node == null) break;
                if (node.weights == null) continue;
                for (int k = 0; k < node.weights.length; k++)
                    scores[i+k] = (byte) Math.max(scores[i+k], node.weights[k]);
            }
        }
        Integer exception = EXCEPTIONS.get(word);
        for (int cut = MIN; cut <= word.length() - MIN; cut++) {
            if (exception == null ? scores[cut + 1] % 2 == 1 : cut == exception) result.add(base + cut);
        }
    }

    public List<Integer> breaks(String token) {
        List<Integer> result = new ArrayList<>();
        int i = 0;
        while (i < token.length()) {
            if (!Character.isLetterOrDigit(token.charAt(i))) { i++; continue; }
            int start = i;
            while (i < token.length() && Character.isLetterOrDigit(token.charAt(i))) i++;
            if (i - start >= MIN * 2) match(token.substring(start, i), start, result);
            if (i - start >= MIN && i + MIN < token.length() && !needsHyphen(token, i + 1)
                    && Character.isLetter(token.charAt(i + 1)) && Character.isLetter(token.charAt(i + 2)))
                result.add(i + 1);
        }
        return result;
    }

    public static boolean needsHyphen(String token, int offset) {
        char c = token.charAt(offset - 1);
        return c != '\'' && c != '’' && c != 'ʼ' && c != '-';
    }
}
