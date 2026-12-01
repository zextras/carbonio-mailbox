// SPDX-FileCopyrightText: 2022 Synacor, Inc.
// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.cs.mailbox;

import com.google.common.collect.ImmutableSet;
import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.Pair;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Server;
import com.zimbra.cs.db.DbMailItem;
import com.zimbra.cs.db.DbMailbox;
import com.zimbra.cs.db.DbTag;
import com.zimbra.cs.imap.ImapMessage;
import com.zimbra.cs.mailbox.MailItem.PendingDelete;
import com.zimbra.cs.mailbox.MailItem.Type;
import com.zimbra.cs.mailbox.MailServiceException.NoSuchItemException;
import com.zimbra.cs.pop3.Pop3Message;
import com.zimbra.cs.redolog.op.PurgeImapDeleted;
import com.zimbra.cs.redolog.op.TrackImap;
import java.util.Date;
import java.util.List;
import java.util.Set;

public class MailboxImap {

  private final Mailbox mbox;

  public MailboxImap(Mailbox mbox) {
    this.mbox = mbox;
  }

  /**
   * Fetches a <tt>MailItem</tt> by its IMAP id.
   *
   * @throws MailServiceException if there is no <tt>MailItem</tt> with the given id.
   * @see MailServiceException#NO_SUCH_ITEM
   */
  public MailItem getItemByImapId(OperationContext octxt, int imapId, int folderId)
      throws ServiceException {
    boolean success = false;
    try {
      // tag/folder caches are populated in beginTransaction...
      mbox.beginTransaction("getItemByImapId", octxt);

      MailItem item = mbox.checkAccess(mbox.getCachedItem(imapId));
      // in general, the item will not have been moved and its id will be the same as its IMAP id.
      if (item == null) {
        try {
          item = mbox.checkAccess(MailItem.getById(mbox, imapId));
          if (item.getImapUid() != imapId) {
            item = null;
          }
        } catch (NoSuchItemException nsie) {
        }
      }
      // if it's not found, we have to search on the non-indexed IMAP_ID column...
      if (item == null) {
        item = mbox.checkAccess(MailItem.getByImapId(mbox, imapId, folderId));
      }
      if (Mailbox.isCachedType(item.getType())
          || item.getImapUid() != imapId
          || item.getFolderId() != folderId) {
        throw MailServiceException.NO_SUCH_ITEM(imapId);
      }
      success = true;
      return item;
    } finally {
      mbox.endTransaction(success);
    }
  }

  public List<ImapMessage> openImapFolder(OperationContext octxt, int folderId)
      throws ServiceException {
    return openImapFolder(octxt, folderId, null, null).getFirst();
  }

  public Pair<List<ImapMessage>, Boolean> openImapFolder(
      OperationContext octxt, int folderId, Integer limit, Integer cursorId)
      throws ServiceException {
    boolean success = false;
    try {
      mbox.beginTransaction("openImapFolder", octxt);
      Folder folder = mbox.getFolderById(folderId);
      Pair<List<ImapMessage>, Boolean> i4list = DbMailItem.loadImapFolder(folder, limit, cursorId);
      success = true;
      return i4list;
    } finally {
      mbox.endTransaction(success);
    }
  }

  public List<Pop3Message> openPop3Folder(
      OperationContext octxt, Set<Integer> folderIds, Date popSince) throws ServiceException {
    boolean success = false;
    try {
      mbox.beginTransaction("openPop3Folder", octxt);
      ImmutableSet.Builder<Folder> folders = ImmutableSet.builder();
      for (int folderId : folderIds) {
        folders.add(mbox.getFolderById(folderId));
      }
      List<Pop3Message> p3list = DbMailItem.loadPop3Folder(folders.build(), popSince);
      success = true;
      return p3list;
    } finally {
      mbox.endTransaction(success);
    }
  }

  public int getImapRecent(OperationContext octxt, int folderId) throws ServiceException {
    boolean success = false;
    try {
      mbox.beginTransaction("getImapRecent", octxt);
      Folder folder = mbox.checkAccess(mbox.getFolderById(folderId));
      int recent = folder.getImapRECENT();
      success = true;
      return recent;
    } finally {
      mbox.endTransaction(success);
    }
  }

  public int getImapRecentCutoff(OperationContext octxt, int folderId) throws ServiceException {
    boolean success = false;
    try {
      mbox.beginTransaction("getImapRecentCutoff", octxt);
      Folder folder = mbox.checkAccess(mbox.getFolderById(folderId));
      int cutoff = folder.getImapRECENTCutoff();
      success = true;
      return cutoff;
    } finally {
      mbox.endTransaction(success);
    }
  }

