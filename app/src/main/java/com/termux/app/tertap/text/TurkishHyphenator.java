package com.termux.app.tertap.text;

import com.tertap.core.editor.TurkishHyphenationEngine;
import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.util.List;

/**
 * Compatibility facade over `:tertap-core`'s single unified [TurkishHyphenationEngine].
 * All public offsets count UTF-16 units in the original token.
 */
public final class TurkishHyphenator {
    private final TurkishHyphenationEngine delegate;

    public TurkishHyphenator(InputStream input) throws IOException {
        this.delegate = new TurkishHyphenationEngine(input);
    }

    public TurkishHyphenator(Reader input) throws IOException {
        this.delegate = new TurkishHyphenationEngine(input);
    }

    public TurkishHyphenationEngine core() {
        return delegate;
    }

    public List<Integer> breaks(String token) {
        return delegate.breaks(token);
    }

    public static boolean needsHyphen(String token, int offset) {
        return TurkishHyphenationEngine.needsHyphenAt(token, offset);
    }
}
