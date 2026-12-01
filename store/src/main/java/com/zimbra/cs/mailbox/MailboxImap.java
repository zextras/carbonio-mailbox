// SPDX-FileCopyrightText: 2022 Synacor, Inc.
// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.cs.mailbox;

import com.google.common.collect.ImmutableSet;
import com.google.common.collect.Sets;
import com.zimbra.common.mailbox.MailboxImapStore;
import com.zimbra.common.mailbox.OpContext;
import com.zimbra.common.mailbox.ZimbraQueryHitResults;
import com.zimbra.common.mailbox.ZimbraSearchParams;
import com.zimbra.common.service.ServiceException;
import com.zimbra.common.soap.SoapProtocol;
import com.zimbra.common.util.Pair;
import com.zimbra.common.util.UUIDUtil;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Server;
import com.zimbra.cs.db.DbMailItem;
import com.zimbra.cs.db.DbMailbox;
import com.zimbra.cs.db.DbTag;
import com.zimbra.cs.imap.ImapMessage;
import com.zimbra.cs.index.SearchParams;
import com.zimbra.cs.index.ZimbraQueryResults;
import com.zimbra.cs.mailbox.MailItem.PendingDelete;
import com.zimbra.cs.mailbox.MailItem.Type;
import com.zimbra.cs.mailbox.MailServiceException.NoSuchItemException;
import com.zimbra.cs.pop3.Pop3Message;
import com.zimbra.cs.redolog.op.ImapCopyItem;
import com.zimbra.cs.redolog.op.PurgeImapDeleted;
import com.zimbra.cs.redolog.op.SetImapUid;
import com.zimbra.cs.redolog.op.TrackImap;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Set;

public class MailboxImap implements MailboxImapStore {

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
      Folder folder = new MailboxFolders(mbox).getFolderById(folderId);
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
        folders.add(new MailboxFolders(mbox).getFolderById(folderId));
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
      Folder folder = mbox.checkAccess(new MailboxFolders(mbox).getFolderById(folderId));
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
      Folder folder = mbox.checkAccess(new MailboxFolders(mbox).getFolderById(folderId));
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
      new MailboxFolders(mbox).getFolderById(folderId).checkpointRECENT();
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
        if (itemIdsWithDeletedFlag.size() > 0) {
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
          new MailboxItems(mbox).delete(null, itemIds, MailItem.Type.UNKNOWN, null);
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

  /**
   * Resets the mailbox's "recent message count" to 0. A message is considered "recent" if: (a) it's
   * not a draft or a sent message, and (b) it was added since the last write operation associated
   * with any SOAP session.
   */
  @Override
  public void resetRecentMessageCount(OpContext octxt) throws ServiceException {
    mbox.resetRecentMessageCount((OperationContext) octxt);
  }

  /**
   * Returns the IDs of all items modified since a given change number. Will not return modified
   * folders or tags; for these you need to call
   *
   * @return a List of IDs of all caller-visible MailItems of the given type modified since the
   *     checkpoint
   */
  @Override
  public List<Integer> getIdsOfModifiedItemsInFolder(OpContext octxt, int lastSync, int folderId)
      throws ServiceException {
    Set<Integer> folderIds = Sets.newHashSet(folderId);
    return new MailboxSync(mbox).getModifiedItems(
            OperationContext.asOperationContext(octxt), lastSync, MailItem.Type.UNKNOWN, folderIds)
        .getFirst();
  }

  /**
   * @return the list of new IMAP UIDs corresponding to the specified items
   */
  @Override
  public List<Integer> resetImapUid(OpContext octxt, List<Integer> itemIds)
      throws ServiceException {
    SetImapUid redoRecorder = new SetImapUid(mbox.getId(), itemIds);

    List<Integer> newIds = new ArrayList<>();
    boolean success = false;
    try {
      mbox.beginTransaction("resetImapUid", OperationContext.asOperationContext(octxt), redoRecorder);
      SetImapUid redoPlayer = (SetImapUid) mbox.currentChange().getRedoPlayer();

      for (int id : itemIds) {
        MailItem item = mbox.getItemById(id, MailItem.Type.UNKNOWN);
        int imapId = redoPlayer == null ? Mailbox.ID_AUTO_INCREMENT : redoPlayer.getImapUid(id);
        item.setImapUid(mbox.getNextItemId(imapId));
        redoRecorder.setImapUid(item.getId(), item.getImapUid());
        newIds.add(item.getImapUid());
      }
      success = true;
      return newIds;
    } finally {
      mbox.endTransaction(success);
    }
  }

  public List<MailItem> imapCopy(
      OperationContext octxt, int[] itemIds, MailItem.Type type, int folderId)
      throws ServiceException {
    // this is an IMAP command, so we'd better be tracking IMAP changes by now...
    beginTrackingImap(); // TODO: there is likely no way this mailbox is not tracking IMAP already
    // if we are here

    for (int id : itemIds) {
      if (id <= 0) {
        throw MailItem.noSuchItem(id, type);
      }
    }

    ImapCopyItem redoRecorder = new ImapCopyItem(mbox.getId(), type, folderId);

    boolean success = false;
    try {
      mbox.beginTransaction("icopy", octxt, redoRecorder);
      ImapCopyItem redoPlayer = (ImapCopyItem) mbox.currentChange().getRedoPlayer();

      Folder target = new MailboxFolders(mbox).getFolderById(folderId);

      // fetch the items to copy and make sure the caller is up-to-date on change IDs
      MailItem[] items = mbox.getItemById(itemIds, type);
      long requiredQuota = 0;
      for (MailItem item : items) {
        mbox.checkItemChangeID(item);
        if (item.isQuotaCheckRequired()) {
          requiredQuota = requiredQuota + item.getSize();
        }
      }

      // check if mailbox has enough quota available to copy all the item.
      if (requiredQuota > 0) {
        ZimbraLog.mailbox.info("total space required to copy items = %d", requiredQuota);
        mbox.checkSizeChangeOnAddOperation(mbox.getEffectiveSize(requiredQuota));
      }

      List<MailItem> result = new ArrayList<>();

      for (MailItem item : items) {
        int srcId = item.getId();
        int newId =
            mbox.getNextItemId(redoPlayer == null ? Mailbox.ID_AUTO_INCREMENT : redoPlayer.getDestId(srcId));
        String newUuid =
            redoPlayer == null ? UUIDUtil.generateUUID() : redoPlayer.getDestUuid(srcId);

        new MailboxItems(mbox).trainSpamFilter(octxt, item, target, "imap copy");

        MailItem copy = item.icopy(target, newId, newUuid);
        result.add(copy);
        redoRecorder.setDest(srcId, newId, newUuid);
      }

      success = true;
      return result;
    } catch (IOException e) {
      throw ServiceException.FAILURE("IOException while copying items for IMAP", e);
    } finally {
      mbox.endTransaction(success);
    }
  }

  @Override
  public ZimbraSearchParams createSearchParams(String queryString) {
    SearchParams sp = new SearchParams();
    sp.setQueryString(queryString);
    return sp;
  }

  @SuppressWarnings("resource")
  @Override
  public ZimbraQueryHitResults searchImap(OpContext octx, ZimbraSearchParams params)
      throws ServiceException {
    ZimbraQueryResults zqr =
        mbox.index.search(
            SoapProtocol.Soap12, OperationContext.asOperationContext(octx), (SearchParams) params);
    return new LocalQueryHitResults(zqr);
  }
}
