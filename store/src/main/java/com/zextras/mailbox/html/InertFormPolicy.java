// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zextras.mailbox.html;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.owasp.html.ElementPolicy;

/** Renders a form as a {@code div}, keeping only the attributes a {@code div} takes. */
public class InertFormPolicy implements ElementPolicy {

  private static final String RENDERED_AS = "div";
  private static final Set<String> KEPT_ATTRIBUTES =
      Set.of("id", "class", "style", "title", "dir", "lang");

  @Override
  public String apply(String elementName, List<String> attrs) {
    removeAttributesNotKept(attrs);
    return RENDERED_AS;
  }

  /** {@code attrs} holds alternating names and values. */
  private static void removeAttributesNotKept(List<String> attrs) {
    for (int i = attrs.size() - 2; i >= 0; i -= 2) {
      if (!KEPT_ATTRIBUTES.contains(attrs.get(i).toLowerCase(Locale.ROOT))) {
        attrs.subList(i, i + 2).clear();
      }
    }
  }
}
