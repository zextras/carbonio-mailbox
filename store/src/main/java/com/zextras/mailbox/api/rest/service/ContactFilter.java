// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.mailbox.api.rest.service;

import java.util.List;
import java.util.stream.Collectors;

public sealed interface ContactFilter {

  String toQuery();

  record All(List<ContactFilter> filters) implements ContactFilter {
    @Override
    public String toQuery() {
      return join(filters, " AND ");
    }
  }

  record Any(List<ContactFilter> filters) implements ContactFilter {
    @Override
    public String toQuery() {
      return join(filters, " OR ");
    }
  }

  record Not(ContactFilter filter) implements ContactFilter {
    @Override
    public String toQuery() {
      return "(NOT " + filter.toQuery() + ")";
    }
  }

  record Present(String field) implements ContactFilter {
    @Override
    public String toQuery() {
      return term(field) + "*";
    }
  }

  record Equals(String field, String value) implements ContactFilter {
    @Override
    public String toQuery() {
      return term(field) + quoted(value);
    }
  }

  record StartsWith(String field, String value) implements ContactFilter {
    @Override
    public String toQuery() {
      return term(field) + quoted(value + "*");
    }
  }

  private static String join(List<ContactFilter> filters, String operator) {
    if (filters.size() == 1) {
      return filters.getFirst().toQuery();
    }
    return filters.stream().map(ContactFilter::toQuery).collect(Collectors.joining(operator, "(", ")"));
  }

  private static String term(String field) {
    return "FIELD[" + field + "]:";
  }

  private static String quoted(String value) {
    return "\"" + value.replace("\"", "\\\"") + "\"";
  }
}
