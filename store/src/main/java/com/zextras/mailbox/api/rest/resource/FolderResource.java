/*
 * SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package com.zextras.mailbox.api.rest.resource;

import com.zextras.mailbox.api.rest.resource.dto.FolderResponse;
import com.zextras.mailbox.api.rest.response.ErrorResponse;
import com.zextras.mailbox.api.rest.service.ContactService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import javax.ws.rs.GET;
import javax.ws.rs.Path;
import javax.ws.rs.PathParam;
import javax.ws.rs.Produces;
import javax.ws.rs.QueryParam;
import javax.ws.rs.core.MediaType;
import javax.ws.rs.core.Response;

@Path("/accounts/{accountId}/folders")
public class FolderResource {

  private final ContactService contactService;

  public FolderResource(ContactService contactService) {
    this.contactService = contactService;
  }

  @GET
  @Produces(MediaType.APPLICATION_JSON)
  @Operation(summary = "List folders",
      description = "Returns the user root folder and all its subfolders, optionally only those with the given default view")
  @ApiResponse(responseCode = "200", description = "Folders",
      content = @Content(array = @ArraySchema(schema = @Schema(implementation = FolderResponse.class))))
  @ApiResponse(responseCode = "404", description = "Account not found",
      content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
  @ApiResponse(responseCode = "500", description = "Internal server error",
      content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
  public Response folders(
      @Parameter(description = "The account ID") @PathParam("accountId") String accountId,
      @Parameter(description = "Default view, for example contact") @QueryParam("view") String view) {
    return contactService.folders(accountId, view)
        .map(folders -> Response.ok(folders).build())
        .recover(ContactErrors::toResponse)
        .get();
  }
}
