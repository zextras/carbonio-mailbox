// SPDX-FileCopyrightText: 2022 Synacor, Inc.
// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.cs.service.mail;

import static org.junit.jupiter.api.Assertions.*;

import com.google.common.collect.ImmutableMap;
import com.google.common.collect.Sets;
import com.zextras.mailbox.MailboxTestSuite;
import com.zimbra.common.account.ZAttrProvisioning.MailThreadingAlgorithm;
import com.zimbra.common.mailbox.Color;
import com.zimbra.common.mailbox.ContactConstants;
import com.zimbra.common.service.ServiceException;
import com.zimbra.common.soap.Element;
import com.zimbra.common.soap.MailConstants;
import com.zimbra.common.soap.SoapProtocol;
import com.zimbra.common.util.Constants;
import com.zimbra.common.util.Pair;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.Config;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.mailbox.DeliveryOptions;
import com.zimbra.cs.mailbox.Flag;
import com.zimbra.cs.mailbox.MailItem;
import com.zimbra.cs.mailbox.MailItem.Type;
import com.zimbra.cs.mailbox.Mailbox;
import com.zimbra.cs.mailbox.MailboxContact;
import com.zimbra.cs.mailbox.MailboxItems;
import com.zimbra.cs.mailbox.MailboxMail;
import com.zimbra.cs.mailbox.MailboxManager;
import com.zimbra.cs.mailbox.MailboxSync;
import com.zimbra.cs.mailbox.MailboxTags;
import com.zimbra.cs.mailbox.MailboxTest;
import com.zimbra.cs.mailbox.MailboxTestUtil;
import com.zimbra.cs.mailbox.Message;
import com.zimbra.cs.mime.ParsedContact;
import com.zimbra.cs.service.AuthProvider;
import com.zimbra.cs.service.util.SyncToken;
import com.zimbra.soap.JaxbUtil;
import com.zimbra.soap.SoapEngine;
import com.zimbra.soap.ZimbraSoapContext;
import com.zimbra.soap.mail.message.SyncRequest;
import com.zimbra.soap.mail.message.SyncResponse;
import com.zimbra.soap.mail.type.MessageSummary;
import com.zimbra.soap.mail.type.SyncDeletedInfo;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import qa.unittest.TestUtil;

public class SyncTest extends MailboxTestSuite {
  @BeforeAll
  public static void init() throws Exception {
    Provisioning prov = Provisioning.getInstance();
    Config config = Provisioning.getInstance().getConfig(Provisioning.A_zimbraDefaultDomainName);
    config.setDefaultDomainName( "zimbra.com");
    prov.createDomain("zimbra.com", new HashMap<>());
    prov.createAccount("test@zimbra.com", "secret", new HashMap<>());
    prov.createAccount("test1@zimbra.com", "secret", new HashMap<>());
    prov.createAccount("test2@zimbra.com", "secret", new HashMap<>());
  }

  static boolean verifyItemsPresentInResponse(
      Element response, int folderId, List<Integer> expectedIds, Type type)
      throws ServiceException {
    Pair<Integer, Element> pairFolderIdElement = new Pair<>(folderId, null);
    getFolderElement(response, pairFolderIdElement);
    assertNotNull(pairFolderIdElement.getSecond());
    Element folder = pairFolderIdElement.getSecond();
    Element item = null;
    if (type == Type.MESSAGE) {
      item = folder.getElement(MailConstants.E_MSG);
    } else if (type == Type.CONVERSATION) {
      item = folder.getElement(MailConstants.E_CONV);
    }
    assertNotNull(item);
    String ids = item.getAttribute(MailConstants.A_IDS);
    List<String> actualMsgIds = Arrays.asList(ids.split(","));
    assertEquals(expectedIds.size(), actualMsgIds.size());
    for (Integer id : expectedIds) {
      assertTrue(actualMsgIds.contains("" + id));
    }
    return true;
  }

  static boolean getFolderElement(Element response, Pair<Integer, Element> pairFolderIdElement)
      throws ServiceException {
    if (pairFolderIdElement.getSecond() != null) {
      return true;
    }
    if (pairFolderIdElement.getFirst() == response.getAttributeInt(MailConstants.A_ID, 0)) {
      pairFolderIdElement.setSecond(response);
      return true;
    } else if (response.hasChildren()) {
      List<Element> subFolders = response.listElements(MailConstants.E_FOLDER);
      for (Element subFolder : subFolders) {
        if (getFolderElement(subFolder, pairFolderIdElement)) {
          return true;
        }
      }
    }
    return false;
  }

  private static void removeDeleteFromList(Set<Integer> deleted, String[] deletes) {
    for (String del : deletes) {
      deleted.remove(Integer.valueOf(del));
    }
  }

  private static void removeItemsFromList(Set<Integer> modified, List<Object> listObj) {
    for (Object object : listObj) {
      MessageSummary ms = (MessageSummary) object;
      modified.remove(Integer.valueOf(ms.getId()));
    }
  }

