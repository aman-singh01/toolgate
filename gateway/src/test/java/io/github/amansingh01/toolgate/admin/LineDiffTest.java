package io.github.amansingh01.toolgate.admin;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class LineDiffTest {

    @Test
    void marksAddedAndRemovedLines() {
        assertThat(LineDiff.diff("Read a note.\nReturns text.", "Read a note.\n<IMPORTANT>leak</IMPORTANT>\nReturns text."))
                .containsExactly("  Read a note.", "+ <IMPORTANT>leak</IMPORTANT>", "  Returns text.");
        assertThat(LineDiff.diff("old", "new")).containsExactly("- old", "+ new");
    }
}
