package com.commerce.catalog.domain;

import java.text.Normalizer;

/** Text rules that apply to every field. */
final class StorableText {
    private StorableText() {}

    /** PostgreSQL cannot store the NUL character or half of a surrogate pair. */
    static boolean isStorable(String text) {
        return text.codePoints()
                .noneMatch(codePoint -> codePoint == 0
                        || (codePoint >= Character.MIN_SURROGATE && codePoint <= Character.MAX_SURROGATE));
    }

    static String normalize(String text) {
        return Normalizer.normalize(text.strip(), Normalizer.Form.NFC);
    }
}