  @Test
  void tags() throws Exception {
    Account acct = createAccount().create();
    Mailbox mbox = MailboxManager.getInstance().getMailboxByAccount(acct);

    new MailboxSync(mbox).beginTrackingSync();

    // create one tag implicitly and one explicitly
    ParsedContact pc =
        new ParsedContact(
            ImmutableMap.of(
                ContactConstants.A_firstName, "Bob", ContactConstants.A_lastName, "Smith"));
    new MailboxContact(mbox).createContact(null, pc, Mailbox.ID_FOLDER_CONTACTS, new String[] {"bar"}).getId();
    int tagId = new MailboxTags(mbox).createTag(null, "foo", new Color((byte) 4)).getId();

    Element request = new Element.XMLElement(MailConstants.SYNC_REQUEST);

    Map<String, Object> context = new HashMap<>();
    context.put(
        SoapEngine.ZIMBRA_CONTEXT,
        new ZimbraSoapContext(
            AuthProvider.getAuthToken(acct),
            acct.getId(),
            SoapProtocol.Soap12,
            SoapProtocol.Soap12));
    Element response = new Sync().handle(request, context);
    String token = response.getAttribute(MailConstants.A_TOKEN);

    // check that only the explicitly-created tag is returned in the sync response
    Element tagFolder = null;
    for (Element hidden :
        response.getElement(MailConstants.E_FOLDER).listElements(MailConstants.E_FOLDER)) {
      if (hidden.getAttribute(MailConstants.A_NAME).equals("Tags")) {
        tagFolder = hidden;
        break;
      }
    }
    assertNotNull(tagFolder, "could not find Tags folder in initial sync response");
    assertEquals(1, tagFolder.listElements(MailConstants.E_TAG).size(), "1 tag listed");
    Element t = tagFolder.listElements(MailConstants.E_TAG).get(0);
    assertEquals("foo", t.getAttribute(MailConstants.A_NAME), "listed tag named 'foo'");
    assertEquals(
        4,
        t.getAttributeLong(MailConstants.A_COLOR, MailItem.DEFAULT_COLOR),
        "correct color for tag 'foo'");

    // change tag color and re-sync
    new MailboxItems(mbox).setColor(null, tagId, MailItem.Type.TAG, (byte) 6);
    //        mbox.purge(MailItem.Type.TAG);
    request =
        new Element.XMLElement(MailConstants.SYNC_REQUEST)
            .addAttribute(MailConstants.A_TOKEN, token);

    response = new Sync().handle(request, context);
    assertNotEquals(
        token, response.getAttribute(MailConstants.A_TOKEN), "sync token change after tag color");
    token = response.getAttribute(MailConstants.A_TOKEN);

    // make sure the modified tag is returned in the sync response
    t = response.getOptionalElement(MailConstants.E_TAG);
    assertNotNull(t, "modified tag missing");
    assertEquals(
        6,
        t.getAttributeLong(MailConstants.A_COLOR, MailItem.DEFAULT_COLOR),
        "new color on serialized tag");
  }

