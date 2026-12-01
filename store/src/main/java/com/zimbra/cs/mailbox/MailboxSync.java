// SPDX-FileCopyrightText: 2022 Synacor, Inc.
// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.cs.mailbox;

import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.Pair;
import com.zimbra.common.util.SetUtil;
import com.zimbra.cs.db.DbMailItem;
import com.zimbra.cs.db.DbMailbox;
import com.zimbra.cs.mailbox.MailItem.Type;
import com.zimbra.cs.mailbox.util.TypedIdList;
import com.zimbra.cs.redolog.op.SetActiveSyncDisabled;
import com.zimbra.cs.redolog.op.SetSubscriptionData;
import com.zimbra.cs.redolog.op.TrackSync;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class MailboxSync {

  private final Mailbox mbox;

  public MailboxSync(Mailbox mbox) {
    this.mbox = mbox;
  }

  public void beginTrackingSync() throws ServiceException {
    mbox.lock.lock(false);
    try {
      if (mbox.isTrackingSync()) {
        return;
      }
    } finally {
      mbox.lock.release();
    }
    mbox.lock.lock();
    try {
      if (mbox.isTrackingSync()) {
        return;
      }
      TrackSync redoRecorder = new TrackSync(mbox.getId());
      boolean success = false;
      try {
        mbox.beginTransaction("beginTrackingSync", null, redoRecorder);
        mbox.currentChange().sync = mbox.getLastChangeID();
        DbMailbox.startTrackingSync(mbox);
        success = true;
      } finally {
        mbox.endTransaction(success);
      }
    } finally {
      mbox.lock.release();
    }
  }

  public TypedIdList getTombstones(int lastSync, boolean equalModSeq) throws ServiceException {
    mbox.lock.lock(false);
    try {
      if (!mbox.isTrackingSync()) {
        throw ServiceException.FAILURE("not tracking sync", null);
      } else if (lastSync < mbox.getSyncCutoff()) {
        throw MailServiceException.TOMBSTONES_EXPIRED();
      }

      boolean success = false;
      try {
        mbox.beginReadTransaction("getTombstones", null);
        TypedIdList tombstones = Mailbox.TOMBSTONE_REPOSITORY.readTombstones(mbox, lastSync, equalModSeq);
        success = true;
        return tombstones;
      } finally {
        mbox.endTransaction(success);
      }
    } finally {
      mbox.lock.release();
    }
  }

  public TypedIdList getTombstones(int lastSync) throws ServiceException {
    return getTombstones(lastSync, Boolean.FALSE);
  }

  public List<Folder> getModifiedFolders(final int lastSync) throws ServiceException {
    return getModifiedFolders(lastSync, MailItem.Type.UNKNOWN);
  }

  public List<Folder> getModifiedFolders(final int lastSync, final MailItem.Type type)
      throws ServiceException {
    mbox.lock.lock(false);
    try {
      if (lastSync >= mbox.getLastChangeID()) {
        return Collections.emptyList();
      }

      List<Folder> modified = new ArrayList<>();
      boolean success = false;
      try {
        mbox.beginReadTransaction("getModifiedFolders", null);
        for (Folder subfolder : new MailboxFolders(mbox).getFolderById(Mailbox.ID_FOLDER_ROOT).getSubfolderHierarchy()) {
          if (type == MailItem.Type.UNKNOWN || subfolder.getType() == type) {
            if (subfolder.getModifiedSequence() > lastSync) {
              modified.add(subfolder);
            }
          }
        }
        success = true;
        return modified;
      } finally {
        mbox.endTransaction(success);
      }
    } finally {
      mbox.lock.release();
    }
  }

  public List<Tag> getModifiedTags(OperationContext octxt, int lastSync) throws ServiceException {
    mbox.lock.lock(false);
    try {
      if (lastSync >= mbox.getLastChangeID()) {
        return Collections.emptyList();
      }
      List<Tag> modified = new ArrayList<>();
      boolean success = false;
      try {
        mbox.beginReadTransaction("getModifiedTags", octxt);
        if (mbox.hasFullAccess()) {
          for (Map.Entry<Object, Tag> entry : mbox.mTagCache.entrySet()) {
            if (entry.getKey() instanceof String) {
              Tag tag = entry.getValue();
              if (tag.isListed() && tag.getModifiedSequence() > lastSync) {
                modified.add(tag);
              }
            }
          }
        }
        success = true;
        return modified;
      } finally {
        mbox.endTransaction(success);
      }
    } finally {
      mbox.lock.release();
    }
  }

  /**
   * Returns the IDs of all items of the given type modified since a given change number. Will not
   * return modified folders or tags; for these you need to call {@link #getModifiedFolders(long,
   * byte)} or {@link #getModifiedTags(OperationContext, long)}. Modified items not visible to the
   * caller (i.e. the caller lacks {@link ACL#RIGHT_READ}) are returned in a separate Integer List
   * in the returned Pair. When <tt>type</tt> is {@link MailItem#TYPE_UNKNOWN}, all modified non-
   * tag, non-folders are returned.
   *
   * @param octxt The context for this request (e.g. auth user id).
   * @param lastSync We return items with change ID larger than this value.
   * @param type The type of MailItems to return.
   * @return A {@link Pair} containing:
   *     <ul>
   *       <li>a List of the IDs of all caller-visible MailItems of the given type modified since
   *           the checkpoint, and
   *       <li>a List of the IDs of all items of the given type modified since the checkpoint but
   *           not currently visible to the caller
   *     </ul>
   */
  public Pair<List<Integer>, TypedIdList> getModifiedItems(
      OperationContext octxt, int lastSync, MailItem.Type type) throws ServiceException {
    return getModifiedItems(octxt, lastSync, type, null);
  }

  public Pair<List<Integer>, TypedIdList> getModifiedItems(
      OperationContext octxt, int lastSync, MailItem.Type type, Set<Integer> folderIds)
      throws ServiceException {
    return getModifiedItems(octxt, lastSync, 0, type, folderIds, -1);
  }

  public Pair<List<Integer>, TypedIdList> getModifiedItems(
      OperationContext octxt,
      int lastSync,
      int sinceDate,
      MailItem.Type type,
      Set<Integer> folderIds,
      int lastDeleteSync)
      throws ServiceException {
    return getModifiedItems(octxt, lastSync, sinceDate, type, folderIds, lastDeleteSync, 0);
  }

  /**
   * Returns all of the modified items since a given change number, newly added or modified items
   * within given folderIds will be returned as the First field of Pair. Be noted that deleted items
   * within folderIds as well as items that have been altered outside of given folderIds will be
   * returned as "deleted" (second part of Pair) in order to handle item moves
   *
   * @param octxt The context for this request.
   * @param lastSync We return items with change ID larger than this value.
   * @param sinceDate We return items with date larger than this value.
   * @param type The type of MailItems to return.
   * @param folderIds folders from which add/change items are returned
   * @params limit We limit the number rows returned by the limit value
   * @return
   * @throws ServiceException
   */
  public Pair<List<Integer>, TypedIdList> getModifiedItems(
      OperationContext octxt,
      int lastSync,
      int sinceDate,
      MailItem.Type type,
      Set<Integer> folderIds,
      int lastDeleteSync,
      int limit)
      throws ServiceException {
    mbox.lock.lock(false);
    try {
      if (lastSync >= mbox.getLastChangeID()) {
        return new Pair<>(Collections.<Integer>emptyList(), new TypedIdList());
      }
      boolean success = false;
      try {
        mbox.beginReadTransaction("getModifiedItems", octxt);

        Set<Integer> visible = Folder.toId(mbox.getAccessibleFolders(ACL.RIGHT_READ));
        if (folderIds == null) {
          folderIds = visible;
        } else if (visible != null) {
          folderIds = SetUtil.intersect(folderIds, visible);
        }
        Pair<List<Integer>, TypedIdList> dataList =
            DbMailItem.getModifiedItems(
                mbox, type, lastSync, sinceDate, folderIds, lastDeleteSync, limit);
        success = true;
        return dataList;
      } finally {
        mbox.endTransaction(success);
      }
    } finally {
      mbox.lock.release();
    }
  }

  /**
   * Returns count of the modified items since a given change number
   *
   * @param octxt The context for this request.
   * @param lastSync We return items with change ID larger than this value.
   * @param sinceDate We return items with date larger than this value.
   * @param type The type of MailItems to return.
   * @param folderIds folders from which add/change items are returned
   * @return
   * @throws ServiceException
   */
  public int getModifiedItemsCount(
      OperationContext octxt,
      int lastSync,
      int sinceDate,
      MailItem.Type type,
      Set<Integer> folderIds)
      throws ServiceException {
    mbox.lock.lock(false);
    try {
      if (lastSync >= mbox.getLastChangeID()) {
        return 0;
      }
      boolean success = false;
      try {
        mbox.beginReadTransaction("getModifiedItems", octxt);

        Set<Integer> visible = Folder.toId(mbox.getAccessibleFolders(ACL.RIGHT_READ));
        if (folderIds == null) {
          folderIds = visible;
        } else if (visible != null) {
          folderIds = SetUtil.intersect(folderIds, visible);
        }
        int count = DbMailItem.getModifiedItemsCount(mbox, type, lastSync, sinceDate, folderIds);
        success = true;
        return count;
      } finally {
        mbox.endTransaction(success);
      }
    } finally {
      mbox.lock.release();
    }
  }

  public void setSyncDate(OperationContext octxt, int folderId, long date) throws ServiceException {
    SetSubscriptionData redoRecorder = new SetSubscriptionData(mbox.getId(), folderId, date, null);

    boolean success = false;
    try {
      mbox.beginTransaction("setSyncDate", octxt, redoRecorder);
      new MailboxFolders(mbox).getFolderById(folderId).setSyncDate(date);
      success = true;
    } finally {
      mbox.endTransaction(success);
    }
  }

  public void setActiveSyncDisabled(OperationContext octxt, int folderId, boolean disableActiveSync)
      throws ServiceException {
    SetActiveSyncDisabled redoRecorder =
        new SetActiveSyncDisabled(mbox.getId(), folderId, disableActiveSync);

    boolean success = false;
    try {
      mbox.beginTransaction("setActiveSyncDisabled", octxt, redoRecorder);
      new MailboxFolders(mbox).getFolderById(folderId).setActiveSyncDisabled(disableActiveSync);
      success = true;
    } finally {
      mbox.endTransaction(success);
    }
  }

  public TypedIdList listItemsForSync(
      OperationContext octxt, int folderId, MailItem.Type type, long messageSyncStart)
      throws ServiceException {
    if (folderId == Mailbox.ID_AUTO_INCREMENT) {
      return new TypedIdList();
    }

    boolean success = false;
    try {
      mbox.beginTransaction("listMessageItemsforgivenDate", octxt);

      // if they specified a folder, make sure it actually exists
      Folder folder = new MailboxFolders(mbox).getFolderById(folderId);
      TypedIdList ids = DbMailItem.listItems(folder, messageSyncStart, type, true, false);
      success = true;
      return ids;
    } finally {
      mbox.endTransaction(success);
    }
  }

  public TypedIdList listConvItemsForSync(
      OperationContext octxt, int folderId, long messageSyncStart)
      throws ServiceException {
		if (folderId == Mailbox.ID_AUTO_INCREMENT) {
      return new TypedIdList();
    }

    boolean success = false;
    try {
      mbox.beginTransaction("listMessageItemsforgivenDate", octxt);

      // if they specified a folder, make sure it actually exists
      Folder folder = new MailboxFolders(mbox).getFolderById(folderId);
      TypedIdList ids = Mailbox.CONVERSATION_REPOSITORY.listConvItems(folder, messageSyncStart, true, false);
      success = true;
      return ids;
    } finally {
      mbox.endTransaction(success);
    }
  }
}
