// SPDX-FileCopyrightText: 2022 Synacor, Inc.
// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.cs.mailbox;

import com.google.common.base.Strings;
import com.google.common.collect.Lists;
import com.google.common.primitives.Ints;
import com.zimbra.common.mailbox.Color;
import com.zimbra.common.mailbox.ItemIdentifier;
import com.zimbra.common.mailbox.MailItemType;
import com.zimbra.common.mailbox.MailboxItemStore;
import com.zimbra.common.mailbox.OpContext;
import com.zimbra.common.mailbox.ZimbraMailItem;
import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.StringUtil;
import com.zimbra.common.util.UUIDUtil;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.db.DbMailItem;
import com.zimbra.cs.index.BrowseTerm;
import com.zimbra.cs.index.DomainBrowseTerm;
import com.zimbra.cs.index.LuceneFields;
import com.zimbra.cs.index.SortBy;
import com.zimbra.cs.mailbox.MailItem.CustomMetadata;
import com.zimbra.cs.mailbox.MailItem.TargetConstraint;
import com.zimbra.cs.mailbox.MailItem.Type;
import com.zimbra.cs.mailbox.MailServiceException.NoSuchItemException;
import com.zimbra.cs.mailbox.Mailbox.BrowseBy;
import com.zimbra.cs.mailbox.util.TypedIdList;
import com.zimbra.cs.redolog.op.ColorItem;
import com.zimbra.cs.redolog.op.CopyItem;
import com.zimbra.cs.redolog.op.DateItem;
import com.zimbra.cs.redolog.op.DeleteItem;
import com.zimbra.cs.redolog.op.LockItem;
import com.zimbra.cs.redolog.op.MoveItem;
import com.zimbra.cs.redolog.op.RenameItem;
import com.zimbra.cs.redolog.op.RenameItemPath;
import com.zimbra.cs.redolog.op.SetCustomData;
import com.zimbra.cs.redolog.op.UnlockItem;
import com.zimbra.cs.service.mail.CopyActionResult;
import com.zimbra.cs.service.mail.ItemActionHelper;
import com.zimbra.cs.service.util.ItemId;
import com.zimbra.cs.service.util.SpamHandler.SpamReport;
import com.zimbra.cs.service.util.SpamHandler;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public class MailboxItems implements MailboxItemStore {

  private final Mailbox mbox;

  public MailboxItems(Mailbox mbox) {
    this.mbox = mbox;
  }

  /**
   * @return the item with the specified ID.
   * @throws NoSuchItemException if the item does not exist
   */
  @Override
  public ZimbraMailItem getItemById(OpContext octxt, ItemIdentifier id, MailItemType type)
      throws ServiceException {
    return mbox.getItemById(
        OperationContext.asOperationContext(octxt), id.id, MailItem.Type.fromCommon(type));
  }

  /**
   * @returns MailItems with the specified ids.
   * @throws NoSuchItemException if any item does not exist
   */
  @Override
  public List<ZimbraMailItem> getItemsById(OpContext octxt, Collection<ItemIdentifier> ids)
      throws ServiceException {
    List<Integer> idInts = Lists.newArrayListWithCapacity(ids.size());
    for (ItemIdentifier iid : ids) {
      idInts.add(iid.id);
    }
    MailItem[] mitms =
        mbox.getItemById(OperationContext.asOperationContext(octxt), idInts, MailItem.Type.UNKNOWN);
    if (null == mitms || (mitms.length == 0)) {
      return Collections.emptyList();
    }
    return Lists.newArrayList(mitms);
  }

  /**
   * Delete <tt>MailItem</tt>s with given ids. If there is no <tt>MailItem</tt> for a given id, that
   * id is ignored.
   *
   * @param octxt operation context or {@code null}
   * @param itemIds item ids
   * @param nonExistingItems If not null, This gets populated with the item IDs of nonExisting items
   */
  @Override
  public void delete(OpContext octxt, List<Integer> itemIds, List<Integer> nonExistingItems)
      throws ServiceException {
    delete(
        (OperationContext) octxt,
        Ints.toArray(itemIds),
        MailItem.Type.UNKNOWN,
        null,
        nonExistingItems);
  }

  /**
   * Copies the items identified in {@link idlist} to folder {@link targetFolder}
   *
   * @param idlist - list of item ids for items to copy
   * @param targetFolder - Destination folder
   * @return The item IDs of the created items - these may be full item IDs in the case of remote
   *     folders
   */
  @Override
  public List<String> copyItemAction(
      OpContext ctxt, ItemIdentifier targetFolder, List<ItemIdentifier> idlist)
      throws ServiceException {
    if ((idlist == null) || idlist.isEmpty()) {
      return Collections.emptyList();
    }
    List<Integer> ids = Lists.newArrayListWithExpectedSize(idlist.size());
    for (ItemIdentifier ident : idlist) {
      if (new MailboxItems(mbox).referencesOtherMailbox(ident)) {
        // Mailbox doesn't support copying from another mailbox because ItemActionHelper
        // only supports a list of int ids.  This isn't a problem for local IMAP because
        // requests are proxied to the selected folder's owner.
        throw ServiceException.FAILURE("Unexpected attempt to copy item from mountpoint", null);
      }
      ids.add(ident.id);
    }
    ItemActionHelper op =
        ItemActionHelper.COPY(
            (OperationContext) ctxt,
            mbox,
            null,
            ids,
            MailItem.Type.UNKNOWN,
            null,
            new ItemId(targetFolder));
    CopyActionResult caResult = (CopyActionResult) op.getResult();
    return caResult.getCreatedIds();
  }

  /**
   * Returns the <tt>MailItem</tt> with the specified UUID.
   *
   * @throws NoSuchItemException if the item does not exist
   */
  public MailItem getItemByUuid(OperationContext octxt, String uuid, MailItem.Type type)
      throws ServiceException {
    boolean success = false;
    try {
      // tag/folder caches are populated in beginTransaction...
      mbox.beginReadTransaction("getItemByUuid", octxt);
      MailItem item = mbox.checkAccess(getItemByUuid(uuid, type));
      success = true;
      return item;
    } finally {
      mbox.endTransaction(success);
    }
  }

  /**
   * Returns a current or past revision of an item. Item version numbers are 1-based and incremented
   * each time the "content" of the item changes (e.g. editing a draft, modifying a contact's
   * fields). If the requested revision does not exist, either because the version number is out of
   * range or because the requested revision has not been retained, returns <tt>null</tt>.
   */
  public MailItem getItemRevision(OperationContext octxt, int id, MailItem.Type type, int version)
      throws ServiceException {
    boolean success = false;
    try {
      mbox.beginTransaction("getItemRevision", octxt);
      MailItem item = mbox.checkAccess(mbox.getItemById(id, type));
      MailItem revision = revisionOf(item, version);
      success = true;
      return revision;
    } finally {
      mbox.endTransaction(success);
    }
  }

  public MailItem getDumpsterItemRevision(
      OperationContext octxt, int id, MailItem.Type type, int version) throws ServiceException {
    boolean success = false;
    try {
      mbox.beginTransaction("getItemRevision", octxt);
      MailItem item = mbox.checkAccess(mbox.getDumpsterItemById(id, type));
      MailItem revision = revisionOf(item, version);
      success = true;
      return revision;
    } finally {
      mbox.endTransaction(success);
    }
  }

  private static MailItem revisionOf(MailItem item, int version) throws ServiceException {
    return item instanceof Appointment
        ? ((Appointment) item).getRevision(version)
        : (item.getVersion() == version ? item : null);
  }

  /**
   * Returns a {@link List} containing all available revisions of an item, both current and past.
   * These revisions are returned in increasing order of their 1-based "version", with the current
   * revision always present and listed last.
   */
  @SuppressWarnings("unchecked")
  public <T extends MailItem> List<T> getAllRevisions(
      OperationContext octxt, int id, MailItem.Type type) throws ServiceException {
    boolean success = false;
    try {
      mbox.beginTransaction("getAllRevisions", octxt);
      T item = (T) mbox.checkAccess(mbox.getItemById(id, type));
      List<T> result = withPreviousRevisions(item);
      success = true;
      return result;
    } finally {
      mbox.endTransaction(success);
    }
  }

  @SuppressWarnings("unchecked")
  public <T extends MailItem> List<T> getDumpsterAllRevisions(
      OperationContext octxt, int id, MailItem.Type type) throws ServiceException {
    boolean success = false;
    try {
      mbox.beginTransaction("getAllRevisions", octxt);
      T item = (T) mbox.checkAccess(mbox.getDumpsterItemById(id, type));
      List<T> result = withPreviousRevisions(item);
      success = true;
      return result;
    } finally {
      mbox.endTransaction(success);
    }
  }

  @SuppressWarnings("unchecked")
  private static <T extends MailItem> List<T> withPreviousRevisions(T item)
      throws ServiceException {
    List<MailItem> previousRevisions =
        item instanceof Appointment
            ? ((Appointment) item).loadCalendarItemRevisions()
            : new ArrayList<>();
    List<T> result = new ArrayList<>(previousRevisions.size());
    for (MailItem rev : previousRevisions) {
      result.add((T) rev);
    }
    result.add(item);
    return result;
  }

  /**
   * Fetches an item by path relative to {@link #ID_FOLDER_USER_ROOT}.
   *
   * @see #getItemByPath(OperationContext, String, int)
   */
  public MailItem getItemByPath(OperationContext octxt, String path) throws ServiceException {
    return getItemByPath(octxt, path, Mailbox.ID_FOLDER_USER_ROOT);
  }

  /**
   * Fetches an item by path. If the path begins with <tt>/</tt>, it's considered an absolute path
   * relative to {@link #ID_FOLDER_USER_ROOT}. If it doesn't, it's computed relative to the
   * passed-in folder ID.
   *
   * <p>This can return anything with a name; at present, that is limited to {@link Folder}s, {@link
   * Tag}s.
   */
  public MailItem getItemByPath(OperationContext octxt, String name, int folderId)
      throws ServiceException {
    if (name != null) {
      while (name.startsWith("/")) {
        folderId = Mailbox.ID_FOLDER_USER_ROOT;
        name = name.substring(1);
      }
      while (name.endsWith("/")) {
        name = name.substring(0, name.length() - 1);
      }
    }
    if (Strings.isNullOrEmpty(name)) {
      return new MailboxFolders(mbox).getFolderById(octxt, folderId);
    }
    boolean success = false;
    try {
      // tag/folder caches are populated in beginTransaction...
      mbox.beginTransaction("getItemByPath", octxt);

      Folder parent = (Folder) mbox.getItemById(folderId, MailItem.Type.FOLDER);

      int slash = name.lastIndexOf('/');
      if (slash != -1) {
        for (String segment : name.substring(0, slash).split("/")) {
          if ((parent = parent.findSubfolder(segment)) == null) {
            throw MailServiceException.NO_SUCH_FOLDER(name);
          }
        }
        name = name.substring(slash + 1);
      }

      MailItem item;
      if (folderId == Mailbox.ID_FOLDER_TAGS) {
        item = new MailboxTags(mbox).getTagByName(octxt, name);
      } else {
        // check for the specified item -- folder
        item = parent.findSubfolder(name);
      }
      // make sure the item is visible to the requester
      if (mbox.checkAccess(item) == null) {
        throw MailServiceException.NO_SUCH_ITEM(name);
      }
      success = true;
      return item;
    } finally {
      mbox.endTransaction(success);
    }
  }

  /** Returns all the MailItems of a given type, optionally in a specified folder */
  public List<MailItem> getItemList(OperationContext octxt, MailItem.Type type)
      throws ServiceException {
    return getItemList(octxt, type, -1);
  }

  public List<MailItem> getItemList(OperationContext octxt, MailItem.Type type, int folderId)
      throws ServiceException {
    return getItemList(octxt, type, folderId, SortBy.NONE);
  }

  public List<MailItem> getItemList(
      OperationContext octxt, MailItem.Type type, int folderId, SortBy sort)
      throws ServiceException {
    List<MailItem> result;
    boolean success = false;

    if (type == MailItem.Type.UNKNOWN) {
      return Collections.emptyList();
    }
    try {
      // tag/folder caches are populated in beginTransaction...
      mbox.beginReadTransaction("getItemList", octxt);

      Folder folder = folderId == -1 ? null : new MailboxFolders(mbox).getFolderById(folderId);
      if (folder == null) {
        if (!mbox.hasFullAccess()) {
          throw ServiceException.PERM_DENIED("you do not have sufficient permissions");
        }
      } else {
        if (!folder.canAccess(
            ACL.RIGHT_READ, mbox.getAuthenticatedAccount(), mbox.isUsingAdminPrivileges())) {
          throw ServiceException.PERM_DENIED("you do not have sufficient permissions");
        }
      }

      switch (type) {
        case FOLDER:
        case SEARCHFOLDER:
        case MOUNTPOINT:
          result = new ArrayList<>(mbox.mFolderCache.size());
          for (Folder subfolder : mbox.mFolderCache.values()) {
            if (subfolder.getType() == type || type == MailItem.Type.FOLDER) {
              if (folder == null || subfolder.getFolderId() == folderId) {
                result.add(subfolder);
              }
            }
          }
          success = true;
          break;
        case TAG:
          if (folderId != -1 && folderId != Mailbox.ID_FOLDER_TAGS) {
            return Collections.emptyList();
          }
          result = new ArrayList<>(mbox.mTagCache.size() / 2);
          for (Map.Entry<Object, Tag> entry : mbox.mTagCache.entrySet()) {
            Tag tag = entry.getValue();
            if (entry.getKey() instanceof String && tag.isListed()) {
              result.add(tag);
            }
          }
          success = true;
          break;
        case FLAG:
          if (folderId != -1 && folderId != Mailbox.ID_FOLDER_TAGS) {
            return Collections.emptyList();
          }
          List<Flag> allFlags = Flag.allOf(mbox);
          result = new ArrayList<>(allFlags.size());
          result.addAll(allFlags);
          success = true;
          break;
        default:
          List<MailItem.UnderlyingData> dataList;
          if (folder != null) {
            dataList = DbMailItem.getByFolder(folder, type, sort);
          } else {
            dataList = DbMailItem.getByType(mbox, type, sort);
          }
          if (dataList == null) {
            return Collections.emptyList();
          }
          result = new ArrayList<>(dataList.size());
          for (MailItem.UnderlyingData data : dataList) {
            if (data != null) {
              result.add(mbox.getItem(data));
            }
          }
          // DbMailItem call handles all sorts except SORT_BY_NAME_NAT
          if (sort.getKey() == SortBy.Key.NAME_NATURAL_ORDER) {
            sort = SortBy.NONE;
          }
          success = true;
          break;
      }
    } finally {
      mbox.endTransaction(success);
    }

    Comparator<MailItem> comp = MailItem.getComparator(sort);
    if (comp != null) {
      result.sort(comp);
    }
    return result;
  }

  /** returns the list of IDs of items of the given type in the given folder. */
  public List<Integer> listItemIds(OperationContext octxt, MailItem.Type type, int folderId)
      throws ServiceException {
    boolean success = false;
    try {
      mbox.beginReadTransaction("listItemIds", octxt);
      Folder folder = new MailboxFolders(mbox).getFolderById(folderId);
      List<Integer> ids = DbMailItem.listByFolder(folder, type, true);
      success = true;
      return ids;
    } finally {
      mbox.endTransaction(success);
    }
  }

  public TypedIdList getItemIds(OperationContext octxt, int folderId) throws ServiceException {
    boolean success = false;
    try {
      mbox.beginReadTransaction("listAllItemIds", octxt);
      Folder folder = new MailboxFolders(mbox).getFolderById(folderId);
      TypedIdList ids = DbMailItem.listByFolder(folder, true);
      success = true;
      return ids;
    } finally {
      mbox.endTransaction(success);
    }
  }

  public Map<String, Integer> getDigestsForItems(
      OperationContext octxt, MailItem.Type type, int folderId) throws ServiceException {
    boolean success = false;
    Map<String, Integer> digestToID = null;
    try {
      mbox.beginReadTransaction("getDigestsForItems", octxt);
      Folder folder = folderId == -1 ? null : new MailboxFolders(mbox).getFolderById(folderId);
      if (folder == null) {
        if (!mbox.hasFullAccess()) {
          throw ServiceException.PERM_DENIED("you do not have sufficient permissions");
        }
      } else {
        if (!folder.canAccess(
            ACL.RIGHT_READ, mbox.getAuthenticatedAccount(), mbox.isUsingAdminPrivileges())) {
          throw ServiceException.PERM_DENIED("you do not have sufficient permissions");
        }
      }
      digestToID = DbMailItem.getDigestsForItems(folder, type);
      success = true;
    } finally {
      mbox.endTransaction(success);
    }

    return digestToID;
  }

  /**
   * Return a list of all the {attachments} or {doamins} or {objects} in this Mailbox, optionally
   * with a prefix string or limited by maximum number.
   *
   * @param max Maximum number of results to return. 0 means "return all results" If more than max
   *     entries exist, only the first max are returned, sorted by frequency.
   */
  public List<BrowseTerm> browse(OperationContext octxt, BrowseBy browseBy, String regex, int max)
      throws IOException, ServiceException {
    boolean success = false;
    try {
      mbox.beginTransaction("browse", octxt);
      if (!mbox.hasFullAccess()) {
        throw ServiceException.PERM_DENIED(
            "you do not have sufficient permissions on this mailbox");
      }
      List<BrowseTerm> result = null;
      switch (browseBy) {
        case attachments:
          result = mbox.index.getAttachmentTypes(regex);
          break;
        case domains:
          Map<String, DomainBrowseTerm> domains = new HashMap<>();
          for (BrowseTerm term : mbox.index.getDomains(LuceneFields.L_H_FROM, regex)) {
            DomainBrowseTerm domain = domains.get(term.getText());
            if (domain == null) {
              domain = new DomainBrowseTerm(term);
              domains.put(term.getText(), domain);
            }
            domain.addField(DomainBrowseTerm.Field.FROM);
          }
          for (BrowseTerm term : mbox.index.getDomains(LuceneFields.L_H_TO, regex)) {
            DomainBrowseTerm domain = domains.get(term.getText());
            if (domain == null) {
              domain = new DomainBrowseTerm(term);
              domains.put(term.getText(), domain);
            }
            domain.addField(DomainBrowseTerm.Field.TO);
          }
          for (BrowseTerm term : mbox.index.getDomains(LuceneFields.L_H_CC, regex)) {
            DomainBrowseTerm domain = domains.get(term.getText());
            if (domain == null) {
              domain = new DomainBrowseTerm(term);
              domains.put(term.getText(), domain);
            }
            domain.addField(DomainBrowseTerm.Field.CC);
          }
          result = new ArrayList<>(domains.values());
          break;
        case objects:
          result = mbox.index.getObjects(regex);
          break;
        default:
          assert false : browseBy;
      }

      result.sort(
          (o1, o2) -> {
            int retVal = o2.getFreq() - o1.getFreq();
            if (retVal == 0) {
              retVal = o1.getText().compareTo(o2.getText());
            }
            return retVal;
          });

      if (max > 0 && result.size() > max) {
        result = result.subList(0, max);
      }

      success = true;
      return result;
    } finally {
      mbox.endTransaction(success);
    }
  }

  public void setColor(OperationContext octxt, int itemId, MailItem.Type type, byte color)
      throws ServiceException {
    setColor(octxt, new int[] {itemId}, type, color);
  }

  public void setColor(OperationContext octxt, int[] itemIds, MailItem.Type type, byte color)
      throws ServiceException {
    setColor(octxt, itemIds, type, new Color(color));
  }

  public void setColor(OperationContext octxt, int[] itemIds, MailItem.Type type, Color color)
      throws ServiceException {
    ColorItem redoRecorder = new ColorItem(mbox.getId(), itemIds, type, color);

    boolean success = false;
    try {
      mbox.beginTransaction("setColor", octxt, redoRecorder);

      MailItem[] items = mbox.getItemById(itemIds, type);
      for (MailItem item : items) {
        if (!mbox.checkItemChangeID(item)) {
          throw MailServiceException.MODIFY_CONFLICT();
        }
      }
      for (MailItem item : items) {
        item.setColor(color);
      }
      success = true;
    } finally {
      mbox.endTransaction(success);
    }
  }

  public void setCustomData(
      OperationContext octxt, int itemId, MailItem.Type type, CustomMetadata custom)
      throws ServiceException {
    String key = custom.getSectionKey();
    if (MetadataCallback.isSectionRegistered(key)) {
      throw ServiceException.PERM_DENIED(
          "custom metadata section '" + key + "' may only be calculated, not set");
    }
    SetCustomData redoRecorder = new SetCustomData(mbox.getId(), itemId, type, custom);

    boolean success = false;
    try {
      mbox.beginTransaction("setCustomData", octxt, redoRecorder);

      MailItem item = mbox.checkAccess(mbox.getItemById(itemId, type));
      if (!mbox.checkItemChangeID(item)) {
        throw MailServiceException.MODIFY_CONFLICT();
      }
      item.setCustomData(custom);
      success = true;
    } finally {
      mbox.endTransaction(success);
    }
  }

  public void setDate(OperationContext octxt, int itemId, MailItem.Type type, long date)
      throws ServiceException {
    DateItem redoRecorder = new DateItem(mbox.getId(), itemId, type, date);

    boolean success = false;
    try {
      mbox.beginTransaction("setDate", octxt, redoRecorder);

      MailItem item = mbox.getItemById(itemId, type);
      if (!mbox.checkItemChangeID(item)) {
        throw MailServiceException.MODIFY_CONFLICT();
      }

      item.setDate(date);
      success = true;
    } finally {
      mbox.endTransaction(success);
    }
  }

  public MailItem copy(OperationContext octxt, int itemId, MailItem.Type type, int folderId)
      throws ServiceException {
    return copy(octxt, new int[] {itemId}, type, folderId).get(0);
  }

  public List<MailItem> copy(
      OperationContext octxt, int[] itemIds, MailItem.Type type, int folderId)
      throws ServiceException {
    CopyItem redoRecorder = new CopyItem(mbox.getId(), type, folderId);
    boolean success = false;
    try {
      mbox.beginTransaction("copy[]", octxt, redoRecorder);
      List<MailItem> result = copyInternal(itemIds, type, folderId, false);
      success = true;
      return result;
    } finally {
      mbox.endTransaction(success);
    }
  }

  List<MailItem> copyInternal(
      int[] itemIds, MailItem.Type type, int folderId, boolean fromDumpster)
      throws ServiceException {
    CopyItem redoRecorder = (CopyItem) mbox.currentChange().getRedoRecorder();
    try {
      if (fromDumpster) {
        Folder trash = new MailboxFolders(mbox).getFolderById(Mailbox.ID_FOLDER_TRASH);
        if (!trash.canAccess(ACL.RIGHT_READ)) {
          throw ServiceException.PERM_DENIED("dumpster access denied");
        }
      }
      CopyItem redoPlayer = (CopyItem) mbox.currentChange().getRedoPlayer();

      List<MailItem> result = new ArrayList<>();

      Folder folder = new MailboxFolders(mbox).getFolderById(folderId);

      MailItem[] items =
          fromDumpster ? mbox.getDumpsterItemById(itemIds, type) : mbox.getItemById(itemIds, type);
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

      for (MailItem item : items) {
        MailItem copy;
        if (item.isQuotaCheckRequired()) {
          mbox.checkSizeChangeOnAddOperation(mbox.getEffectiveSize(item.getSize()));
        }
        if (item instanceof Conversation) {
          // this should be done in Conversation.copy(), but redolog issues make that impossible
          Conversation conv = (Conversation) item;
          List<Message> msgs = new ArrayList<>((int) conv.getSize());
          for (Message original : conv.getMessages()) {
            if (!original.canAccess(ACL.RIGHT_READ)) {
              continue;
            }
            int newId =
                mbox.getNextItemId(
                    redoPlayer == null
                        ? Mailbox.ID_AUTO_INCREMENT
                        : redoPlayer.getDestId(original.getId()));
            String uuid;
            if (redoPlayer != null) {
              uuid = redoPlayer.getDestUuid(original.getId());
            } else if (fromDumpster) {
              // Keep the same uuid if recovering from dumpster.
              uuid = original.getUuid();
            } else {
              uuid = UUIDUtil.generateUUID();
            }
            Message msg = (Message) original.copy(folder, newId, uuid, null);
            msgs.add(msg);
            redoRecorder.setDest(original.getId(), newId, msg.getUuid());
          }
          if (msgs.isEmpty()) {
            throw ServiceException.PERM_DENIED("you do not have sufficient permissions");
          } else if (msgs.size() == 1) {
            copy = msgs.get(0).getParent();
          } else {
            int newId =
                mbox.getNextItemId(
                    redoPlayer == null ? Mailbox.ID_AUTO_INCREMENT : redoPlayer.getDestId(conv.getId()));
            copy = Conversation.create(mbox, newId, msgs.toArray(new Message[0]));
            redoRecorder.setDest(conv.getId(), newId, copy.getUuid());
          }
        } else {
          int newId =
              mbox.getNextItemId(
                  redoPlayer == null ? Mailbox.ID_AUTO_INCREMENT : redoPlayer.getDestId(item.getId()));
          String uuid;
          if (redoPlayer != null) {
            uuid = redoPlayer.getDestUuid(item.getId());
          } else if (fromDumpster) {
            // Keep the same uuid if recovering from dumpster.
            uuid = item.getUuid();
          } else {
            uuid = UUIDUtil.generateUUID();
          }
          int parentId = item.getParentId();
          MailItem parent = null;
          if (parentId > 0) {
            try {
              parent = mbox.getItemById(parentId, MailItem.Type.UNKNOWN);
            } catch (MailServiceException.NoSuchItemException e) {
              // ignore
            }
          }
          copy = item.copy(folder, newId, uuid, parent);
          if (fromDumpster) {
            for (MailItem.UnderlyingData data :
                DbMailItem.getByParent(item, SortBy.DATE_DESC, -1, true)) {
              MailItem child = mbox.getItem(data);
              child.copy(folder, mbox.getNextItemId(Mailbox.ID_AUTO_INCREMENT), child.getUuid(), copy);
            }
          }
          redoRecorder.setDest(item.getId(), newId, copy.getUuid());
        }

        result.add(copy);
      }
      return result;
    } catch (IOException e) {
      throw ServiceException.FAILURE("IOException while copying items", e);
    }
  }

  <T extends MailItem> T trainSpamFilter(
      OperationContext octxt, T item, Folder target, String opDescription) {
    if (mbox.currentChange().getRedoPlayer() != null) { // don't re-train filter
      // on replayed operation
      return item;
    }
    TargetConstraint tcon = mbox.getOperationTargetConstraint();

    try {
      List<? extends MailItem> items =
          item instanceof Conversation
              ? ((Conversation) item).getMessages()
              : Arrays.asList((MailItem) item);
      List<Folder> trashAliases = getTrashAliases(octxt);
      for (MailItem candidate : items) {
        // if it's not a move into or out of Spam, no training is necessary
        //   (moves from Spam to Trash also do not train the filter)
        boolean fromSpam = candidate.inSpam();
        boolean toSpam = target.inSpam();
        if (!fromSpam && !toSpam) {
          continue;
        }
        if (fromSpam && (toSpam || target.inTrash() || inFolder(trashAliases, target))) {
          continue;
        }
        if (!TargetConstraint.checkItem(tcon, item) || !item.canAccess(ACL.RIGHT_READ)) {
          continue;
        }
        try {
          SpamReport report = new SpamReport(toSpam, opDescription, target.getPath());
          Folder source = item.getFolder();
          if (!source.equals(target)) {
            report.setSourceFolderPath(source.getPath());
          }
          SpamHandler.getInstance()
              .handle(octxt, mbox, candidate.getId(), candidate.getType(), report);
        } catch (Exception e) {
          ZimbraLog.mailop.info(
              "could not train spam filter: " + MailItem.getMailopContext(candidate), e);
        }
      }
    } catch (ServiceException e) {
      ZimbraLog.mailop.info("could not train spam filter: " + MailItem.getMailopContext(item), e);
    }

    return item;
  }

  private List<Folder> getTrashAliases(OperationContext octx) throws ServiceException {
    String[] aliases = Provisioning.getInstance().getConfig().getSpamTrashAlias();
    List<Folder> result = new ArrayList<>(aliases.length);
    for (String path : aliases) {
      try {
        result.add(new MailboxFolders(mbox).getFolderByPath(octx, path));
      } catch (ServiceException ignore) { // NO_SUCH_FOLDER
      }
    }
    return result;
  }

  private boolean inFolder(List<Folder> base, Folder target) throws ServiceException {
    for (Folder folder : base) {
      if (folder.getId() == target.getId() || folder.isDescendant(target)) {
        return true;
      }
    }
    return false;
  }

  /**
   * Moves an item from one folder into another in the same Mailbox. The target folder may not be a
   * {@link Mountpoint} or {@link SearchFolder}. To move an item between Mailboxes, you must do the
   * copy by hand, then remove the original.
   *
   * @perms {@link ACL#RIGHT_INSERT} on the target folder, {@link ACL#RIGHT_DELETE} on the source
   *     folder
   * @param octxt The context for this request (e.g. auth user id).
   * @param itemId The ID of the item to move.
   * @param type The type of the item or {@link MailItem.Type#UNKNOWN}.
   * @param targetId The ID of the target folder for the move.
   */
  public void move(OperationContext octxt, int itemId, MailItem.Type type, int targetId)
      throws ServiceException {
    move(octxt, new int[] {itemId}, type, targetId, null);
  }

  /**
   * Moves an item from one folder into another in the same Mailbox. The target folder may not be a
   * {@link Mountpoint} or {@link SearchFolder}. To move an item between Mailboxes, you must do the
   * copy by hand, then remove the original.
   *
   * @perms {@link ACL#RIGHT_INSERT} on the target folder, {@link ACL#RIGHT_DELETE} on the source
   *     folder
   * @param octxt The context for this request (e.g. auth user id).
   * @param itemId The ID of the item to move.
   * @param type The type of the item or {@link MailItem.Type#UNKNOWN}.
   * @param targetId The ID of the target folder for the move.
   * @param tcon An optional constraint on the item being moved.
   */
  public void move(
      OperationContext octxt, int itemId, MailItem.Type type, int targetId, TargetConstraint tcon)
      throws ServiceException {
    move(octxt, new int[] {itemId}, type, targetId, tcon);
  }

  /**
   * Moves a set of items into a given folder in the same Mailbox. The target folder may not be a
   * {@link Mountpoint} or {@link SearchFolder}. To move items between Mailboxes, you must do the
   * copy by hand, then remove the originals.
   *
   * @perms {@link ACL#RIGHT_INSERT} on the target folder, {@link ACL#RIGHT_DELETE} on all the the
   *     source folders
   * @param octxt The context for this request (e.g. auth user id).
   * @param itemId A list of the IDs of the items to move.
   * @param type The type of the items or {@link MailItem.Type#UNKNOWN}.
   * @param targetId The ID of the target folder for the move.
   * @param tcon An optional constraint on the items being moved.
   */
  public void move(
      OperationContext octxt,
      int[] itemIds,
      MailItem.Type type,
      int targetId,
      TargetConstraint tcon)
      throws ServiceException {
    mbox.lock.lock();
    try {
      try {
        moveInternal(octxt, itemIds, type, targetId, tcon);
        return;
      } catch (ServiceException e) {
        // make sure that move-to-Trash never fails with a naming conflict
        if (!e.getCode().equals(MailServiceException.ALREADY_EXISTS)
            || targetId != Mailbox.ID_FOLDER_TRASH) {
          throw e;
        }
      }

      // if we're here, we hit a naming conflict during move-to-Trash
      if (itemIds.length == 1) {
        // rename the item being moved instead of the one already there...
        rename(
            octxt,
            itemIds[0],
            type,
            generateAlternativeItemName(octxt, itemIds[0], type),
            targetId);
      } else {
        // iterate one-by-one and move the items individually
        for (int id : itemIds) {
          // FIXME: non-transactional
          try {
            // still more likely than not to succeed...
            moveInternal(octxt, new int[] {id}, type, targetId, tcon);
          } catch (ServiceException e) {
            // rename the item being moved instead of the one already there...
            rename(octxt, id, type, generateAlternativeItemName(octxt, id, type), targetId);
          }
        }
      }
    } finally {
      mbox.lock.release();
    }
  }

  private String generateAlternativeItemName(OperationContext octxt, int id, MailItem.Type type)
      throws ServiceException {
    String name = mbox.getItemById(octxt, id, type).getName();
    String uuid = '{' + UUID.randomUUID().toString() + '}';
    if (name.length() + uuid.length() > MailItem.MAX_NAME_LENGTH) {
      return name.substring(0, MailItem.MAX_NAME_LENGTH - uuid.length()) + uuid;
    } else {
      return name + uuid;
    }
  }

  private void moveInternal(
      OperationContext octxt,
      int[] itemIds,
      MailItem.Type type,
      int targetId,
      TargetConstraint tcon)
      throws ServiceException {
    MoveItem redoRecorder = new MoveItem(mbox.getId(), itemIds, type, targetId, tcon);

    boolean success = false;
    try {
      mbox.beginTransaction("move", octxt, redoRecorder);
      mbox.setOperationTargetConstraint(tcon);

      Folder target = new MailboxFolders(mbox).getFolderById(targetId);

      MailItem[] items = mbox.getItemById(itemIds, type);
      for (MailItem item : items) {
        mbox.checkItemChangeID(item);
      }
      int oldUIDNEXT = target.getImapUIDNEXT();
      boolean resetUIDNEXT = false;

      for (MailItem item : items) {

        // train the spam filter if necessary...
        trainSpamFilter(octxt, item, target, "move");

        // ...do the move...
        boolean moved = item.move(target);

        // ...and determine whether the move needs to cause an UIDNEXT change
        if (moved
            && !resetUIDNEXT
            && mbox.isTrackingImap()
            && (item instanceof Conversation
                || item instanceof Message
                || item instanceof Contact)) {
          resetUIDNEXT = true;
        }
      }

      // if this operation should cause the target folder's UIDNEXT value to change but it hasn't
      // yet, do it here
      if (resetUIDNEXT && oldUIDNEXT == target.getImapUIDNEXT()) {
        MoveItem redoPlayer = (MoveItem) mbox.currentChange().getRedoPlayer();
        redoRecorder.setUIDNEXT(
            mbox.getNextItemId(redoPlayer == null ? Mailbox.ID_AUTO_INCREMENT : redoPlayer.getUIDNEXT()));
        target.updateUIDNEXT();
      }
      success = true;
    } finally {
      mbox.endTransaction(success);
    }
  }

  public void rename(OperationContext octxt, int id, MailItem.Type type, String name, int folderId)
      throws ServiceException {
    rename(octxt, id, type, name, folderId, null);
  }

  public void rename(
      OperationContext octxt, int id, MailItem.Type type, String name, int folderId, Long date)
      throws ServiceException {
    if (name != null && name.startsWith("/")) {
      rename(octxt, id, type, name);
      return;
    }

    name = StringUtil.stripControlCharacters(name);
    if (Strings.isNullOrEmpty(name)) {
      throw ServiceException.INVALID_REQUEST("cannot set name to empty string", null);
    }

    RenameItem redoRecorder = new RenameItem(mbox.getId(), id, type, name, folderId, date);

    boolean success = false;
    try {
      mbox.beginTransaction("rename", octxt, redoRecorder);

      MailItem item = mbox.getItemById(id, type);
      mbox.checkItemChangeID(item);
      if (folderId <= 0) {
        folderId = item.getFolderId();
      }
      Folder target = new MailboxFolders(mbox).getFolderById(folderId);
      trainSpamFilter(octxt, item, target, "rename");

      String oldName = item.getName();
      item.rename(name, target);

      if (date != null) {
        item.setDate(date);
      }

      if (item instanceof Tag) {
        mbox.mTagCache.remove(oldName.toLowerCase());
        mbox.mTagCache.put(name.toLowerCase(), (Tag) item);
      }
      success = true;
    } finally {
      mbox.endTransaction(success);
    }
  }

  public void rename(OperationContext octxt, int id, MailItem.Type type, String path)
      throws ServiceException {
    if (path == null || !path.startsWith("/")) {
      rename(octxt, id, type, path, Mailbox.ID_AUTO_INCREMENT);
      return;
    }

    RenameItemPath redoRecorder = new RenameItemPath(mbox.getId(), id, type, path);

    boolean success = false;
    try {
      mbox.beginTransaction("renameFolderPath", octxt, redoRecorder);
      RenameItemPath redoPlayer = (RenameItemPath) mbox.currentChange().getRedoPlayer();

      MailItem item = mbox.getItemById(id, type);
      Folder parent;
      mbox.checkItemChangeID(item);

      String[] parts = path.substring(1).split("/");
      if (parts.length == 0) {
        throw MailServiceException.ALREADY_EXISTS(path);
      }
      int[] recorderParentIds = new int[parts.length - 1];
      String[] recorderParentUuids = new String[parts.length - 1];
      int[] playerParentIds = redoPlayer == null ? null : redoPlayer.getParentIds();
      String[] playerParentUuids = redoPlayer == null ? null : redoPlayer.getParentUuids();
      if (playerParentIds != null && playerParentIds.length != recorderParentIds.length) {
        throw ServiceException.FAILURE("incorrect number of path segment ids in redo player", null);
      }
      if (playerParentUuids != null && playerParentUuids.length != recorderParentUuids.length) {
        throw ServiceException.FAILURE(
            "incorrect number of path segment uuids in redo player", null);
      }
      parent = new MailboxFolders(mbox).getFolderById(Mailbox.ID_FOLDER_USER_ROOT);
      for (int i = 0; i < parts.length - 1; i++) {
        String name = MailItem.validateItemName(parts[i]);
        int subfolderId = playerParentIds == null ? Mailbox.ID_AUTO_INCREMENT : playerParentIds[i];
        String subfolderUuid =
            playerParentUuids == null ? UUIDUtil.generateUUID() : playerParentUuids[i];
        Folder subfolder = parent.findSubfolder(name);
        if (subfolder == null) {
          subfolder =
              Folder.create(
                  mbox.getNextItemId(subfolderId),
                  subfolderUuid,
                  mbox,
                  parent,
                  name,
                  (byte) 0,
                  MailItem.Type.UNKNOWN,
                  0,
                  null,
                  null,
                  null,
                  null);
        } else if (subfolderId != Mailbox.ID_AUTO_INCREMENT && subfolderId != subfolder.getId()) {
          throw ServiceException.FAILURE(
              "parent folder id changed since operation was recorded", null);
        } else if (!subfolder.getName().equals(name) && subfolder.isMutable()) {
          // Same folder name, different case.
          subfolder.rename(name, parent);
        }
        recorderParentIds[i] = subfolder.getId();
        recorderParentUuids[i] = subfolder.getUuid();
        parent = subfolder;
      }
      redoRecorder.setParentIdsAndUuids(recorderParentIds, recorderParentUuids);

      trainSpamFilter(octxt, item, parent, "rename");

      String name = parts[parts.length - 1];
      item.rename(name, parent);

      success = true;
    } finally {
      mbox.endTransaction(success);
    }
  }

  /**
   * Deletes the <tt>MailItem</tt> with the given id. Does nothing if the <tt>MailItem</tt> doesn't
   * exist.
   */
  public void delete(OperationContext octxt, int itemId, MailItem.Type type)
      throws ServiceException {
    delete(octxt, new int[] {itemId}, type, null);
  }

  /**
   * Deletes the <tt>MailItem</tt> with the given id. If there is no such <tt>MailItem</tt>, nothing
   * happens and no error is generated. If the id maps to an existing <tt>MailItem</tt> of an
   * incompatible type, however, an error is thrown.
   *
   * @param octxt operation context or {@code null}
   * @param itemId item id
   * @param type item type or {@link MailItem.Type#UNKNOWN}
   * @param tcon target constraint or {@code null}
   */
  public void delete(OperationContext octxt, int itemId, MailItem.Type type, TargetConstraint tcon)
      throws ServiceException {
    delete(octxt, new int[] {itemId}, type, tcon);
  }

  /**
   * Delete the <tt>MailItem</tt>s with the given ids. If there is no <tt>MailItem</tt> for a given
   * id, that id is ignored. If the id maps to an existing <tt>MailItem</tt> of an incompatible
   * type, however, an error is thrown.
   *
   * @param octxt operation context or {@code null}
   * @param itemIds item ids
   * @param type item type or {@link MailItem.Type#UNKNOWN}
   * @param tcon target constraint or {@code null}
   * @param useEmptyForFolders empty folder {@code true} or {@code false}
   * @param nonExistingItems object of {@link ArrayList} or {@code null}
   */
  void delete(
      OperationContext octxt,
      int[] itemIds,
      MailItem.Type type,
      TargetConstraint tcon,
      boolean useEmptyForFolders,
      List<Integer> nonExistingItems)
      throws ServiceException {
    DeleteItem redoRecorder = new DeleteItem(mbox.getId(), itemIds, type, tcon);

    List<Integer> folderIds = Lists.newArrayList();
    boolean success = false;
    try {
      mbox.beginTransaction("delete", octxt, redoRecorder);
      mbox.setOperationTargetConstraint(tcon);

      for (int id : itemIds) {
        if (id == Mailbox.ID_AUTO_INCREMENT) {
          continue;
        }
        MailItem item;
        try {
          item = mbox.getItemById(id, MailItem.Type.UNKNOWN);
        } catch (NoSuchItemException nsie) {
          if (nonExistingItems != null) {
            nonExistingItems.add(id);
          }
          // trying to delete nonexistent things is A-OK!
          continue;
        }

        // however, trying to delete messages and passing in a folder ID is not OK
        if (!MailItem.isAcceptableType(type, item.getType())) {
          throw MailItem.noSuchItem(id, type);
        } else if (!mbox.checkItemChangeID(item) && item instanceof Tag) {
          throw MailServiceException.MODIFY_CONFLICT();
        }
        if (useEmptyForFolders && MailItem.Type.FOLDER.equals(item.getType())) {
          folderIds.add(
              id); // removed later to allow batching delete of contents in there own transactions
        } else {
          // delete the item, but don't write the tombstone until we're finished...
          item.delete(false);
        }
      }

      // deletes have already been collected, so fetch the tombstones and write once
      TypedIdList tombstones = mbox.collectPendingTombstones();
      if (tombstones != null && !tombstones.isEmpty()) {
        Mailbox.TOMBSTONE_REPOSITORY.writeTombstones(mbox, tombstones);
      }

      success = true;
    } finally {
      mbox.endTransaction(success);
    }
    for (Integer folderId : folderIds) {
      new MailboxFolders(mbox).emptyFolder(
          octxt,
          folderId,
          true /* removeTopLevelFolder */,
          true /* removeSubfolders */,
          tcon,
          null);
    }
  }

  public MailItem lock(OperationContext octxt, int itemId, MailItem.Type type, String accountId)
      throws ServiceException {
    LockItem redoRecorder = new LockItem(mbox.getId(), itemId, type, accountId);

    boolean success = false;
    try {
      mbox.beginTransaction("lock", octxt, redoRecorder);
      MailItem item = mbox.getItemById(itemId, type);
      item.lock();
      success = true;
      return item;
    } finally {
      mbox.endTransaction(success);
    }
  }

  public void unlock(OperationContext octxt, int itemId, MailItem.Type type, String accountId)
      throws ServiceException {
    UnlockItem redoRecorder = new UnlockItem(mbox.getId(), itemId, type, accountId);

    boolean success = false;
    try {
      mbox.beginTransaction("unlock", octxt, redoRecorder);
      MailItem item = mbox.getItemById(itemId, type);
      item.unlock();
      success = true;
    } finally {
      mbox.endTransaction(success);
    }
  }

  public void setPreviousFolder(OperationContext octx, int id, String prevFolder)
      throws ServiceException {
    mbox.beginTransaction("setPrevFolder", octx);
    boolean success = false;
    try {
      DbMailItem.setPreviousFolder(mbox, id, prevFolder);
      success = true;
    } finally {
      mbox.endTransaction(success);
    }
  }

  boolean referencesOtherMailbox(ItemIdentifier ident) {
    return !((ident.accountId == null) || ident.accountId.equals(mbox.getAccountId()));
  }

  /**
   * Delete the <tt>MailItem</tt>s with the given ids. If there is no <tt>MailItem</tt> for a given
   * id, that id is ignored. If the id maps to an existing <tt>MailItem</tt> of an incompatible
   * type, however, an error is thrown.
   *
   * @param octxt operation context or {@code null}
   * @param itemIds item ids
   * @param type item type or {@link MailItem.Type#UNKNOWN}
   * @param tcon target constraint or {@code null}
   */
  public void delete(
      OperationContext octxt, int[] itemIds, MailItem.Type type, TargetConstraint tcon)
      throws ServiceException {
    delete(octxt, itemIds, type, tcon, true /* useEmptyForFolders */, null);
  }

  /**
   * Delete the <tt>MailItem</tt>s with the given ids. If there is no <tt>MailItem</tt> for a given
   * id, that id is ignored. If the id maps to an existing <tt>MailItem</tt> of an incompatible
   * type, however, an error is thrown.
   *
   * @param octxt operation context or {@code null}
   * @param itemIds item ids
   * @param type item type or {@link MailItem.Type#UNKNOWN}
   * @param tcon target constraint or {@code null}
   * @param nonExistingItems object of {@link ArrayList} or {@code null}
   */
  public void delete(
      OperationContext octxt,
      int[] itemIds,
      MailItem.Type type,
      TargetConstraint tcon,
      List<Integer> nonExistingItems)
      throws ServiceException {
    delete(octxt, itemIds, type, tcon, true /* useEmptyForFolders */, nonExistingItems);
  }

  private MailItem getItemByUuid(String uuid, MailItem.Type type) throws ServiceException {
    // try the cache first
    MailItem item = mbox.getCachedItemByUuid(uuid, type);
    if (item != null) {
      return item;
    }

    // the tag and folder caches contain ALL tags and folders, so cache miss == doesn't exist
    if (Mailbox.isCachedType(type)) {
      throw MailItem.noSuchItemUuid(uuid, type);
    }

    // cache miss, so fetch from the database
    item = MailItem.getByUuid(mbox, uuid, type);

    return item;
  }
}