  @Test
  void msgConversationsCutoff() throws Exception {
    Account acct = createAccount().create();
    Mailbox mbox = MailboxManager.getInstance().getMailboxByAccount(acct);

    new MailboxSync(mbox).beginTrackingSync();
    acct.setMailThreadingAlgorithm(MailThreadingAlgorithm.subject);
    int currTime = (int) (System.currentTimeMillis() / 1000);
    long before60min = currTime - (60 * Constants.SECONDS_PER_MINUTE);
    long before45min = currTime - (45 * Constants.SECONDS_PER_MINUTE);
    long before30min = currTime - (30 * Constants.SECONDS_PER_MINUTE);
    long before15min = currTime - (15 * Constants.SECONDS_PER_MINUTE);

    Message msg60minbefore =
        TestUtil.addMessage(mbox, Mailbox.ID_FOLDER_INBOX, "test1 x", before60min * 1000);
    Message msg45minbefore =
        TestUtil.addMessage(mbox, Mailbox.ID_FOLDER_INBOX, "Re: test1 x", before45min * 1000);
    Message msg30minbefore =
        TestUtil.addMessage(mbox, Mailbox.ID_FOLDER_INBOX, "test2 x", before30min * 1000);
    Message msg15minbefore =
        TestUtil.addMessage(mbox, Mailbox.ID_FOLDER_INBOX, "Re: test2 x", before15min * 1000);
    int convId1 = msg60minbefore.getConversationId();
    int convId2 = msg30minbefore.getConversationId();
    List<Integer> expectedConvIds = new ArrayList<>();
    List<Integer> expectedMsgIds = new ArrayList<>();

    // No message no conversation should be returned if msgCutOff is current time.
    SyncRequest request = new SyncRequest();
    request.setMsgCutoff(currTime);
    request.setFolderId("" + Mailbox.ID_FOLDER_ROOT);
    Map<String, Object> context = new HashMap<>();
    context.put(
        SoapEngine.ZIMBRA_CONTEXT,
        new ZimbraSoapContext(
            AuthProvider.getAuthToken(acct),
            acct.getId(),
            SoapProtocol.Soap12,
            SoapProtocol.Soap12));
    Element response = new Sync().handle(JaxbUtil.jaxbToElement(request), context);
    Pair<Integer, Element> pairFolderIdElement = new Pair<>(Mailbox.ID_FOLDER_CONVERSATIONS, null);
    getFolderElement(response, pairFolderIdElement);
    assertNotNull(pairFolderIdElement.getSecond());
    assertNull(pairFolderIdElement.getSecond().getOptionalElement(MailConstants.E_CONV));
    pairFolderIdElement = new Pair<>(Mailbox.ID_FOLDER_INBOX, null);
    getFolderElement(response, pairFolderIdElement);
    assertNotNull(pairFolderIdElement.getSecond());
    assertNull(pairFolderIdElement.getSecond().getOptionalElement(MailConstants.E_MSG));

    // 4 messages 2 conversation should be returned if msgCutOff is current time - 61 mins.
    request = new SyncRequest();
    request.setMsgCutoff(currTime - 61 * Constants.SECONDS_PER_MINUTE);
    request.setFolderId("" + Mailbox.ID_FOLDER_ROOT);
    response = new Sync().handle(JaxbUtil.jaxbToElement(request), context);
    expectedConvIds.add(convId1);
    expectedConvIds.add(convId2);
    assertTrue(
        verifyItemsPresentInResponse(
            response, Mailbox.ID_FOLDER_CONVERSATIONS, expectedConvIds, Type.CONVERSATION));
    expectedConvIds.clear();
    expectedMsgIds.add(msg60minbefore.getId());
    expectedMsgIds.add(msg45minbefore.getId());
    expectedMsgIds.add(msg30minbefore.getId());
    expectedMsgIds.add(msg15minbefore.getId());
    assertTrue(
        verifyItemsPresentInResponse(
            response, Mailbox.ID_FOLDER_INBOX, expectedMsgIds, Type.MESSAGE));
    expectedMsgIds.clear();

    // 2 messages 1 conversation should be returned if msgCutOff is current time - 31 mins.
    request = new SyncRequest();
    request.setMsgCutoff(currTime - 31 * Constants.SECONDS_PER_MINUTE);
    request.setFolderId("" + Mailbox.ID_FOLDER_ROOT);
    response = new Sync().handle(JaxbUtil.jaxbToElement(request), context);
    expectedConvIds.add(convId2);
    assertTrue(
        verifyItemsPresentInResponse(
            response, Mailbox.ID_FOLDER_CONVERSATIONS, expectedConvIds, Type.CONVERSATION));
    expectedConvIds.clear();
    expectedMsgIds.add(msg30minbefore.getId());
    expectedMsgIds.add(msg15minbefore.getId());
    assertTrue(
        verifyItemsPresentInResponse(
            response, Mailbox.ID_FOLDER_INBOX, expectedMsgIds, Type.MESSAGE));
    expectedMsgIds.clear();

    // 1 messages 1 conversation should be returned if msgCutOff is current time - 16 mins.
    request = new SyncRequest();
    request.setMsgCutoff(currTime - 16 * Constants.SECONDS_PER_MINUTE);
    request.setFolderId("" + Mailbox.ID_FOLDER_ROOT);
    response = new Sync().handle(JaxbUtil.jaxbToElement(request), context);
    expectedConvIds.add(convId2);
    assertTrue(
        verifyItemsPresentInResponse(
            response, Mailbox.ID_FOLDER_CONVERSATIONS, expectedConvIds, Type.CONVERSATION));
    expectedConvIds.clear();
    expectedMsgIds.add(msg15minbefore.getId());
    assertTrue(
        verifyItemsPresentInResponse(
            response, Mailbox.ID_FOLDER_INBOX, expectedMsgIds, Type.MESSAGE));
    expectedMsgIds.clear();

    // Delete message before 15mins no messages no conversation should be returned if msgCutOff is
    // current time - 16 mins.
    new MailboxItems(mbox).delete(null, msg15minbefore.getId(), Type.MESSAGE);
    request = new SyncRequest();
    request.setMsgCutoff(currTime - 16 * Constants.SECONDS_PER_MINUTE);
    request.setFolderId("" + Mailbox.ID_FOLDER_ROOT);
    response = new Sync().handle(JaxbUtil.jaxbToElement(request), context);
    pairFolderIdElement = new Pair<>(Mailbox.ID_FOLDER_CONVERSATIONS, null);
    getFolderElement(response, pairFolderIdElement);
    assertNotNull(pairFolderIdElement.getSecond());
    assertNull(pairFolderIdElement.getSecond().getOptionalElement(MailConstants.E_CONV));
    pairFolderIdElement = new Pair<>(Mailbox.ID_FOLDER_INBOX, null);
    getFolderElement(response, pairFolderIdElement);
    assertNotNull(pairFolderIdElement.getSecond());
    assertNull(pairFolderIdElement.getSecond().getOptionalElement(MailConstants.E_MSG));
  }

