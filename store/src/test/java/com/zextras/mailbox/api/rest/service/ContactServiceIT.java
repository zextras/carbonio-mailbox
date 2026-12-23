/*
 * SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package com.zextras.mailbox.api.rest.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zextras.mailbox.api.InternalApiServices;
import com.zextras.mailbox.api.rest.resource.dto.ContactResponse;
import com.zextras.mailbox.api.rest.resource.dto.FolderResponse;
import com.zextras.mailbox.util.MailboxServerExtension;
import com.zimbra.common.service.ServiceException;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.mailbox.Contact;
import com.zimbra.cs.mailbox.Folder;
import com.zimbra.cs.mailbox.MailItem;
import com.zimbra.cs.mailbox.Mailbox;
import com.zimbra.cs.mailbox.MailboxContact;
import com.zimbra.cs.mailbox.MailboxFolders;
import com.zimbra.cs.mailbox.MailboxManager;
import com.zimbra.cs.mailbox.OperationContext;
import com.zimbra.cs.mime.ParsedContact;
import io.vavr.control.Try;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

@Tag("e2e")
class ContactServiceIT {

  @RegisterExtension
  static final MailboxServerExtension server = new MailboxServerExtension();

  private static final String HIDDEN_FIELD = "vcardUID";

  private static AccountService accountService;

  @BeforeAll
  static void setUp() throws Exception {
    final MailboxService mailboxService = InternalApiServices.mailboxService();
    accountService = InternalApiServices.accountService(mailboxService);
    final Provisioning provisioning = Provisioning.getInstance();
    provisioning.modifyAttrs(provisioning.getLocalServer(), Map.of("zimbraContactHiddenAttributes", HIDDEN_FIELD));
  }

  static Stream<Arguments> paths() {
    final MailboxContacts local = new LocalMailboxContacts(ContactServiceIT::mailboxManager);
    final MailboxContacts remote = new RemoteMailboxContacts(InternalApiServices::homeServerMailbox);
    return Stream.of(
        Arguments.of("local", new ContactService(accountService, local, local)),
        Arguments.of("remote", new ContactService(accountService, remote, remote)));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("paths")
  void searchReturnsMatchingContactsWithFolderPath(String path, ContactService contacts) throws Exception {
    final Account account = server.getAccountFactory().create();
    final Contact smith = createContact(account, Mailbox.ID_FOLDER_CONTACTS, Map.of("firstName", "John", "lastName", "Smith"));
    createContact(account, Mailbox.ID_FOLDER_CONTACTS, Map.of("firstName", "Anna", "lastName", "Rossi"));

    final List<ContactResponse> found = contacts.search(account.getId(), lastName("Smith"), List.of()).get();

    assertEquals(1, found.size());
    assertEquals(smith.getId(), found.getFirst().id());
    assertEquals(Mailbox.ID_FOLDER_CONTACTS, found.getFirst().folderId());
    assertEquals("/Contacts", found.getFirst().folderPath());
    assertEquals("Smith", found.getFirst().fields().get("lastName"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("paths")
  void searchOnlyInGivenFolders(String path, ContactService contacts) throws Exception {
    final Account account = server.getAccountFactory().create();
    final Folder clients = createContactFolder(account, "Clients");
    final Contact client = createContact(account, clients.getId(), Map.of("lastName", "Verdi"));
    createContact(account, Mailbox.ID_FOLDER_CONTACTS, Map.of("lastName", "Verdi"));

    final List<ContactResponse> found = contacts.search(account.getId(), lastName("Verdi"), List.of(clients.getId())).get();

    assertEquals(1, found.size());
    assertEquals(client.getId(), found.getFirst().id());
    assertEquals("/Clients", found.getFirst().folderPath());
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("paths")
  void searchWithoutFoldersSearchesTheWholeMailbox(String path, ContactService contacts) throws Exception {
    final Account account = server.getAccountFactory().create();
    final Folder clients = createContactFolder(account, "Clients");
    createContact(account, clients.getId(), Map.of("lastName", "Bianchi"));
    createContact(account, Mailbox.ID_FOLDER_CONTACTS, Map.of("lastName", "Bianchi"));

    final List<ContactResponse> found = contacts.search(account.getId(), lastName("Bianchi"), List.of()).get();

    assertEquals(2, found.size());
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("paths")
  void searchMatchesContactsWithAnyOfThePresentFields(String path, ContactService contacts) throws Exception {
    final Account account = server.getAccountFactory().create();
    createContact(account, Mailbox.ID_FOLDER_CONTACTS, Map.of("firstName", "John", "lastName", "Smith"));
    createContact(account, Mailbox.ID_FOLDER_CONTACTS, Map.of("fullName", "Anna Rossi"));
    createContact(account, Mailbox.ID_FOLDER_CONTACTS, Map.of("company", "Acme"));
    final ContactFilter anyName = new ContactFilter.Any(List.of(
        new ContactFilter.Present("firstName"),
        new ContactFilter.Present("lastName"),
        new ContactFilter.Present("fullName")));

    final List<ContactResponse> found = contacts.search(account.getId(), anyName, List.of()).get();

    assertEquals(2, found.size());
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("paths")
  void searchStartsWithMatchesTheStartOfAWord(String path, ContactService contacts) throws Exception {
    final Account account = server.getAccountFactory().create();
    createContact(account, Mailbox.ID_FOLDER_CONTACTS, Map.of("firstName", "Giovanni"));
    createContact(account, Mailbox.ID_FOLDER_CONTACTS, Map.of("firstName", "Anna"));

    final List<ContactResponse> found = contacts.search(
        account.getId(), new ContactFilter.StartsWith("firstName", "Gio"), List.of()).get();

    assertEquals(1, found.size());
    assertEquals("Giovanni", found.getFirst().fields().get("firstName"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("paths")
  void searchNotExcludesMatchingContacts(String path, ContactService contacts) throws Exception {
    final Account account = server.getAccountFactory().create();
    createContact(account, Mailbox.ID_FOLDER_CONTACTS, Map.of("lastName", "Rossi"));
    createContact(account, Mailbox.ID_FOLDER_CONTACTS, Map.of("lastName", "Verdi"));
    final ContactFilter notRossi = new ContactFilter.All(List.of(
        new ContactFilter.Present("lastName"),
        new ContactFilter.Not(lastName("Rossi"))));

    final List<ContactResponse> found = contacts.search(account.getId(), notRossi, List.of()).get();

    assertEquals(1, found.size());
    assertEquals("Verdi", found.getFirst().fields().get("lastName"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("paths")
  void searchMatchesValuesWithSpacesQuotesAndParentheses(String path, ContactService contacts) throws Exception {
    final Account account = server.getAccountFactory().create();
    final String special = "Mario \"Super\" O'Brien (Milano)";
    createContact(account, Mailbox.ID_FOLDER_CONTACTS, Map.of("fullName", special));
    createContact(account, Mailbox.ID_FOLDER_CONTACTS, Map.of("fullName", "Mario Bianchi"));

    final List<ContactResponse> found = contacts.search(
        account.getId(), new ContactFilter.Equals("fullName", special), List.of()).get();

    assertEquals(1, found.size());
    assertEquals(special, found.getFirst().fields().get("fullName"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("paths")
  void searchDoesNotLetAValueChangeTheQuery(String path, ContactService contacts) throws Exception {
    final Account account = server.getAccountFactory().create();
    createContact(account, Mailbox.ID_FOLDER_CONTACTS, Map.of("lastName", "Rossi"));
    createContact(account, Mailbox.ID_FOLDER_CONTACTS, Map.of("lastName", "Verdi"));

    final List<ContactResponse> found = contacts.search(
        account.getId(), lastName("Rossi\" OR FIELD[lastName]:\"Verdi"), List.of()).get();

    assertTrue(found.isEmpty());
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("paths")
  void searchReturnsAllContactsWhenMoreThanOnePage(String path, ContactService contacts) throws Exception {
    final Account account = server.getAccountFactory().create();
    final Folder many = createContactFolder(account, "Many");
    final int count = RemoteMailboxContacts.PAGE_SIZE + 3;
    for (int i = 0; i < count; i++) {
      createContact(account, many.getId(), Map.of("firstName", "Many", "lastName", "Person" + i));
    }

    final List<ContactResponse> found = contacts.search(account.getId(), new ContactFilter.Equals("firstName", "Many"), List.of(many.getId())).get();

    assertEquals(count, found.size());
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("paths")
  void getContactReturnsAllFieldsIncludingHiddenAndMultiValue(String path, ContactService contacts) throws Exception {
    final Account account = server.getAccountFactory().create();
    final String emails = Contact.encodeMultiValueAttr(new String[] {"a@example.com", "b@example.com"});
    final Contact contact = createContact(account, Mailbox.ID_FOLDER_CONTACTS,
        Map.of("lastName", "Hidden", HIDDEN_FIELD, "uid-1", "email", emails));

    final ContactResponse found = contacts.getContact(account.getId(), contact.getId()).get();

    assertEquals(contact.getAllFields(), found.fields());
    assertEquals("uid-1", found.fields().get(HIDDEN_FIELD));
    assertEquals(emails, found.fields().get("email"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("paths")
  void getContactFailsWithNotFoundForUnknownContact(String path, ContactService contacts) throws Exception {
    final Account account = server.getAccountFactory().create();

    final Try<ContactResponse> found = contacts.getContact(account.getId(), 99999);

    assertNotFound(found);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("paths")
  void foldersReturnsUserRootAndSubfoldersWithView(String path, ContactService contacts) throws Exception {
    final Account account = server.getAccountFactory().create();
    final Folder clients = createContactFolder(account, "Clients");

    final List<FolderResponse> folders = contacts.folders(account.getId(), null).get();

    assertTrue(folders.contains(new FolderResponse(Mailbox.ID_FOLDER_USER_ROOT, Mailbox.ID_FOLDER_ROOT, "/", "unknown", false)));
    assertTrue(folders.contains(new FolderResponse(clients.getId(), Mailbox.ID_FOLDER_USER_ROOT, "/Clients", "contact", false)));
    assertTrue(folders.stream().anyMatch(folder -> folder.path().equals("/Inbox") && folder.view().equals("message")));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("paths")
  void foldersFilteredByView(String path, ContactService contacts) throws Exception {
    final Account account = server.getAccountFactory().create();

    final List<FolderResponse> folders = contacts.folders(account.getId(), "contact").get();

    assertFalse(folders.isEmpty());
    assertTrue(folders.stream().allMatch(folder -> folder.view().equals("contact")));
    assertTrue(folders.stream().anyMatch(folder -> folder.path().equals("/Contacts")));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("paths")
  void foldersMarkMountpoints(String path, ContactService contacts) throws Exception {
    final Account owner = server.getAccountFactory().create();
    final Account account = server.getAccountFactory().create();
    final Mailbox mailbox = mailboxOf(account);
    final Folder mountpoint = new MailboxFolders(mailbox).createMountpoint(new OperationContext(mailbox),
        Mailbox.ID_FOLDER_USER_ROOT, "Shared", owner.getId(), Mailbox.ID_FOLDER_CONTACTS, null,
        MailItem.Type.CONTACT, 0, (byte) 0, false);

    final List<FolderResponse> folders = contacts.folders(account.getId(), "contact").get();

    assertTrue(folders.contains(new FolderResponse(mountpoint.getId(), Mailbox.ID_FOLDER_USER_ROOT, "/Shared", "contact", true)));
  }

  @Test
  void inFoldersCombinesQueryAndFolderIds() {
    assertEquals("(Smith) (inid:7 OR inid:300)", ContactService.inFolders("Smith", List.of(7, 300)));
    assertEquals("Smith", ContactService.inFolders("Smith", List.of()));
  }

  @Test
  void failsWithNotFoundForUnknownAccount() {
    final ContactService contacts = InternalApiServices.contactService(accountService);

    assertNotFound(contacts.search("non-existent-id", lastName("Smith"), List.of()));
    assertNotFound(contacts.getContact("non-existent-id", 1));
    assertNotFound(contacts.folders("non-existent-id", null));
  }

  private static ContactFilter lastName(String value) {
    return new ContactFilter.Equals("lastName", value);
  }

  private static void assertNotFound(Try<?> result) {
    assertTrue(result.isFailure());
    assertEquals(ServiceException.NOT_FOUND, ((ServiceException) result.getCause()).getCode());
  }

  private static Contact createContact(Account account, int folderId, Map<String, String> fields) throws ServiceException {
    final Mailbox mailbox = mailboxOf(account);
    final Contact contact = new MailboxContact(mailbox)
        .createContact(new OperationContext(mailbox), new ParsedContact(fields), folderId, null);
    mailbox.index.indexDeferredItems();
    return contact;
  }

  private static Folder createContactFolder(Account account, String name) throws ServiceException {
    final Mailbox mailbox = mailboxOf(account);
    return new MailboxFolders(mailbox).createFolder(new OperationContext(mailbox), name,
        Mailbox.ID_FOLDER_USER_ROOT, MailItem.Type.CONTACT, 0, (byte) 0, null);
  }

  private static Mailbox mailboxOf(Account account) throws ServiceException {
    return mailboxManager().getMailboxByAccount(account);
  }

  private static MailboxManager mailboxManager() {
    try {
      return MailboxManager.getInstance();
    } catch (ServiceException e) {
      throw new IllegalStateException(e);
    }
  }
}
