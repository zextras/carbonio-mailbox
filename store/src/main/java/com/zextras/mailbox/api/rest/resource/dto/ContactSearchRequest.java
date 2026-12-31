// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.mailbox.api.rest.resource.dto;

import com.zextras.mailbox.api.rest.service.ContactFilter;
import com.zextras.mailbox.api.rest.service.InvalidContactFilterException;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

public record ContactSearchRequest(
    @Schema(description = "Filter on contact fields", requiredMode = Schema.RequiredMode.REQUIRED)
    ContactFilterRequest filter,
    @Schema(description = "Folder IDs to search in; the whole mailbox when absent or empty")
    List<Integer> folderIds) {

  public ContactFilter toFilter() {
    if (filter == null) {
      throw new InvalidContactFilterException("filter is required");
    }
    return filter.toFilter();
  }

  public List<Integer> folderIdsOrEmpty() {
    return folderIds == null ? List.of() : folderIds;
  }
}
