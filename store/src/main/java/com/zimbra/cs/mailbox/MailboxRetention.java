// SPDX-FileCopyrightText: 2022 Synacor, Inc.
// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.cs.mailbox;

import com.google.common.primitives.Ints;
import com.zimbra.common.localconfig.LC;
import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.Constants;
import com.zimbra.common.util.DateUtil;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.db.DbMailItem.QueryParams;
import com.zimbra.cs.db.DbMailItem;
import com.zimbra.cs.db.DbMailbox;
import com.zimbra.cs.db.DbPool.DbConnection;
import com.zimbra.cs.db.DbPool;
import com.zimbra.cs.db.DbTag;
import com.zimbra.cs.index.SortBy;
import com.zimbra.cs.mailbox.MailItem.PendingDelete;
import com.zimbra.cs.mailbox.MailItem.Type;
import com.zimbra.cs.mailbox.MailServiceException.NoSuchItemException;
import com.zimbra.cs.mailbox.util.TypedIdList;
import com.zimbra.cs.redolog.op.DeleteItemFromDumpster;
import com.zimbra.cs.redolog.op.PurgeOldMessages;
import com.zimbra.cs.redolog.op.RecoverItem;
import com.zimbra.soap.mail.type.Policy;
import com.zimbra.soap.mail.type.RetentionPolicy;
import java.util.List;
import java.util.Set;

public class MailboxRetention {

  private final Mailbox mbox;

  public MailboxRetention(Mailbox mbox) {
    this.mbox = mbox;
  }

  /** Recovers items from dumpster. */
  public List<MailItem> recover(
      OperationContext octxt, int[] itemIds, MailItem.Type type, int folderId)
      throws ServiceException {
    RecoverItem redoRecorder = new RecoverItem(mbox.getId(), type, folderId);
    boolean success = false;
    try {
      mbox.beginTransaction("recover[]", octxt, redoRecorder);
      List<MailItem> result = new MailboxItems(mbox).copyInternal(itemIds, type, folderId, true);
      deleteFromDumpster(itemIds);
      success = true;
      return result;
    } finally {
      mbox.endTransaction(success);
    }
  }

  private int deleteFromDumpster(int[] itemIds) throws ServiceException {
    Folder trash = new MailboxFolders(mbox).getFolderById(Mailbox.ID_FOLDER_TRASH);
    if (!trash.canAccess(ACL.RIGHT_DELETE)) {
      throw ServiceException.PERM_DENIED("dumpster access denied");
    }

    int numDeleted = 0;
    for (int id : itemIds) {
      MailItem item = null;
      try {
        item = mbox.getDumpsterItemById(id, MailItem.Type.UNKNOWN);
      } catch (MailServiceException.NoSuchItemException e) {
        ZimbraLog.mailbox.info(
            "ignoring NO_SUCH_ITEM exception during dumpster delete; item id=" + id);
        continue;
      }
      item.delete();
      ++numDeleted;
    }
    return numDeleted;
  }

  public int deleteFromDumpster(OperationContext octxt, int[] itemIds) throws ServiceException {
    boolean isRedo = octxt != null && octxt.isRedo();
    if (!isRedo && !mbox.hasFullAdminAccess(octxt)) {
      throw ServiceException.PERM_DENIED("only admins can delete from dumpster");
    }
    DeleteItemFromDumpster redoRecorder = new DeleteItemFromDumpster(mbox.getId(), itemIds);
    boolean success = false;
    try {
      mbox.beginTransaction("deleteFromDumpster[]", octxt, redoRecorder);
      int numDeleted = deleteFromDumpster(itemIds);
      success = true;
      return numDeleted;
    } finally {
      mbox.endTransaction(success);
    }
  }

  public int emptyDumpster(OperationContext octxt) throws ServiceException {
    if (!mbox.hasFullAdminAccess(octxt)) {
      throw ServiceException.PERM_DENIED("only admins can delete from dumpster");
    }

    int numDeleted = 0;
    int batchSize = Provisioning.getInstance().getLocalServer().getMailEmptyFolderBatchSize();
    ZimbraLog.mailbox.info("Emptying dumpster with batchSize=" + batchSize);
    QueryParams params = new QueryParams();
    // +1 to catch items put into dumpster in the same second
    params
        .setChangeDateBefore((int) (System.currentTimeMillis() / 1000 + 1))
        .setRowLimit(batchSize);
    while (true) {
      mbox.lock.lock();
      try {
        Set<Integer> itemIds = null;
        // XXX: should we be in a txn and using getOperationConnection() instead?
        DbConnection conn = DbPool.getConnection(mbox);
        try {
          itemIds = DbMailItem.getIds(mbox, conn, params, true);
        } finally {
          conn.closeQuietly();
        }

        if (itemIds.isEmpty()) {
          break;
        }

          numDeleted += deleteFromDumpster(octxt, Ints.toArray(itemIds));
      } finally {
        mbox.lock.release();
      }
    }
    return numDeleted;
  }