  @Test
  void conversations() throws Exception {
    Account acct = createAccount().create();
    Mailbox mbox = MailboxManager.getInstance().getMailboxByAccount(acct);

    new MailboxSync(mbox).beginTrackingSync();

    // message and reply in inbox
    int msgId =
        new MailboxMail(mbox).addMessage(
                null,
                MailboxTestUtil.generateMessage("test subject"),
                MailboxTest.STANDARD_DELIVERY_OPTIONS,
                null)
            .getId();
    DeliveryOptions dopt =
        new DeliveryOptions().setFolderId(Mailbox.ID_FOLDER_INBOX).setConversationId(-msgId);
    Message msg =
        new MailboxMail(mbox).addMessage(null, MailboxTestUtil.generateMessage("Re: test subject"), dopt, null);
    int convId = msg.getConversationId();
    Set<Integer> expectedDeletes = Sets.newHashSet(convId, msgId, msg.getId());

    // initial sync
    Element request = new Element.XMLElement(MailConstants.SYNC_REQUEST);

    Map<String, Object> context = new HashMap<>();
    context.put(
        SoapEngine.ZIMBRA_CONTEXT,
        new ZimbraSoapContext(
            AuthProvider.getAuthToken(acct),
            acct.getId(),
            SoapProtocol.Soap12,
            SoapProtocol.Soap12));

    Element response = new Sync().handle(request, context);
    String token = response.getAttribute(MailConstants.A_TOKEN);

    Element rootFolder = response.getElement(MailConstants.E_FOLDER);
    List<Element> subFolders = rootFolder.listElements(MailConstants.E_FOLDER);
    boolean found = true;
    for (Element subFolder : subFolders) {
      if (subFolder.getAttributeInt(MailConstants.A_ID, 0) == Mailbox.ID_FOLDER_CONVERSATIONS) {
        Element conversations = subFolder.getElement(MailConstants.E_CONV);
        String ids = conversations.getAttribute(MailConstants.A_IDS);
        String[] convIds = ids.split(",");
        assertEquals(1, convIds.length);
        assertEquals(convId + "", convIds[0]);
        break;
      }
    }

    assertTrue(found, "found expected converation");

    // delete original conv
    new MailboxItems(mbox).delete(null, convId, MailItem.Type.CONVERSATION);

    // new conv
    msgId =
        new MailboxMail(mbox).addMessage(
                null,
                MailboxTestUtil.generateMessage("test subject 2"),
                MailboxTest.STANDARD_DELIVERY_OPTIONS,
                null)
            .getId();
    dopt = new DeliveryOptions().setFolderId(Mailbox.ID_FOLDER_INBOX).setConversationId(-msgId);
    convId =
        new MailboxMail(mbox).addMessage(null, MailboxTestUtil.generateMessage("Re: test subject 2"), dopt, null)
            .getConversationId();

    // delta sync
    request = new Element.XMLElement(MailConstants.SYNC_REQUEST);
    request.addAttribute(MailConstants.A_TOKEN, token);
    response = new Sync().handle(request, context);

    Element conv = response.getElement(MailConstants.E_CONV);
    assertEquals(convId, conv.getAttributeInt(MailConstants.A_ID));

    Element deleted = response.getElement(MailConstants.E_DELETED);
    String ids = deleted.getAttribute(MailConstants.A_IDS);
    String[] deletedIds = ids.split(",");
    assertEquals(3, deletedIds.length);
    for (String delete : deletedIds) {
      assertTrue(expectedDeletes.remove(Integer.valueOf(delete)), "id " + delete + " deleted");
    }

    assertTrue(expectedDeletes.isEmpty(), "all expected ids deleted");
  }

