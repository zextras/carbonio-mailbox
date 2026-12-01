// SPDX-FileCopyrightText: 2022 Synacor, Inc.
// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.cs.mailbox;

import com.google.common.base.Strings;
import com.zimbra.common.mime.InternetAddress;
import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.ByteUtil;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.index.SortBy;
import com.zimbra.cs.mailbox.MailItem.Type;
import com.zimbra.cs.mailbox.Tag.NormalizedTags;
import com.zimbra.cs.mime.ParsedAddress;
import com.zimbra.cs.mime.ParsedContact;
import com.zimbra.cs.redolog.op.CreateContact;
import com.zimbra.cs.redolog.op.ModifyContact;
import com.zimbra.cs.store.MailboxBlob;
import com.zimbra.cs.store.StagedBlob;
import com.zimbra.cs.store.StoreManager;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import javax.mail.Address;

public class MailboxContact {

  private final Mailbox mbox;

  public MailboxContact(Mailbox mbox) {
    this.mbox = mbox;
  }

  public Contact getContactById(OperationContext octxt, int id) throws ServiceException {
    return (Contact) mbox.getItemById(octxt, id, MailItem.Type.CONTACT);
  }

  public List<Contact> getContactList(OperationContext octxt, int folderId)
      throws ServiceException {
    return getContactList(octxt, folderId, SortBy.NONE);
  }

  public List<Contact> getContactList(OperationContext octxt, int folderId, SortBy sort)
      throws ServiceException {
    List<Contact> contacts = new ArrayList<>();
    for (MailItem item : new MailboxItems(mbox).getItemList(octxt, MailItem.Type.CONTACT, folderId, sort)) {
      contacts.add((Contact) item);
    }
    return contacts;
  }

  public Contact createContact(
      OperationContext octxt, ParsedContact pc, int folderId, String[] tags)
      throws ServiceException {
    StoreManager sm = StoreManager.getInstance();
    StagedBlob staged = null;
    if (pc.hasAttachment()) {
      // write the contact content directly to the mailbox's blob staging area
      InputStream is = null;
      try {
        staged = sm.stage(is = pc.getContentStream(), (int) pc.getSize(), mbox);
      } catch (IOException ioe) {
        throw ServiceException.FAILURE("could not save contact blob", ioe);
      } finally {
        ByteUtil.closeStream(is);
      }
    }

    CreateContact redoRecorder = new CreateContact(mbox.getId(), folderId, pc, tags);

    boolean success = false;
    try {
      mbox.beginTransaction("createContact", octxt, redoRecorder);
      CreateContact redoPlayer = (CreateContact) mbox.currentChange().getRedoPlayer();
      boolean isRedo = redoPlayer != null;

      Tag.NormalizedTags ntags = new Tag.NormalizedTags(mbox, tags);

      int contactId = mbox.getNextItemId(isRedo ? redoPlayer.getContactId() : Mailbox.ID_AUTO_INCREMENT);

      MailboxBlob mblob = null;
      if (pc.hasAttachment()) {
        try {
          mblob = sm.renameTo(staged, mbox, contactId, mbox.getOperationChangeID());
          mbox.markOtherItemDirty(mblob);
        } catch (IOException ioe) {
          throw ServiceException.FAILURE("could not save contact blob", ioe);
        }
      }

      int flags = 0;
      Contact con =
          Contact.create(contactId, new MailboxFolders(mbox).getFolderById(folderId), mblob, pc, flags, ntags);
      redoRecorder.setContactId(contactId);

      mbox.index.add(con);

      success = true;
      return con;
    } finally {
      mbox.endTransaction(success);
      sm.quietDelete(staged);
    }
  }

