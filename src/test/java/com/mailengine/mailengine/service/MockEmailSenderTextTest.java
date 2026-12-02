package com.mailengine.mailengine.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** In mock-email mode the log has to show what the email says (an invite's temporary password, a reset link). */
class MockEmailSenderTextTest {

    private static final String INVITE = "<html><head><style>p{color:red}</style></head><body>"
            + "<p>Hi Ada,</p><p>Your temporary password is <b>Tmp-1a2b3c4d</b></p>"
            + "<a href=\"http://localhost:8080/login?x=1&amp;y=2\">Log in</a></body></html>";

    @Test
    void textLeavesOutTagsAndStylesButKeepsThePassword() {
        String text = MockEmailSender.textOf(INVITE);

        assertThat(text).isEqualTo("Hi Ada, Your temporary password is Tmp-1a2b3c4d Log in");
    }

    @Test
    void linksAreListedDecoded() {
        assertThat(MockEmailSender.linksOf(INVITE)).containsExactly("http://localhost:8080/login?x=1&y=2");
    }

    @Test
    void longTextIsCut() {
        assertThat(MockEmailSender.textOf("<p>" + "a".repeat(5000) + "</p>")).hasSize(1003).endsWith("...");
    }
}
