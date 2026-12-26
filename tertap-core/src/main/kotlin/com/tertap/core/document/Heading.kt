package com.tertap.core.document

/** A `#`, `##` or `###` paragraph, as reported by [TertapDocument.headings]. */
data class Heading(
    /** 1 for `#`, 2 for `##`, 3 for `###`. */
    val level: Int,
    /** Heading text without the hash prefix, trimmed. */
    val title: String,
    /** Index of the heading paragraph in the document. */
    val paragraphIndex: Int,
    /** Document offset of the first character of the paragraph (the first `#`). */
    val offset: Int,
    /** Document offset where [title] starts. */
    val titleOffset: Int,
)