  private int purgeDumpster(long olderThanMillis, int maxItems) throws ServiceException {
    QueryParams params = new QueryParams();
    params.setChangeDateBefore((int) (olderThanMillis / 1000)).setRowLimit(maxItems);

    Set<Integer> itemIds = DbMailItem.getIds(mbox, mbox.getOperationConnection(), params, true);
    if (!itemIds.isEmpty()) {
        return deleteFromDumpster(Ints.toArray(itemIds));
    } else {
      return 0;
    }
  }

  /**
   * Purges messages in system folders based on user- and admin-level purge settings on the account.
   * Returns {@code true} if all messages that meet the purge criteria were purged, {@code false} if
   * the number of messages to purge in any folder exceeded {@code maxItemsPerFolder}.
   */
  public boolean purgeMessages(OperationContext octxt) throws ServiceException {
    Account acct = mbox.getAccount();
    int maxItemsPerFolder = Provisioning.getInstance().getLocalServer().getMailPurgeBatchSize();
    if (ZimbraLog.purge.isDebugEnabled()) {
      ZimbraLog.purge.debug(
          "System retention policy: Trash=%s, Junk=%s, All messages=%s, Dumpster=%s",
          acct.getMailTrashLifetimeAsString(),
          acct.getMailSpamLifetimeAsString(),
          acct.getMailMessageLifetimeAsString(),
          acct.getMailDumpsterLifetimeAsString());
      ZimbraLog.purge.debug(
          "User-specified retention policy: Inbox read=%s, Inbox unread=%s, Sent=%s, Junk=%s,"
              + " Trash=%s, Versions=%s, VersionsEnabled=%s",
          acct.getPrefInboxReadLifetimeAsString(),
          acct.getPrefInboxUnreadLifetimeAsString(),
          acct.getPrefSentLifetimeAsString(),
          acct.getPrefJunkLifetimeAsString(),
          acct.getPrefTrashLifetimeAsString(),
          acct.getFileVersionLifetimeAsString(),
          acct.isFileVersioningEnabled());
    }

    long globalTimeout = acct.getMailMessageLifetime();
    long systemTrashTimeout = acct.getMailTrashLifetime();
    long systemJunkTimeout = acct.getMailSpamLifetime();
    boolean dumpsterPurgeEnabled = acct.isDumpsterPurgeEnabled();
    long systemDumpsterTimeoutMillis = dumpsterPurgeEnabled ? acct.getMailDumpsterLifetime() : 0;

    long userInboxReadTimeout = acct.getPrefInboxReadLifetime();
    long userInboxUnreadTimeout = acct.getPrefInboxUnreadLifetime();
    long userTrashTimeout = acct.getPrefTrashLifetime();
    long userJunkTimeout = acct.getPrefJunkLifetime();
    long userSentTimeout = acct.getPrefSentLifetime();

    long trashTimeout = pickTimeout(systemTrashTimeout, userTrashTimeout);
    long spamTimeout = pickTimeout(systemJunkTimeout, userJunkTimeout);

    boolean userFileVersioningEnabled = acct.isFileVersioningEnabled();
    long userFileVersionLifeTime = acct.getFileVersionLifetime();

    if (globalTimeout <= 0
        && trashTimeout <= 0
        && spamTimeout <= 0
        && userInboxReadTimeout <= 0
        && userInboxUnreadTimeout <= 0
        && userSentTimeout <= 0
        && systemDumpsterTimeoutMillis <= 0
        && (!userFileVersioningEnabled || userFileVersionLifeTime <= 0)) {
      ZimbraLog.purge.debug("Retention policy does not require purge.");
      return true;
    }

    ZimbraLog.purge.info("Purging messages.");

    // sanity-check the really dangerous value...
    if (globalTimeout > 0 && globalTimeout < Constants.MILLIS_PER_MONTH) {
      // this min is also used by POP3 EXPIRE command. update Pop3Handler.MIN_EPXIRE_DAYS if it
      // changes.
      ZimbraLog.purge.warn("global message timeout < 1 month; defaulting to 31 days");
      globalTimeout = Constants.MILLIS_PER_MONTH;
    }

    // call to purge expired messages with IMAP \Deleted flag
    // for expiration check, used zimbraMailTrashLifetime
    new MailboxImap(mbox).purgeExpiredIMAPDeletedMessages(trashTimeout);

    PurgeOldMessages redoRecorder = new PurgeOldMessages(mbox.getId());

    boolean success = false;
    try {
      mbox.beginTransaction("purgeMessages", octxt, redoRecorder);

      // get the folders we're going to be purging
      Folder trash = new MailboxFolders(mbox).getFolderById(Mailbox.ID_FOLDER_TRASH);
      Folder spam = new MailboxFolders(mbox).getFolderById(Mailbox.ID_FOLDER_SPAM);
      Folder sent = new MailboxFolders(mbox).getFolderById(Mailbox.ID_FOLDER_SENT);
      Folder inbox = new MailboxFolders(mbox).getFolderById(Mailbox.ID_FOLDER_INBOX);

      boolean purgedAll = true;

      if (globalTimeout > 0) {
        int numPurged =
            Folder.purgeMessages(
                mbox,
                null,
                mbox.getOperationTimestampMillis() - globalTimeout,
                null,
                false,
                false,
                maxItemsPerFolder);
        ZimbraLog.purge.debug("Purged %d messages from All Folders", numPurged);
        purgedAll = updatePurgedAll(purgedAll, numPurged, maxItemsPerFolder);
      }
      if (trashTimeout > 0) {
        boolean useChangeDate =
            acct.getBooleanAttr(Provisioning.A_zimbraMailPurgeUseChangeDateForTrash, true);
        int numPurged =
            Folder.purgeMessages(
                mbox,
                trash,
                mbox.getOperationTimestampMillis() - trashTimeout,
                null,
                useChangeDate,
                true,
                maxItemsPerFolder);
        ZimbraLog.purge.debug("Purged %d messages from Trash", numPurged);
        purgedAll = updatePurgedAll(purgedAll, numPurged, maxItemsPerFolder);
      }
      if (spamTimeout > 0) {
        boolean useChangeDate = acct.isMailPurgeUseChangeDateForSpam();
        int numPurged =
            Folder.purgeMessages(
                mbox,
                spam,
                mbox.getOperationTimestampMillis() - spamTimeout,
                null,
                useChangeDate,
                false,
                maxItemsPerFolder);
        purgedAll = updatePurgedAll(purgedAll, numPurged, maxItemsPerFolder);
        ZimbraLog.purge.debug("Purged %d messages from Spam", numPurged);
      }
      if (userInboxReadTimeout > 0) {
        int numPurged =
            Folder.purgeMessages(
                mbox,
                inbox,
                mbox.getOperationTimestampMillis() - userInboxReadTimeout,
                false,
                false,
                false,
                maxItemsPerFolder);
        purgedAll = updatePurgedAll(purgedAll, numPurged, maxItemsPerFolder);
        ZimbraLog.purge.debug("Purged %d read messages from Inbox", numPurged);
      }
      if (userInboxUnreadTimeout > 0) {
        int numPurged =
            Folder.purgeMessages(
                mbox,
                inbox,
                mbox.getOperationTimestampMillis() - userInboxUnreadTimeout,
                true,
                false,
                false,
                maxItemsPerFolder);
        purgedAll = updatePurgedAll(purgedAll, numPurged, maxItemsPerFolder);
        ZimbraLog.purge.debug("Purged %d unread messages from Inbox", numPurged);
      }
      if (userSentTimeout > 0) {
        int numPurged =
            Folder.purgeMessages(
                mbox,
                sent,
                mbox.getOperationTimestampMillis() - userSentTimeout,
                null,
                false,
                false,
                maxItemsPerFolder);
        purgedAll = updatePurgedAll(purgedAll, numPurged, maxItemsPerFolder);
        ZimbraLog.purge.debug("Purged %d messages from Sent", numPurged);
      }
      if (systemDumpsterTimeoutMillis > 0) {
        int numPurged =
            purgeDumpster(
                mbox.getOperationTimestampMillis() - systemDumpsterTimeoutMillis, maxItemsPerFolder);
        ZimbraLog.purge.debug("Purged %d messages from Dumpster", numPurged);
        purgedAll = updatePurgedAll(purgedAll, numPurged, maxItemsPerFolder);
      }

      // Process any folders that have retention policy set.
      for (Folder folder : new MailboxFolders(mbox).getFolderList(octxt, SortBy.NONE)) {
        RetentionPolicy rp =
            RetentionPolicyManager.getInstance()
                .getCompleteRetentionPolicy(acct, folder.getRetentionPolicy());
        for (Policy policy : rp.getPurgePolicy()) {
          long folderLifetime;

          try {
            folderLifetime = DateUtil.getTimeInterval(policy.getLifetime());
          } catch (ServiceException e) {
            ZimbraLog.purge.error("Invalid purge lifetime set for folder %s.", folder.getPath(), e);
            continue;
          }

          long folderTimeout = mbox.getOperationTimestampMillis() - folderLifetime;
          int numPurged =
              Folder.purgeMessages(
                  mbox, folder, folderTimeout, null, false, false, maxItemsPerFolder);
          purgedAll = updatePurgedAll(purgedAll, numPurged, maxItemsPerFolder);
        }
      }

      // Process any tags that have retention policy set.
      for (Tag tag : new MailboxTags(mbox).getTagList(octxt)) {
        RetentionPolicy rp =
            RetentionPolicyManager.getInstance()
                .getCompleteRetentionPolicy(acct, tag.getRetentionPolicy());
        for (Policy policy : rp.getPurgePolicy()) {
          long tagLifetime;
          try {
            tagLifetime = DateUtil.getTimeInterval(policy.getLifetime());
          } catch (ServiceException e) {
            ZimbraLog.purge.error("Invalid purge lifetime set for tag %s.", tag.getName(), e);
            continue;
          }

          long tagTimeout = mbox.getOperationTimestampMillis() - tagLifetime;
          PendingDelete info =
              DbTag.getLeafNodes(mbox, tag, (int) (tagTimeout / 1000), maxItemsPerFolder);
          MailItem.delete(mbox, info, null, false, false);
          List<Integer> ids = info.itemIds.getIds(MailItem.Type.MESSAGE);
          int numPurged = (ids == null ? 0 : ids.size());
          purgedAll = updatePurgedAll(purgedAll, numPurged, maxItemsPerFolder);
        }
      }

      // deletes have already been collected, so fetch the tombstones and write once
      TypedIdList tombstones = mbox.collectPendingTombstones();
      if (tombstones != null && !tombstones.isEmpty()) {
        Mailbox.TOMBSTONE_REPOSITORY.writeTombstones(mbox, tombstones);
      }

      if (Threader.isHashPurgeAllowed(acct)) {
        int convTimeoutSecs =
            (int) (LC.conversation_max_age_ms.longValue() / Constants.MILLIS_PER_SECOND);
        Mailbox.CONVERSATION_REPOSITORY.closeOldConversations(mbox, mbox.getOperationTimestamp() - convTimeoutSecs);
      }

      if (mbox.isTrackingSync()) {
        int tombstoneTimeoutSecs =
            (int) (LC.tombstone_max_age_ms.longValue() / Constants.MILLIS_PER_SECOND);
        int largestTrimmed =
            Mailbox.TOMBSTONE_REPOSITORY.purgeTombstones(mbox, mbox.getOperationTimestamp() - tombstoneTimeoutSecs);
        if (largestTrimmed > mbox.getSyncCutoff()) {
          mbox.currentChange().sync = largestTrimmed;
          DbMailbox.setSyncCutoff(mbox, mbox.currentChange().sync);
        }
      }

      // record the purge time.
      if (purgedAll) {
        DbMailbox.updateLastPurgeAt(mbox, System.currentTimeMillis());
      }

      success = true;
      ZimbraLog.purge.debug("purgedAll=%b", purgedAll);
      return purgedAll;
    } finally {
      mbox.endTransaction(success);
    }
  }

  private boolean updatePurgedAll(boolean purgedAll, int numDeleted, Integer maxItems) {
    return purgedAll && (maxItems == null || numDeleted < maxItems);
  }

  /**
   * Returns the smaller non-zero value, or <tt>0</tt> if both <tt>t1</tt> and <tt>t2</tt> are
   * <tt>0</tt>.
   */
  private long pickTimeout(long t1, long t2) {
    if (t1 == 0) {
      return t2;
    }
    if (t2 == 0) {
      return t1;
    }
    return Math.min(t1, t2);
  }
}
