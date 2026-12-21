// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.mailbox.api.rest.resource.dto;

import com.zextras.mailbox.api.rest.service.ContactFilter;
import com.zextras.mailbox.api.rest.service.InvalidContactFilterException;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.stream.Stream;

@Schema(description = "A contact filter. Set exactly one of: and, or, not, or field with op.")
public record ContactFilterRequest(
    @Schema(description = "Matches when all filters match") List<ContactFilterRequest> and,
    @Schema(description = "Matches when at least one filter matches") List<ContactFilterRequest> or,
    @Schema(description = "Matches when the filter does not match") ContactFilterRequest not,
    @Schema(description = "Contact field name, for example email, firstName, lastName") String field,
    @Schema(description = "Condition on the field. Values match whole words, case-insensitive; "
        + "startsWith matches the start of a word",
        allowableValues = {"present", "equals", "startsWith"}) String op,
    @Schema(description = "Value for equals and startsWith; absent for present") String value) {

  private static final Pattern FIELD_NAME = Pattern.compile("[A-Za-z][A-Za-z0-9_]*");
  private static final Pattern INVALID_VALUE_CHARS = Pattern.compile("[*\\\\]");

  public ContactFilter toFilter() {
    final long kinds = Stream.of(and, or, not, field).filter(Objects::nonNull).count();
    if (kinds != 1) {
      throw new InvalidContactFilterException("A filter needs exactly one of: and, or, not, field");
    }
    if (and != null) {
      return new ContactFilter.All(children(and, "and"));
    }
    if (or != null) {
      return new ContactFilter.Any(children(or, "or"));
    }
    if (not != null) {
      return new ContactFilter.Not(not.toFilter());
    }
    return condition();
  }

  private static List<ContactFilter> children(List<ContactFilterRequest> filters, String operator) {
    if (filters.isEmpty() || filters.contains(null)) {
      throw new InvalidContactFilterException("'" + operator + "' needs at least one filter and no null filters");
    }
    return filters.stream().map(ContactFilterRequest::toFilter).toList();
  }

  private ContactFilter condition() {
    if (!FIELD_NAME.matcher(field).matches()) {
      throw new InvalidContactFilterException("Invalid field name: " + field);
    }
    return switch (op == null ? "" : op) {
      case "present" -> present();
      case "equals" -> new ContactFilter.Equals(field, requiredValue());
      case "startsWith" -> new ContactFilter.StartsWith(field, requiredValue());
      default -> throw new InvalidContactFilterException(
          "Unknown op '" + op + "', expected present, equals or startsWith");
    };
  }

  private ContactFilter present() {
    if (value != null) {
      throw new InvalidContactFilterException("present takes no value: " + field);
    }
    return new ContactFilter.Present(field);
  }

  private String requiredValue() {
    if (value == null || value.isBlank()) {
      throw new InvalidContactFilterException("Missing value for field: " + field);
    }
    if (INVALID_VALUE_CHARS.matcher(value).find()) {
      throw new InvalidContactFilterException("Value must not contain '*' or '\\': " + field);
    }
    return value;
  }
}