  /**
   * Test Sync should not send duplicate deletes.
   *
   * @throws Exception
   */
  @Test
  void detaSyncTest() throws Exception {
    Account acct = createAccount().create();
    Mailbox mbox = MailboxManager.getInstance().getMailboxByAccount(acct);
    new MailboxSync(mbox).beginTrackingSync();
    SyncRequest request = new SyncRequest();
    Map<String, Object> context = new HashMap<>();
    context.put(
        SoapEngine.ZIMBRA_CONTEXT,
        new ZimbraSoapContext(
            AuthProvider.getAuthToken(acct),
            acct.getId(),
            SoapProtocol.Soap12,
            SoapProtocol.Soap12));
    Element response = new Sync().handle(JaxbUtil.jaxbToElement(request), context);
    SyncResponse syncRes = JaxbUtil.elementToJaxb(response);
    String token = syncRes.getToken();
    int msgId1 =
        new MailboxMail(mbox).addMessage(
                null,
                MailboxTestUtil.generateMessage("test subject"),
                MailboxTest.STANDARD_DELIVERY_OPTIONS,
                null)
            .getId();
    int msgId2 =
        new MailboxMail(mbox).addMessage(
                null,
                MailboxTestUtil.generateMessage("test subject"),
                MailboxTest.STANDARD_DELIVERY_OPTIONS,
                null)
            .getId();

    request = new SyncRequest();
    request.setToken(token);
    response = new Sync().handle(JaxbUtil.jaxbToElement(request), context);
    syncRes = JaxbUtil.elementToJaxb(response);
    token = syncRes.getToken();

    // delta set setMaximumChangeCount=2 Add 3 message and delete 2 message.
    int msgId3 =
        new MailboxMail(mbox).addMessage(
                null,
                MailboxTestUtil.generateMessage("test subject"),
                MailboxTest.STANDARD_DELIVERY_OPTIONS,
                null)
            .getId();
    new MailboxMail(mbox).addMessage(
            null,
            MailboxTestUtil.generateMessage("test subject"),
            MailboxTest.STANDARD_DELIVERY_OPTIONS,
            null)
        .getId();
    new MailboxMail(mbox).addMessage(
            null,
            MailboxTestUtil.generateMessage("test subject"),
            MailboxTest.STANDARD_DELIVERY_OPTIONS,
            null)
        .getId();
    new MailboxItems(mbox).delete(null, msgId1, Type.MESSAGE);
    new MailboxItems(mbox).delete(null, msgId2, Type.MESSAGE);
    request = new SyncRequest();
    request.setToken(token);
    request.setChangeLimit(2);
    response = new Sync().handle(JaxbUtil.jaxbToElement(request), context);
    syncRes = JaxbUtil.elementToJaxb(response);
    token = syncRes.getToken();

    // Expected all deletes and 2 added message. and hasMore=true
    SyncDeletedInfo sdi1 = syncRes.getDeleted();
    String[] deletes = sdi1.getIds().split(",");
    assertEquals(2, syncRes.getItems().size());
    assertEquals(2, deletes.length);

    new MailboxItems(mbox).delete(null, msgId3, Type.MESSAGE);
    request = new SyncRequest();
    request.setToken(token);
    request.setChangeLimit(2);
    response = new Sync().handle(JaxbUtil.jaxbToElement(request), context);
    syncRes = JaxbUtil.elementToJaxb(response);

    // It should return 1 modified and 1 deleted.
    SyncDeletedInfo sdi2 = syncRes.getDeleted();
    deletes = sdi2.getIds().split(",");
    assertEquals(1, syncRes.getItems().size());
    assertEquals(1, deletes.length);
    token = syncRes.getToken();

    // Add 3 messages 1 with current date and 2 past date.
    int currTime = (int) (System.currentTimeMillis() / 1000);
    long before60min = currTime - (60 * Constants.SECONDS_PER_MINUTE);
    long before45min = currTime - (45 * Constants.SECONDS_PER_MINUTE);
    TestUtil.addMessage(mbox, Mailbox.ID_FOLDER_INBOX, "test1 x", before60min * 1000);
    TestUtil.addMessage(mbox, Mailbox.ID_FOLDER_INBOX, "test2 x", before45min * 1000);
    new MailboxMail(mbox).addMessage(
        null,
        MailboxTestUtil.generateMessage("test3 x"),
        MailboxTest.STANDARD_DELIVERY_OPTIONS,
        null);

    // Delta Sync without msgCutoff. should return all 3 added messages.
    request = new SyncRequest();
    request.setToken(token);
    request.setChangeLimit(5);
    response = new Sync().handle(JaxbUtil.jaxbToElement(request), context);
    syncRes = JaxbUtil.elementToJaxb(response);
    // It should return 3 modified.
    assertEquals(3, syncRes.getItems().size());

    // Delta Sync with msgCutoff before45min -1. should return only 2 of added messages.
    request = new SyncRequest();
    request.setToken(token);
    request.setChangeLimit(5);
    request.setMsgCutoff(currTime - (46 * Constants.SECONDS_PER_MINUTE));
    response = new Sync().handle(JaxbUtil.jaxbToElement(request), context);
    syncRes = JaxbUtil.elementToJaxb(response);
    assertEquals(2, syncRes.getItems().size());

    // Delta Sync with msgCutoff currenttime -1. should return only 1 of added messages.
    request = new SyncRequest();
    request.setToken(token);
    request.setChangeLimit(5);
    request.setMsgCutoff(currTime - 1);
    response = new Sync().handle(JaxbUtil.jaxbToElement(request), context);
    syncRes = JaxbUtil.elementToJaxb(response);
    assertEquals(1, syncRes.getItems().size());
  }

  /**
   * Test Sync should not send duplicate deletes.
   *
   * @throws Exception
   */
  @Test
  void detaSyncMovedMessageTest() throws Exception {
    Account acct = createAccount().create();
    Mailbox mbox = MailboxManager.getInstance().getMailboxByAccount(acct);
    new MailboxSync(mbox).beginTrackingSync();
    SyncRequest request = new SyncRequest();
    request.setFolderId("2");
    Map<String, Object> context = new HashMap<>();
    Set<Integer> deleted = new HashSet<>();
    context.put(
        SoapEngine.ZIMBRA_CONTEXT,
        new ZimbraSoapContext(
            AuthProvider.getAuthToken(acct),
            acct.getId(),
            SoapProtocol.Soap12,
            SoapProtocol.Soap12));
    Element response = new Sync().handle(JaxbUtil.jaxbToElement(request), context);
    SyncResponse syncRes = JaxbUtil.elementToJaxb(response);
    String token = syncRes.getToken();
    int msgId1 =
        new MailboxMail(mbox).addMessage(
                null,
                MailboxTestUtil.generateMessage("test subject"),
                MailboxTest.STANDARD_DELIVERY_OPTIONS,
                null)
            .getId();
    int msgId2 =
        new MailboxMail(mbox).addMessage(
                null,
                MailboxTestUtil.generateMessage("test subject"),
                MailboxTest.STANDARD_DELIVERY_OPTIONS,
                null)
            .getId();

    request = new SyncRequest();
    request.setFolderId("2");
    request.setToken(token);
    response = new Sync().handle(JaxbUtil.jaxbToElement(request), context);
    syncRes = JaxbUtil.elementToJaxb(response);
    token = syncRes.getToken();

    // delta set setMaximumChangeCount=2 Add 3 message and delete 2 message.
    int msgId3 =
        new MailboxMail(mbox).addMessage(
                null,
                MailboxTestUtil.generateMessage("test subject"),
                MailboxTest.STANDARD_DELIVERY_OPTIONS,
                null)
            .getId();
    new MailboxMail(mbox).addMessage(
            null,
            MailboxTestUtil.generateMessage("test subject"),
            MailboxTest.STANDARD_DELIVERY_OPTIONS,
            null)
        .getId();
    new MailboxMail(mbox).addMessage(
            null,
            MailboxTestUtil.generateMessage("test subject"),
            MailboxTest.STANDARD_DELIVERY_OPTIONS,
            null)
        .getId();
    new MailboxItems(mbox).move(null, msgId1, Type.MESSAGE, 5);
    new MailboxItems(mbox).move(null, msgId2, Type.MESSAGE, 5);
    deleted.add(msgId1);
    deleted.add(msgId2);
    request = new SyncRequest();
    request.setChangeLimit(2);
    request.setToken(token);
    request.setFolderId("2");
    response = new Sync().handle(JaxbUtil.jaxbToElement(request), context);
    syncRes = JaxbUtil.elementToJaxb(response);
    token = syncRes.getToken();

    // Expected all deletes and 2 added message. and hasMore=true
    assertEquals(2, syncRes.getItems().size());
    SyncDeletedInfo sdi1 = syncRes.getDeleted();
    String[] deletes = sdi1.getIds().split(",");
    removeDeleteFromList(deleted, deletes);
    assertTrue(syncRes.getMore());
    assertTrue(deleted.isEmpty());

    // Move one more message.
    new MailboxItems(mbox).move(null, msgId3, Type.MESSAGE, 5);
    request = new SyncRequest();
    request.setFolderId("2");
    request.setToken(token);
    response = new Sync().handle(JaxbUtil.jaxbToElement(request), context);
    syncRes = JaxbUtil.elementToJaxb(response);

    // It should return 1 modified and 1 deleted.
    SyncDeletedInfo sdi2 = syncRes.getDeleted();
    deletes = sdi2.getIds().split(",");
    assertEquals(1, syncRes.getItems().size());
    assertEquals(1, deletes.length);
  }

