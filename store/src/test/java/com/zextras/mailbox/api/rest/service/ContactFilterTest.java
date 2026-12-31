// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.mailbox.api.rest.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

class ContactFilterTest {

  @Test
  void conditionsQuoteTheirValues() {
    assertEquals("FIELD[email]:*", new ContactFilter.Present("email").toQuery());
    assertEquals("FIELD[lastName]:\"Rossi\"", new ContactFilter.Equals("lastName", "Rossi").toQuery());
    assertEquals("FIELD[firstName]:\"Gio*\"", new ContactFilter.StartsWith("firstName", "Gio").toQuery());
  }

  @Test
  void quotesInsideAValueAreEscaped() {
    assertEquals("FIELD[fullName]:\"a \\\"b\\\" (c)\"",
        new ContactFilter.Equals("fullName", "a \"b\" (c)").toQuery());
  }

  @Test
  void groupsJoinTheirFilters() {
    final ContactFilter rossi = new ContactFilter.Equals("lastName", "Rossi");
    final ContactFilter email = new ContactFilter.Present("email");

    assertEquals("(FIELD[lastName]:\"Rossi\" AND FIELD[email]:*)",
        new ContactFilter.All(List.of(rossi, email)).toQuery());
    assertEquals("(FIELD[lastName]:\"Rossi\" OR FIELD[email]:*)",
        new ContactFilter.Any(List.of(rossi, email)).toQuery());
    assertEquals("(NOT FIELD[email]:*)", new ContactFilter.Not(email).toQuery());
  }

  @Test
  void aGroupWithOneFilterIsThatFilter() {
    final ContactFilter rossi = new ContactFilter.Equals("lastName", "Rossi");

    assertEquals(rossi.toQuery(), new ContactFilter.Any(List.of(rossi)).toQuery());
  }
}
