/*
 * SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package com.zextras.mailbox.api.rest.resource;

import com.zextras.mailbox.api.rest.resource.dto.ContactResponse;
import com.zextras.mailbox.api.rest.resource.dto.ContactSearchRequest;
import com.zextras.mailbox.api.rest.response.ErrorResponse;
import com.zextras.mailbox.api.rest.service.ContactService;
import com.zextras.mailbox.api.rest.service.InvalidContactFilterException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.vavr.control.Try;
import java.util.List;
import javax.ws.rs.Consumes;
import javax.ws.rs.GET;
import javax.ws.rs.POST;
import javax.ws.rs.Path;
import javax.ws.rs.PathParam;
import javax.ws.rs.Produces;
import javax.ws.rs.core.MediaType;
import javax.ws.rs.core.Response;

@Path("/accounts/{accountId}/contacts")
public class ContactResource {

  private final ContactService contactService;

  public ContactResource(ContactService contactService) {
    this.contactService = contactService;
  }

  @POST
  @Path("/search")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Operation(summary = "Search contacts",
      description = "Returns the contacts of the account that match the filter. Without folderIds it searches the whole mailbox.")
  @ApiResponse(responseCode = "200", description = "Matching contacts",
      content = @Content(array = @ArraySchema(schema = @Schema(implementation = ContactResponse.class))))
  @ApiResponse(responseCode = "400", description = "Missing or invalid filter",
      content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
  @ApiResponse(responseCode = "404", description = "Account not found",
      content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
  @ApiResponse(responseCode = "500", description = "Internal server error",
      content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
  public Response search(
      @Parameter(description = "The account ID") @PathParam("accountId") String accountId,
      @RequestBody(required = true, content = @Content(schema = @Schema(implementation = ContactSearchRequest.class)))
      ContactSearchRequest request) {
    return Try.of(() -> required(request))
        .flatMap(search -> contactService.search(accountId, search.toFilter(), search.folderIdsOrEmpty()))
        .map(contacts -> Response.ok(contacts).build())
        .recover(ContactErrors::toResponse)
        .get();
  }

  @GET
  @Path("/{contactId}")
  @Produces(MediaType.APPLICATION_JSON)
  @Operation(summary = "Get a contact", description = "Returns one contact of the account with all its fields")
  @ApiResponse(responseCode = "200", description = "The contact",
      content = @Content(schema = @Schema(implementation = ContactResponse.class)))
  @ApiResponse(responseCode = "404", description = "Account or contact not found",
      content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
  @ApiResponse(responseCode = "500", description = "Internal server error",
      content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
  public Response getContact(
      @Parameter(description = "The account ID") @PathParam("accountId") String accountId,
      @Parameter(description = "The contact ID") @PathParam("contactId") int contactId) {
    return contactService.getContact(accountId, contactId)
        .map(contact -> Response.ok(contact).build())
        .recover(ContactErrors::toResponse)
        .get();
  }

  private static ContactSearchRequest required(ContactSearchRequest request) {
    if (request == null) {
      throw new InvalidContactFilterException("filter is required");
    }
    return request;
  }
}
