// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zextras.mailbox.html;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Locale;
import java.util.stream.Stream;
import org.junit.jupiter.params.provider.Arguments;

/** Form markup shared by the tests of every HTML sanitizer. */
public final class ReceivedFormCases {

  private static final String ACTION = "action=\"https://example.invalid/\"";

  private ReceivedFormCases() {}

  /**
   * @return the case name, the received HTML and a fragment of its content that must survive, or
   *     {@code null} when the surrounding element decides whether the content is kept
   */
  public static Stream<Arguments> cases() {
    return Stream.of(
        Arguments.of(
            "post form",
            "<form " + ACTION + " method=\"post\" target=\"_blank\" enctype=\"multipart/form-data\">"
                + "<p>text</p><input type=\"text\" name=\"p\" /><button type=\"submit\">Go</button>"
                + "</form>",
            "name=\"p\""),
        Arguments.of(
            "get form", "<form " + ACTION + " method=\"get\"><input name=\"q\" /></form>", "name=\"q\""),
        Arguments.of(
            "uppercase form",
            "<FORM ACTION=\"https://example.invalid/\" METHOD=\"POST\"><INPUT NAME=\"u\" /></FORM>",
            "=\"u\""),
        Arguments.of(
            "self-closing form", "<form " + ACTION + " /><input name=\"u\" />", "name=\"u\""),
        Arguments.of(
            "form in a table",
            "<table><tr><td><form " + ACTION + "><input name=\"u\" /></form></td></tr></table>",
            "name=\"u\""),
        Arguments.of(
            "nested forms",
            "<form " + ACTION + "><form action=\"https://other.invalid/\"><input name=\"u\" /></form></form>",
            "name=\"u\""),
        Arguments.of(
            "stray end tag", "<div><input name=\"u\" /></form></div>", "name=\"u\""),
        Arguments.of(
            "button with its own submission target",
            "<button type=\"submit\" form=\"x\" formaction=\"https://example.invalid/\""
                + " formmethod=\"post\" formtarget=\"_blank\">Go</button>",
            "Go"),
        Arguments.of(
            "form in svg",
            "<svg><form " + ACTION + "><input name=\"u\" /></form></svg>",
            null),
        Arguments.of(
            "form in math",
            "<math><form " + ACTION + "><input name=\"u\" /></form></math>",
            null),
        Arguments.of(
            "form in template",
            "<template><form " + ACTION + "><input name=\"u\" /></form></template>",
            null));
  }

  public static void assertCannotSubmit(String sanitized) {
    String lowerCase = sanitized.toLowerCase(Locale.ROOT);
    assertFalse(lowerCase.contains("<form"), sanitized);
    assertFalse(lowerCase.contains("action="), sanitized);
    assertFalse(lowerCase.contains(" form="), sanitized);
  }

  public static void assertContentKept(String sanitized, String survivingContent) {
    if (survivingContent != null) {
      assertTrue(sanitized.contains(survivingContent), sanitized);
    }
  }
}