  public void beginTrackingImap() throws ServiceException {
    mbox.lock.lock();
    try {
      if (mbox.isTrackingImap()) {
        return;
      }
      TrackImap redoRecorder = new TrackImap(mbox.getId());
      boolean success = false;
      try {
        mbox.beginTransaction("beginTrackingImap", null, redoRecorder);
        DbMailbox.startTrackingImap(mbox);
        mbox.currentChange().imap = Boolean.TRUE;
        success = true;
      } finally {
        mbox.endTransaction(success);
      }
    } finally {
      mbox.lock.release();
    }
  }

  /**
   * Record that an IMAP client has seen all the messages in this folder as they are at this time.
   * This is used to determine which messages are considered by IMAP to be RECENT
   */
  public void recordImapSession(int folderId) throws ServiceException {
    boolean success = false;
    try {
      mbox.beginTransaction("recordImapSession", null);
      mbox.getFolderById(folderId).checkpointRECENT();
      success = true;
    } finally {
      mbox.endTransaction(success);
    }
  }

  public void purgeImapDeleted(OperationContext octxt) throws ServiceException {
    PurgeImapDeleted redoRecorder = new PurgeImapDeleted(mbox.getId());
    boolean success = false;
    try {
      mbox.beginTransaction("purgeImapDeleted", octxt, redoRecorder);

      Set<Folder> purgeable = mbox.getAccessibleFolders((short) (ACL.RIGHT_READ | ACL.RIGHT_DELETE));

      // short-circuit the DB call if we're tracking \Deleted counts and they're all 0
      boolean skipDB = false;
      if (mbox.getVersion().atLeast(1, 9)) {
        int deleted = 0;
        for (Folder folder : purgeable != null ? purgeable : mbox.listAllFolders()) {
          deleted += folder.getDeletedCount();
        }
        skipDB = deleted == 0;
      }

      if (!skipDB) {
        PendingDelete info = DbTag.getImapDeleted(mbox, purgeable);
        MailItem.delete(mbox, info, null, true, false);
      }
      success = true;
    } finally {
      mbox.endTransaction(success);
    }
  }

  /**
   * Finds and deletes old mail items deleted by imap client. Here, "old" depends on
   * zimbraMailImapDeletedMessageLifeTime.
   *
   * @throws ServiceException
   */
  public void purgeExpiredIMAPDeletedMessages(long imapDeletedMessageLifeTime)
      throws ServiceException {
    if (imapDeletedMessageLifeTime > 0) {
      ZimbraLog.purge.debug("Purging expired messages with IMAP \\Deleted flag");
      Server server = mbox.getAccount().getServer();
      int purgeBatchSize = server.getMailPurgeBatchSize();
      long cutOff = (System.currentTimeMillis() - imapDeletedMessageLifeTime) / 1000;
      ZimbraLog.purge.debug(
          "IMAP deleted message lifetime = %d, cutOff = %d", imapDeletedMessageLifeTime, cutOff);
      int batch = 0;
      List<Integer> itemIdsWithDeletedFlag = null;
      do {
        itemIdsWithDeletedFlag = DbMailItem.getIMAPDeletedItems(mbox, cutOff, purgeBatchSize);
        if (itemIdsWithDeletedFlag != null && itemIdsWithDeletedFlag.size() > 0) {
          batch++;
          ZimbraLog.purge.debug(
              "Batch %d - Found %d items with \\Deleted flags",
              batch, itemIdsWithDeletedFlag.size());
          int[] itemIds = new int[itemIdsWithDeletedFlag.size()];
          int pos = 0;
          for (Integer integer : itemIdsWithDeletedFlag) {
            itemIds[pos] = integer;
            pos++;
          }
          mbox.delete(null, itemIds, MailItem.Type.UNKNOWN, null);
          ZimbraLog.purge.debug("Batch %d - Finished", batch);
        }
      } while (!(itemIdsWithDeletedFlag.size() < purgeBatchSize));
      if (batch == 0 && (itemIdsWithDeletedFlag == null || itemIdsWithDeletedFlag.size() == 0)) {
        ZimbraLog.purge.debug("Could not find any expired messages with IMAP \\Deleted flag");
      } else {
        ZimbraLog.purge.debug(
            "Purged total "
                + ((batch > 1 ? (batch * purgeBatchSize) : 0) + itemIdsWithDeletedFlag.size())
                + " expired messages with IMAP \\Deleted flag");
      }
      itemIdsWithDeletedFlag = null;
    } else {
      ZimbraLog.purge.debug(
          "IMAP deleted message life time is not set, so bypassed purging messages with IMAP"
              + " \\Deleted flag");
    }
  }
}
