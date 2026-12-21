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
import com.zimbra.common.service.ServiceException;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.mailbox.Contact;
import com.zimbra.cs.mailbox.Mailbox;
import com.zimbra.cs.mailbox.MailboxContact;
import com.zimbra.cs.mailbox.MailboxManager;
import com.zimbra.cs.mailbox.OperationContext;
import com.zimbra.cs.mime.ParsedContact;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@Tag("e2e")
class ContactResourceIT {

  @RegisterExtension
  static final MailboxServerExtension server = new MailboxServerExtension();

  @Test
  void searchReturnsMatchingContacts() throws Exception {
    final Account account = server.getAccountFactory().create();
    createContact(account, Map.of("firstName", "John", "lastName", "Smith"));

    final Response response = search(account.getId(), """
        {"filter": {"field": "lastName", "op": "equals", "value": "Smith"}}
        """);

    assertEquals(200, response.statusCode());
    assertThatJson(response.body()).isArray().hasSize(1);
    assertThatJson(response.body()).inPath("$[0].fields.lastName").isEqualTo("Smith");
  }

  @Test
  void searchCombinesFiltersInGivenFolders() throws Exception {
    final Account account = server.getAccountFactory().create();
    createContact(account, Map.of("firstName", "Anna", "lastName", "Rossi"));
    createContact(account, Map.of("firstName", "Mario", "lastName", "Rossi"));

    final Response response = search(account.getId(), """
        {"filter": {"and": [
            {"field": "lastName", "op": "equals", "value": "Rossi"},
            {"not": {"or": [{"field": "firstName", "op": "startsWith", "value": "Mar"}]}}]},
         "folderIds": [%d]}
        """.formatted(Mailbox.ID_FOLDER_CONTACTS));

    assertEquals(200, response.statusCode());
    assertThatJson(response.body()).isArray().hasSize(1);
    assertThatJson(response.body()).inPath("$[0].fields.firstName").isEqualTo("Anna");
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "{}",
      "{\"filter\": {}}",
      "{\"filter\": {\"and\": []}}",
      "{\"filter\": {\"field\": \"lastName\", \"op\": \"equals\", \"value\": \"x\", \"not\": {\"field\": \"a\", \"op\": \"present\"}}}",
      "{\"filter\": {\"field\": \"lastName\", \"op\": \"like\", \"value\": \"x\"}}",
      "{\"filter\": {\"field\": \"lastName]:x OR FIELD[a\", \"op\": \"present\"}}",
      "{\"filter\": {\"field\": \"lastName\", \"op\": \"equals\"}}",
      "{\"filter\": {\"field\": \"lastName\", \"op\": \"equals\", \"value\": \"Ro*\"}}",
      "{\"filter\": {\"field\": \"lastName\", \"op\": \"present\", \"value\": \"x\"}}"})
  void searchWithInvalidFilterIsBadRequest(String body) throws Exception {
    final Account account = server.getAccountFactory().create();

    final Response response = search(account.getId(), body);

    assertEquals(400, response.statusCode());
  }

  @Test
  void searchForUnknownAccountIsNotFound() throws Exception {
    final Response response = search("non-existent-id", """
        {"filter": {"field": "lastName", "op": "present"}}
        """);

    assertEquals(404, response.statusCode());
  }

  @Test
  void getContactReturnsTheContact() throws Exception {
    final Account account = server.getAccountFactory().create();
    final Contact contact = createContact(account, Map.of("lastName", "Verdi"));

    final Response response = server.getHttpClient().get(contactsUrl(account.getId()) + "/" + contact.getId());

    assertEquals(200, response.statusCode());
    assertThatJson(response.body()).inPath("id").isEqualTo(contact.getId());
    assertThatJson(response.body()).inPath("fields.lastName").isEqualTo("Verdi");
  }

  @Test
  void getUnknownContactIsNotFound() throws Exception {
    final Account account = server.getAccountFactory().create();

    final Response response = server.getHttpClient().get(contactsUrl(account.getId()) + "/99999");

    assertEquals(404, response.statusCode());
  }

  private static Response search(String accountId, String body) throws Exception {
    return server.getHttpClient().post(contactsUrl(accountId) + "/search", body);
  }

  private static String contactsUrl(String accountId) {
    return server.getInternalApiEndpoint() + "/accounts/" + accountId + "/contacts";
  }

  private static Contact createContact(Account account, Map<String, String> fields) throws ServiceException {
    final Mailbox mailbox = MailboxManager.getInstance().getMailboxByAccount(account);
    final Contact contact = new MailboxContact(mailbox).createContact(
        new OperationContext(mailbox), new ParsedContact(fields), Mailbox.ID_FOLDER_CONTACTS, null);
    mailbox.index.indexDeferredItems();
    return contact;
  }
}
