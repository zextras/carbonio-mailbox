/*
 * SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package com.zextras.mailbox.api.rest.resource;

import com.zextras.mailbox.api.rest.response.ErrorResponse;
import com.zextras.mailbox.api.rest.service.InvalidContactFilterException;
import com.zimbra.common.service.ServiceException;
import com.zimbra.cs.mailbox.MailServiceException;
import java.util.Set;
import javax.ws.rs.core.Response;

final class ContactErrors {

  private static final Set<String> BAD_QUERY_CODES = Set.of(
      MailServiceException.QUERY_PARSE_ERROR,
      ServiceException.PARSE_ERROR,
      ServiceException.INVALID_REQUEST);

  private ContactErrors() {}

  static Response toResponse(Throwable e) {
    return switch (e) {
      case InvalidContactFilterException invalid -> status(Response.Status.BAD_REQUEST, invalid);
      case ServiceException se when ServiceException.NOT_FOUND.equals(se.getCode()) ->
          status(Response.Status.NOT_FOUND, e);
      case ServiceException se when BAD_QUERY_CODES.contains(se.getCode()) ->
          status(Response.Status.BAD_REQUEST, e);
      default -> status(Response.Status.INTERNAL_SERVER_ERROR, e);
    };
  }

  private static Response status(Response.Status status, Throwable e) {
    return Response.status(status).entity(new ErrorResponse(e.getMessage())).build();
  }
}