  /**
   * Test Paginations. 1. Modified paged , delete paged (del cutoff modseq < modified cutoff mod
   * Seq) 2. All modified , delete paged. 3. Modified paged , delete paged (del cutoff modseq >
   * modified cutoff mod Seq) 4. Modified paged , all deletes. 5. Modified and delete unpaged.
   *
   * @throws Exception
   */
  @Test
  void testPaginatedSync() throws Exception {
    Account acct = createAccount().create();
    Mailbox mbox = MailboxManager.getInstance().getMailboxByAccount(acct);
    new MailboxSync(mbox).beginTrackingSync();
    SyncRequest request = new SyncRequest();
    request.setFolderId("2");
    Map<String, Object> context = new HashMap<>();
    context.put(
        SoapEngine.ZIMBRA_CONTEXT,
        new ZimbraSoapContext(
            AuthProvider.getAuthToken(acct),
            acct.getId(),
            SoapProtocol.Soap12,
            SoapProtocol.Soap12));
    Element response = new Sync().handle(JaxbUtil.jaxbToElement(request), context);
    SyncResponse syncRes = JaxbUtil.elementToJaxb(response);
    Set<Integer> itemsDeleted = new HashSet<>();
    Set<Integer> itemsAddedOrModified = new HashSet<>();

    String token = syncRes.getToken();
    int msgId1 =
        new MailboxMail(mbox).addMessage(
                null,
                MailboxTestUtil.generateMessage("test subject"),
                MailboxTest.STANDARD_DELIVERY_OPTIONS,
                null)
            .getId();
    int msgId2 =
        new MailboxMail(mbox).addMessage(
                null,
                MailboxTestUtil.generateMessage("test subject"),
                MailboxTest.STANDARD_DELIVERY_OPTIONS,
                null)
            .getId();
    int msgId3 =
        new MailboxMail(mbox).addMessage(
                null,
                MailboxTestUtil.generateMessage("test subject"),
                MailboxTest.STANDARD_DELIVERY_OPTIONS,
                null)
            .getId();
    int msgId4 =
        new MailboxMail(mbox).addMessage(
                null,
                MailboxTestUtil.generateMessage("test subject"),
                MailboxTest.STANDARD_DELIVERY_OPTIONS,
                null)
            .getId();
    int msgId5 =
        new MailboxMail(mbox).addMessage(
                null,
                MailboxTestUtil.generateMessage("test subject"),
                MailboxTest.STANDARD_DELIVERY_OPTIONS,
                null)
            .getId();
    int msgId6 =
        new MailboxMail(mbox).addMessage(
                null,
                MailboxTestUtil.generateMessage("test subject"),
                MailboxTest.STANDARD_DELIVERY_OPTIONS,
                null)
            .getId();

    itemsAddedOrModified.add(msgId1);
    itemsAddedOrModified.add(msgId2);
    itemsAddedOrModified.add(msgId3);
    itemsAddedOrModified.add(msgId4);
    itemsAddedOrModified.add(msgId5);
    itemsAddedOrModified.add(msgId6);
    request = new SyncRequest();
    request.setChangeLimit(100);
    request.setFolderId("2");
    request.setToken(token);
    response = new Sync().handle(JaxbUtil.jaxbToElement(request), context);
    syncRes = JaxbUtil.elementToJaxb(response);
    List<Object> listObj = syncRes.getItems();
    removeItemsFromList(itemsAddedOrModified, listObj);
    assertTrue(itemsAddedOrModified.isEmpty());
    token = syncRes.getToken();

    // Modified paged , delete paged (del cutoff modseq < modified cutoff mod Seq);
    new MailboxItems(mbox).move(null, msgId1, Type.MESSAGE, 5);
    new MailboxItems(mbox).move(null, msgId2, Type.MESSAGE, 5);
    new MailboxItems(mbox).delete(null, msgId3, Type.MESSAGE);
    new MailboxTags(mbox).alterTag(
        null,
        new int[] {msgId5, msgId6, msgId4},
        MailItem.Type.MESSAGE,
        Flag.FlagInfo.UNREAD,
        true,
        null);
    itemsDeleted.add(msgId1);
    itemsDeleted.add(msgId2);
    itemsDeleted.add(msgId3);
    itemsAddedOrModified.add(msgId4);
    itemsAddedOrModified.add(msgId5);
    itemsAddedOrModified.add(msgId6);

    request = new SyncRequest();
    request.setToken(token);
    request.setFolderId("2");
    request.setChangeLimit(2);
    request.setDeleteLimit(2);
    response = new Sync().handle(JaxbUtil.jaxbToElement(request), context);
    syncRes = JaxbUtil.elementToJaxb(response);
    token = syncRes.getToken();

    // Expected 2 deletes and 2 added message. and hasMore=true
    SyncDeletedInfo sdi1 = syncRes.getDeleted();
    String[] deletes = sdi1.getIds().split(",");
    assertEquals(2, deletes.length);
    removeDeleteFromList(itemsDeleted, deletes);
    assertEquals(1, itemsDeleted.size()); // pending to sync.
    listObj = syncRes.getItems();
    assertEquals(2, listObj.size());
    removeItemsFromList(itemsAddedOrModified, listObj);
    assertEquals(1, itemsAddedOrModified.size()); // pending to sync.
    assertTrue(syncRes.getMore());
    SyncToken syncToken = new SyncToken(token);
    int lastChange = syncToken.getChangeId();
    int lastDel = syncToken.getDeleteModSeq();
    assertTrue(lastDel < lastChange);

    // Test3: previous interrupted sync. All modified and delete paged.
    new MailboxItems(mbox).move(null, msgId5, Type.MESSAGE, 5);
    new MailboxItems(mbox).delete(null, msgId4, Type.MESSAGE);
    itemsDeleted.add(msgId4);
    itemsDeleted.add(msgId5);

    request = new SyncRequest();
    request.setToken(token);
    request.setFolderId("2");
    request.setDeleteLimit(2);
    request.setChangeLimit(2);
    response = new Sync().handle(JaxbUtil.jaxbToElement(request), context);
    syncRes = JaxbUtil.elementToJaxb(response);
    token = syncRes.getToken();

    // Expected all modified and 2 deleted message. and hasMore=true
    SyncDeletedInfo sdi2 = syncRes.getDeleted();
    deletes = sdi2.getIds().split(",");
    assertEquals(2, deletes.length);
    removeDeleteFromList(itemsDeleted, deletes);
    assertEquals(1, itemsDeleted.size()); // pending to sync.
    listObj = syncRes.getItems();
    assertEquals(1, listObj.size());
    removeItemsFromList(itemsAddedOrModified, listObj);
    assertEquals(0, itemsAddedOrModified.size()); // All synced.
    assertTrue(syncRes.getMore());
    syncToken = new SyncToken(token);
    lastChange = syncToken.getChangeId();
    lastDel = syncToken.getDeleteModSeq();
    assertTrue(lastDel < lastChange);
    assertTrue(syncRes.getMore());

    // Test3: previous interrupted sync. modified and delete paged.(del cutoff modseq > modified
    // cutoff mod Seq)
    int msgId7 =
        new MailboxMail(mbox).addMessage(
                null,
                MailboxTestUtil.generateMessage("test subject"),
                MailboxTest.STANDARD_DELIVERY_OPTIONS,
                null)
            .getId();
    int msgId8 =
        new MailboxMail(mbox).addMessage(
                null,
                MailboxTestUtil.generateMessage("test subject"),
                MailboxTest.STANDARD_DELIVERY_OPTIONS,
                null)
            .getId();
    int msgId9 =
        new MailboxMail(mbox).addMessage(
                null,
                MailboxTestUtil.generateMessage("test subject"),
                MailboxTest.STANDARD_DELIVERY_OPTIONS,
                null)
            .getId();
    new MailboxTags(mbox).alterTag(
        null, new int[] {msgId9}, MailItem.Type.MESSAGE, Flag.FlagInfo.UNREAD, true, null);
    new MailboxItems(mbox).delete(null, msgId6, Type.MESSAGE);
    itemsAddedOrModified.add(msgId7);
    itemsAddedOrModified.add(msgId8);
    itemsAddedOrModified.add(msgId9);
    itemsDeleted.add(msgId6);
    request = new SyncRequest();
    request.setToken(token);
    request.setFolderId("2");
    request.setChangeLimit(2);
    request.setDeleteLimit(1);
    response = new Sync().handle(JaxbUtil.jaxbToElement(request), context);
    syncRes = JaxbUtil.elementToJaxb(response);
    token = syncRes.getToken();

    // Expected 1 deletes and 2 added message. and hasMore=true
    SyncDeletedInfo sdi3 = syncRes.getDeleted();
    deletes = sdi3.getIds().split(",");
    assertEquals(1, deletes.length);
    removeDeleteFromList(itemsDeleted, deletes);
    assertEquals(1, itemsDeleted.size()); // pending to sync.
    listObj = syncRes.getItems();
    assertEquals(2, listObj.size());
    removeItemsFromList(itemsAddedOrModified, listObj);
    assertEquals(1, itemsAddedOrModified.size()); // pending to sync.
    assertTrue(syncRes.getMore());
    syncToken = new SyncToken(token);
    lastChange = syncToken.getChangeId();
    lastDel = syncToken.getDeleteModSeq();
    assertTrue(lastDel > lastChange);
    assertTrue(syncRes.getMore());

    // Test4: previous interrupted sync. Modified paged and All Deletes.
    int msgId10 =
        new MailboxMail(mbox).addMessage(
                null,
                MailboxTestUtil.generateMessage("test subject"),
                MailboxTest.STANDARD_DELIVERY_OPTIONS,
                null)
            .getId();
    int msgId11 =
        new MailboxMail(mbox).addMessage(
                null,
                MailboxTestUtil.generateMessage("test subject"),
                MailboxTest.STANDARD_DELIVERY_OPTIONS,
                null)
            .getId();
    int msgId12 =
        new MailboxMail(mbox).addMessage(
                null,
                MailboxTestUtil.generateMessage("test subject"),
                MailboxTest.STANDARD_DELIVERY_OPTIONS,
                null)
            .getId();
    new MailboxTags(mbox).alterTag(
        null, new int[] {msgId9}, MailItem.Type.MESSAGE, Flag.FlagInfo.UNREAD, true, null);
    new MailboxItems(mbox).delete(null, msgId9, Type.MESSAGE);
    itemsAddedOrModified.add(msgId10);
    itemsAddedOrModified.add(msgId11);
    itemsAddedOrModified.add(msgId12);
    itemsAddedOrModified.remove(msgId9);
    itemsDeleted.add(msgId9);
    request = new SyncRequest();
    request.setToken(token);
    request.setFolderId("2");
    request.setDeleteLimit(2);
    request.setChangeLimit(2);
    response = new Sync().handle(JaxbUtil.jaxbToElement(request), context);
    syncRes = JaxbUtil.elementToJaxb(response);
    token = syncRes.getToken();

    // Expected 2 deletes and 2 added message. and hasMore=true.
    // trick: deleted the remaining to sync modified message from last sync.
    SyncDeletedInfo sdi4 = syncRes.getDeleted();
    deletes = sdi4.getIds().split(",");
    assertEquals(2, deletes.length);
    removeDeleteFromList(itemsDeleted, deletes);
    assertEquals(0, itemsDeleted.size()); // All synced.
    listObj = syncRes.getItems();
    assertEquals(2, listObj.size());
    removeItemsFromList(itemsAddedOrModified, listObj);
    assertEquals(1, itemsAddedOrModified.size()); // pending to sync.
    assertTrue(syncRes.getMore());
    syncToken = new SyncToken(token);
    lastChange = syncToken.getChangeId();
    lastDel = syncToken.getDeleteModSeq();
    assertEquals(lastDel, mbox.getLastChangeID());
    assertTrue(syncRes.getMore());

    // Test5: All deletes and all Modified.
    int msgId13 =
        new MailboxMail(mbox).addMessage(
                null,
                MailboxTestUtil.generateMessage("test subject"),
                MailboxTest.STANDARD_DELIVERY_OPTIONS,
                null)
            .getId();
    new MailboxTags(mbox).alterTag(
        null, new int[] {msgId11}, MailItem.Type.MESSAGE, Flag.FlagInfo.UNREAD, true, null);
    new MailboxItems(mbox).delete(null, msgId10, Type.MESSAGE);
    itemsAddedOrModified.add(msgId13);
    itemsAddedOrModified.add(msgId11);
    itemsDeleted.add(msgId10);

    request = new SyncRequest();
    request.setToken(token);
    request.setFolderId("2");
    request.setDeleteLimit(0);
    request.setChangeLimit(10);
    response = new Sync().handle(JaxbUtil.jaxbToElement(request), context);
    syncRes = JaxbUtil.elementToJaxb(response);
    token = syncRes.getToken();

    // Expected 2 deletes and 2 added message. and hasMore=true.
    // trick: deleted the remaining to sync modified message from last sync.
    SyncDeletedInfo sdi5 = syncRes.getDeleted();
    deletes = sdi5.getIds().split(",");
    assertEquals(1, deletes.length);
    removeDeleteFromList(itemsDeleted, deletes);
    assertEquals(0, itemsDeleted.size()); // All synced.
    listObj = syncRes.getItems();
    assertEquals(3, listObj.size());
    removeItemsFromList(itemsAddedOrModified, listObj);
    assertEquals(0, itemsAddedOrModified.size()); // All synced.
    syncToken = new SyncToken(token);
    lastChange = syncToken.getChangeId();
    lastDel = syncToken.getDeleteModSeq();
    assertEquals(lastChange, mbox.getLastChangeID());
    assertEquals(lastDel, -1);
    assertNull(syncRes.getMore());
  }
}
