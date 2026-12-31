/*
 * SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package com.zextras.mailbox.api.resource;

import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.zextras.mailbox.util.MailboxServerExtension;
import com.zextras.mailbox.util.TestHttpClient.Response;
import com.zimbra.cs.account.Account;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

@Tag("e2e")
class FolderResourceIT {

  @RegisterExtension
  static final MailboxServerExtension server = new MailboxServerExtension();

  @Test
  void foldersWithContactViewIncludeContacts() throws Exception {
    final Account account = server.getAccountFactory().create();

    final Response response = server.getHttpClient().get(foldersUrl(account.getId()) + "?view=contact");

    assertEquals(200, response.statusCode());
    assertThatJson(response.body()).inPath("[*].view").isArray().containsOnly("contact");
    assertThatJson(response.body()).inPath("[*].path").isArray().contains("/Contacts");
  }

  @Test
  void foldersWithoutViewIncludeUserRoot() throws Exception {
    final Account account = server.getAccountFactory().create();

    final Response response = server.getHttpClient().get(foldersUrl(account.getId()));

    assertEquals(200, response.statusCode());
    assertThatJson(response.body()).inPath("[0].id").isEqualTo(1);
    assertThatJson(response.body()).inPath("[0].path").isEqualTo("/");
  }

  @Test
  void foldersForUnknownAccountIsNotFound() throws Exception {
    final Response response = server.getHttpClient().get(foldersUrl("non-existent-id"));

    assertEquals(404, response.statusCode());
  }

  private static String foldersUrl(String accountId) {
    return server.getInternalApiEndpoint() + "/accounts/" + accountId + "/folders";
  }
}