  public void modifyContact(OperationContext octxt, int contactId, ParsedContact pc)
      throws ServiceException {
    StoreManager sm = StoreManager.getInstance();
    StagedBlob staged = null;
    if (pc.hasAttachment()) {
      // write the contact content directly to the mailbox's blob staging area
      InputStream is = null;
      try {
        staged = sm.stage(is = pc.getContentStream(), pc.getSize(), mbox);
      } catch (IOException ioe) {
        throw ServiceException.FAILURE("could not save contact blob", ioe);
      } finally {
        ByteUtil.closeStream(is);
      }
    }

    ModifyContact redoRecorder = new ModifyContact(mbox.getId(), contactId, pc);
    boolean success = false;
    try {
      mbox.beginTransaction("modifyContact", octxt, redoRecorder);
      Contact con = getContactById(contactId);
      if (!mbox.checkItemChangeID(con)) {
        throw MailServiceException.MODIFY_CONFLICT();
      }

      try {
        // setContent() calls reanalyze(), which also updates the contact fields even when there is
        // no blob
        con.setContent(staged, pc);
      } catch (IOException ioe) {
        throw ServiceException.FAILURE("could not save contact blob", ioe);
      }

      mbox.index.add(con);
      success = true;
    } finally {
      mbox.endTransaction(success);
      sm.quietDelete(staged);
    }
  }

  /**
   * Creates new contacts in AUTO_CONTACTS folder. Note: Its upto the caller to check whether the
   * email addresses in the list pre-exist.
   *
   * @param octxt operation context
   * @param addrs email addresses
   * @return newly created contacts
   */
  public List<Contact> createAutoContact(OperationContext octxt, Collection<InternetAddress> addrs)
      throws IOException {
    if (addrs.isEmpty()) {
      return Collections.emptyList();
    }
    List<Contact> result = new ArrayList<>(addrs.size());
    String locale =
        octxt != null && octxt.getAuthenticatedUser() != null
            ? octxt.getAuthenticatedUser().getPrefLocale()
            : null;
    boolean nameFormatLastFirst = false;
    if ("ja".equals(locale)) {
      nameFormatLastFirst = true;
    }
    for (InternetAddress addr : addrs) {
      ZimbraLog.mailbox.debug("Auto-adding new contact addr=%s", addr);
      try {
        result.add(
            createContact(
                octxt,
                new ParsedContact(new ParsedAddress(addr, nameFormatLastFirst).getAttributes()),
                Mailbox.ID_FOLDER_AUTO_CONTACTS,
                null));
      } catch (ServiceException e) {
        if (e.getCode().equals(MailServiceException.TOO_MANY_CONTACTS)) {
          ZimbraLog.mailbox.warn(
              "Aborting contact addition, " + "Failed to auto-add contact addr=%s", addr, e);
          return result;
        }
        ZimbraLog.mailbox.warn("Failed to auto-add contact addr=%s", addr, e);
      }
    }
    return result;
  }

  /**
   * Returns a list of contacts don't exist in any contacts folders.
   *
   * @param addrs email addresses
   * @return addresses doesn't exist
   */
  public Collection<Address> newContactAddrs(Collection<Address> addrs, String sender_domain) {
    if (addrs.isEmpty()) {
      return Collections.emptySet();
    }
    if (mbox.lock.isWriteLockedByCurrentThread()) { // TODO can't search while holding the mailbox lock
      ZimbraLog.mailbox.warn("Unable to auto-add contact while holding Mailbox lock");
      return Collections.emptySet();
    }
    Set<Address> newAddrs = new HashSet<>();
    for (Address addr : addrs) {
      if (addr instanceof javax.mail.internet.InternetAddress) {
        javax.mail.internet.InternetAddress iaddr = (javax.mail.internet.InternetAddress) addr;
        try {
          if (!Strings.isNullOrEmpty(iaddr.getAddress())
              && !iaddr.getAddress().contains(sender_domain)
              && !mbox.index.existsInContacts(
                  Collections.singleton(
                      new com.zimbra.common.mime.InternetAddress(
                          iaddr.getPersonal(), iaddr.getAddress())))) {
            newAddrs.add(addr);
          }
        } catch (IOException e) {
          // bug 86938: a corrupt index should not interrupt message delivery
          ZimbraLog.search.error("error searching index for contacts");
        }
      }
    }
    return newAddrs;
  }

  Contact getContactById(int id) throws ServiceException {
    return (Contact) mbox.getItemById(id, MailItem.Type.CONTACT);
  }
}
