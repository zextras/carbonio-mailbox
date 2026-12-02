// SPDX-FileCopyrightText: 2022 Synacor, Inc.
// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.cs.mailbox;

import com.google.common.base.CharMatcher;
import com.google.common.base.Strings;
import com.google.common.collect.Lists;
import com.google.common.primitives.Ints;
import com.zimbra.common.account.Key.AccountBy;
import com.zimbra.common.localconfig.LC;
import com.zimbra.common.mailbox.Color;
import com.zimbra.common.mailbox.ExistingParentFolderStoreAndUnmatchedPart;
import com.zimbra.common.mailbox.FolderConstants;
import com.zimbra.common.mailbox.FolderStore;
import com.zimbra.common.mailbox.ItemIdentifier;
import com.zimbra.common.mailbox.MailboxFolderStore;
import com.zimbra.common.mailbox.OpContext;
import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.DateUtil;
import com.zimbra.common.util.Pair;
import com.zimbra.common.util.StringUtil;
import com.zimbra.common.util.UUIDUtil;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.DataSource;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.datasource.DataSourceManager;
import com.zimbra.cs.db.DbMailItem.QueryParams;
import com.zimbra.cs.db.DbMailItem;
import com.zimbra.cs.index.SortBy;
import com.zimbra.cs.ldap.LdapConstants;
import com.zimbra.cs.mailbox.MailItem.PendingDelete;
import com.zimbra.cs.mailbox.MailItem.TargetConstraint;
import com.zimbra.cs.mailbox.MailItem.Type;
import com.zimbra.cs.mailbox.Mailbox.FolderNode;
import com.zimbra.cs.mailbox.calendar.IcalXmlStrMap;
import com.zimbra.cs.mailbox.calendar.Invite;
import com.zimbra.cs.mime.ParsedMessage;
import com.zimbra.cs.redolog.op.CreateFolder;
import com.zimbra.cs.redolog.op.CreateFolderPath;
import com.zimbra.cs.redolog.op.CreateMountpoint;
import com.zimbra.cs.redolog.op.CreateSavedSearch;
import com.zimbra.cs.redolog.op.DeleteItem;
import com.zimbra.cs.redolog.op.GrantAccess;
import com.zimbra.cs.redolog.op.ModifySavedSearch;
import com.zimbra.cs.redolog.op.RefreshMountpoint;
import com.zimbra.cs.redolog.op.RevokeAccess;
import com.zimbra.cs.redolog.op.SetFolderDefaultView;
import com.zimbra.cs.redolog.op.SetFolderUrl;
import com.zimbra.cs.redolog.op.SetPermissions;
import com.zimbra.cs.redolog.op.SetRetentionPolicy;
import com.zimbra.cs.redolog.op.SetSubscriptionData;
import com.zimbra.cs.redolog.op.SetWebOfflineSyncDays;
import com.zimbra.cs.service.FeedManager;
import com.zimbra.cs.service.util.ItemId;
import com.zimbra.soap.admin.type.DataSourceType;
import com.zimbra.soap.mail.type.Policy;
import com.zimbra.soap.mail.type.RetentionPolicy;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

public class MailboxFolders implements MailboxFolderStore {

  private final Mailbox mbox;

  public MailboxFolders(Mailbox mbox) {
    this.mbox = mbox;
  }

  /**
   * Returns a list of all {@link Folder}s the authenticated user has {@link ACL#RIGHT_READ} access
   * to. Returns {@code null} if the authenticated user has read access to the entire Mailbox.
   *
   * @see #getAccessibleFolders(short)
   */
  public Set<Folder> getVisibleFolders(OperationContext octxt) throws ServiceException {
    boolean success = false;
    try {
      mbox.beginReadTransaction("getVisibleFolders", octxt);
      Set<Folder> visible = mbox.getAccessibleFolders(ACL.RIGHT_READ);
      success = true;
      return visible;
    } finally {
      mbox.endTransaction(success);
    }
  }

  /**
   * Returns the folder with the specified id.
   *
   * @throws NoSuchItemException if the folder does not exist
   */
  public Folder getFolderById(OperationContext octxt, int id) throws ServiceException {
    return (Folder) mbox.getItemById(octxt, id, MailItem.Type.FOLDER);
  }

  /**
   * Returns the folder with the specified uuid.
   *
   * @throws NoSuchItemException if the folder does not exist
   */
  public Folder getFolderByUuid(OperationContext octxt, String uuid) throws ServiceException {
    return (Folder) new MailboxItems(mbox).getItemByUuid(octxt, uuid, MailItem.Type.FOLDER);
  }

  /**
   * Returns the folder with the specified parent and name.
   *
   * @throws NoSuchItemException if the folder does not exist
   */
  public Folder getFolderByName(OperationContext octxt, int parentId, String name)
      throws ServiceException {
    boolean success = false;
    try {
      mbox.beginReadTransaction("getFolderByName", octxt);
      Folder folder = getFolderById(parentId).findSubfolder(name);
      if (folder == null) {
        throw MailServiceException.NO_SUCH_FOLDER(name);
      } else if (!folder.canAccess(ACL.RIGHT_READ)) {
        throw ServiceException.PERM_DENIED(
            "you do not have sufficient permissions on folder " + name);
      }
      success = true;
      return folder;
    } finally {
      mbox.endTransaction(success);
    }
  }

  /**
   * Returns the folder with the specified path, delimited by slashes (<tt>/</tt>).
   *
   * @throws {@link NoSuchItemException} if the folder does not exist
   */
  public Folder getFolderByPath(OperationContext octxt, String path) throws ServiceException {
    if (path == null) {
      throw MailServiceException.NO_SUCH_FOLDER(path);
    }

    while (path.startsWith("/")) {
      path = path.substring(1); // strip off the optional leading "/"
    }
    while (path.endsWith("/")) {
      path = path.substring(0, path.length() - 1); // strip off the optional trailing "/"
    }

    Folder folder = getFolderById(null, Mailbox.ID_FOLDER_USER_ROOT);

    boolean success = false;
    try {
      mbox.beginReadTransaction("getFolderByPath", octxt); // for ACL check
      if (!path.isEmpty()) {
        for (String segment : path.split("/")) {
          if ((folder = folder.findSubfolder(segment)) == null) {
            break;
          }
        }
      }

      if (folder == null) {
        throw MailServiceException.NO_SUCH_FOLDER("/" + path);
      } else if (!folder.canAccess(ACL.RIGHT_READ)) {
        throw ServiceException.PERM_DENIED(
            "you do not have sufficient permissions on folder /" + path);
      }
      success = true;
      return folder;
    } finally {
      mbox.endTransaction(success);
    }
  }

  /**
   * Given a path, resolves as much of the path as possible and returns the folder and the unmatched
   * part.
   *
   * <p>E.G. if the path is "/foo/bar/baz/gub" and this mailbox has a Folder at "/foo/bar" -- this
   * API returns a Pair containing that Folder and the unmatched part "baz/gub".
   *
   * <p>If the returned folder is a Mountpoint, then it can be assumed that the remaining part is a
   * subfolder in the remote mailbox.
   *
   * @param baseFolderId Folder to start from (pass Mailbox.ID_FOLDER_ROOT to start from the root)
   * @throws ServiceException if the folder with {@code startingFolderId} does not exist or {@code
   *     path} is {@code null} or empty.
   */
  public Pair<Folder, String> getFolderByPathLongestMatch(
      OperationContext octxt, int baseFolderId, String path) throws ServiceException {
    if (Strings.isNullOrEmpty(path)) {
      throw MailServiceException.NO_SUCH_FOLDER(path);
    }
    Folder folder =
        getFolderById(
            null, baseFolderId); // Null ctxt avoids PERM_DENIED error when requester != owner.
    assert (folder != null);
    path = CharMatcher.is('/').trimFrom(path); // trim leading and trailing '/'
    if (path.isEmpty()) { // relative root to the base folder
      return new Pair<>(mbox.checkAccess(folder), null);
    }

    boolean success = false;
    try {
      mbox.beginReadTransaction("getFolderByPathLongestMatch", octxt); // for ACL check
      String unmatched = null;
      String[] segments = path.split("/");
      for (int i = 0; i < segments.length; i++) {
        Folder subfolder = folder.findSubfolder(segments[i]);
        if (subfolder == null) {
          unmatched = StringUtil.join("/", segments, i, segments.length - i);
          break;
        }
        folder = subfolder;
      }
      // apply the "read access" check to the returned folder...
      return new Pair<>(mbox.checkAccess(folder), unmatched);
    } finally {
      mbox.endTransaction(success);
    }
  }

  public List<Folder> getFolderList(OperationContext octxt, SortBy sort) throws ServiceException {
    List<Folder> folders = new ArrayList<>();
    for (MailItem item : new MailboxItems(mbox).getItemList(octxt, MailItem.Type.FOLDER, -1, sort)) {
      folders.add((Folder) item);
    }
    return folders;
  }

  /**
   * ZBUG 1634 setting the FOLDER ID for which delegation has been called e.g If user1 shares his
   * Inbox, Sent and a Calendar to user2, and user2 tries to use delegation in Apple calDAV, it
   * fails. Reason being public List<MailItem> getItemList(OperationContext octxt, MailItem.Type
   * type, int folderId, SortBy sort) receives -1 as folderID , and the code tries to check if user2
   * has fullaccess on the folders of user1 mailbox. To mitigate that a folderid parameter is being
   * set so that in case of Delegation, particular folder's access is only checked for user2.
   */
  public List<Folder> getFolderList(OperationContext octxt, SortBy sort, int folderId)
      throws ServiceException {
    List<Folder> folders = new ArrayList<>();
    for (MailItem item : new MailboxItems(mbox).getItemList(octxt, MailItem.Type.FOLDER, folderId, sort)) {
      folders.add((Folder) item);
    }
    return folders;
  }

  public FolderNode getFolderTree(
      OperationContext octxt, ItemId iid, boolean returnAllVisibleFolders) throws ServiceException {
    mbox.lock.lock(false);
    try {
      // get the root node...
      int folderId = iid != null ? iid.getId() : Mailbox.ID_FOLDER_USER_ROOT;
      Folder folder = getFolderById(returnAllVisibleFolders ? null : octxt, folderId);
      // for each subNode...
      Set<Folder> visibleFolders = getVisibleFolders(octxt);
      return handleFolder(folder, visibleFolders, returnAllVisibleFolders);
    } finally {
      mbox.lock.release();
    }
  }

  private FolderNode handleFolder(
      Folder folder, Set<Folder> visible, boolean returnAllVisibleFolders) throws ServiceException {
    boolean isVisible = visible == null || visible.remove(folder);
    if (!isVisible && !returnAllVisibleFolders) {
      return null;
    }
    // short-circuit if we know that this won't be in the output
    List<Folder> subfolders = folder.getSubfolders(null);
    if (!isVisible && subfolders.isEmpty()) {
      return null;
    }
    FolderNode node = new FolderNode();
    node.mId = folder.getId();
    node.mName = node.mId == Mailbox.ID_FOLDER_ROOT ? null : folder.getName();
    node.mFolder = isVisible ? folder : null;

    // if this was the last visible folder overall, no need to look at children
    if (isVisible && visible != null && visible.isEmpty()) {
      return node;
    }
    // write the subfolders' data to the response
    for (Folder subfolder : subfolders) {
      if (!LC.zimbra_feature_safe_unsubscribe_folder_enabled.booleanValue()
          && subfolder.getId() == FolderConstants.ID_FOLDER_UNSUBSCRIBE) {
        continue;
      }
      FolderNode child = handleFolder(subfolder, visible, returnAllVisibleFolders);
      if (child != null) {
        node.mSubfolders.add(child);
        isVisible = true;
      }
    }

    return isVisible ? node : null;
  }

  public SearchFolder getSearchFolderById(OperationContext octxt, int searchId)
      throws ServiceException {
    return (SearchFolder) mbox.getItemById(octxt, searchId, MailItem.Type.SEARCHFOLDER);
  }

  public Mountpoint getMountpointById(OperationContext octxt, int mptId) throws ServiceException {
    return (Mountpoint) mbox.getItemById(octxt, mptId, MailItem.Type.MOUNTPOINT);
  }

  @Deprecated
  public Folder createFolder(
      OperationContext octxt,
      String name,
      int parentId,
      MailItem.Type defaultView,
      int flags,
      byte color,
      String url)
      throws ServiceException {
    return createFolder(octxt, name, parentId, (byte) 0, defaultView, flags, color, url);
  }

  @Deprecated
  public Folder createFolder(
      OperationContext octxt,
      String name,
      int parentId,
      byte attrs,
      MailItem.Type defaultView,
      int flags,
      byte color,
      String url)
      throws ServiceException {
    return createFolder(octxt, name, parentId, attrs, defaultView, flags, new Color(color), url);
  }

  @Deprecated
  public Folder createFolder(
      OperationContext octxt,
      String name,
      int parentId,
      byte attrs,
      MailItem.Type defaultView,
      int flags,
      Color color,
      String url)
      throws ServiceException {
    Folder.FolderOptions fopt = new Folder.FolderOptions();
    fopt.setAttributes(attrs)
        .setDefaultView(defaultView)
        .setFlags(flags)
        .setColor(color)
        .setUrl(url);
    return createFolder(octxt, name, parentId, fopt);
  }

  public Folder createFolder(
      OperationContext octxt, String name, int parentId, Folder.FolderOptions fopt)
      throws ServiceException {
    CreateFolder redoRecorder = new CreateFolder(mbox.getId(), name, parentId, fopt);

    Folder folder;
    boolean success = false;
    try {
      mbox.beginTransaction("createFolder", octxt, redoRecorder);
      CreateFolder redoPlayer = (CreateFolder) mbox.currentChange().getRedoPlayer();

      int folderId;
      String uuid;
      if (redoPlayer == null) {
        folderId = mbox.getNextItemId(Mailbox.ID_AUTO_INCREMENT);
        uuid =
            Strings.emptyToNull(fopt.getUuid()) == null ? UUIDUtil.generateUUID() : fopt.getUuid();
      } else {
        folderId = mbox.getNextItemId(redoPlayer.getFolderId());
        uuid = redoPlayer.getFolderUuid();
      }

      folder =
          Folder.create(
              folderId,
              uuid,
              mbox,
              getFolderById(parentId),
              name,
              fopt.getAttributes(),
              fopt.getDefaultView(),
              fopt.getFlags(),
              fopt.getColor(),
              fopt.getDate(),
              fopt.getUrl(),
              fopt.getCustomMetadata());

      redoRecorder.setFolderIdAndUuid(folder.getId(), folder.getUuid());
      success = true;
    } finally {
      mbox.endTransaction(success);
    }
    updateRssDataSource(folder);
    return folder;
  }

  /**
   * Creates a folder. Implicitly creates any parent folders in <tt>path</tt> if necessary.
   *
   * @param octxt the operation context
   * @param path the slash-separated folder path
   * @param attrs the folder attributes, or <tt>0</tt> for the default attributes
   * @param defaultView the folder view, or <tt>0</tt> for the default view
   * @param flags the folder flags, or <tt>0</tt> for no flags
   * @param color the folder color, or {@link MailItem#DEFAULT_COLOR}
   * @param url the folder URL, or <tt>null</tt>
   * @return the new folder
   * @see Folder#getAttributes()
   * @see Folder#getDefaultView()
   * @see MailItem#getColor()
   * @throws ServiceException if the folder creation fails
   */
  public Folder createFolder(OperationContext octxt, String path, Folder.FolderOptions fopt)
      throws ServiceException {
    if (path == null) {
      throw ServiceException.FAILURE("null path passed to Mailbox.createFolderPath", null);
    }
    if (!path.startsWith("/")) {
      path = '/' + path;
    }
    if (path.endsWith("/") && path.length() > 1) {
      path = path.substring(0, path.length() - 1);
    }
    CreateFolderPath redoRecorder = new CreateFolderPath(mbox.getId(), path, fopt);

    boolean success = false;
    try {
      mbox.beginTransaction("createFolderPath", octxt, redoRecorder);
      CreateFolderPath redoPlayer = (CreateFolderPath) mbox.currentChange().getRedoPlayer();

      String[] parts = path.substring(1).split("/");
      if (parts.length == 0) {
        throw MailServiceException.ALREADY_EXISTS(path);
      }

      int[] recorderFolderIds = new int[parts.length];
      String[] recorderFolderUuids = new String[parts.length];
      int[] playerFolderIds = redoPlayer == null ? null : redoPlayer.getFolderIds();
      String[] playerFolderUuids = redoPlayer == null ? null : redoPlayer.getFolderUuids();
      if (playerFolderIds != null && playerFolderIds.length != recorderFolderIds.length) {
        throw ServiceException.FAILURE("incorrect number of path segment ids in redo player", null);
      }
      if (playerFolderUuids != null && playerFolderUuids.length != recorderFolderUuids.length) {
        throw ServiceException.FAILURE(
            "incorrect number of path segment uuids in redo player", null);
      }

      Folder folder = getFolderById(Mailbox.ID_FOLDER_USER_ROOT);
      for (int i = 0; i < parts.length; i++) {
        boolean last = i == parts.length - 1;
        int folderId = playerFolderIds == null ? Mailbox.ID_AUTO_INCREMENT : playerFolderIds[i];
        String folderUuid =
            playerFolderUuids == null ? UUIDUtil.generateUUID() : playerFolderUuids[i];

        Folder subfolder = folder.findSubfolder(parts[i]);
        if (subfolder == null) {
          subfolder =
              Folder.create(
                  mbox.getNextItemId(folderId),
                  folderUuid,
                  mbox,
                  folder,
                  parts[i],
                  fopt.getAttributes(),
                  last ? fopt.getDefaultView() : MailItem.Type.UNKNOWN,
                  fopt.getFlags(),
                  fopt.getColor(),
                  fopt.getDate(),
                  last ? fopt.getUrl() : null,
                  fopt.getCustomMetadata());
        } else if (folderId != Mailbox.ID_AUTO_INCREMENT && folderId != subfolder.getId()) {
          throw ServiceException.FAILURE(
              "parent folder id changed since operation was recorded", null);
        } else if (last) {
          throw MailServiceException.ALREADY_EXISTS(path);
        }

        recorderFolderIds[i] = subfolder.getId();
        recorderFolderUuids[i] = subfolder.getUuid();
        folder = subfolder;
      }
      redoRecorder.setFolderIdsAndUuids(recorderFolderIds, recorderFolderUuids);

      success = true;
      return folder;
    } finally {
      mbox.endTransaction(success);
    }
  }

  public ACL.Grant grantAccess(
      OperationContext octxt,
      int itemId,
      String grantee,
      byte granteeType,
      short rights,
      String args)
      throws ServiceException {
    return grantAccess(octxt, itemId, grantee, granteeType, rights, args, 0);
  }

  public ACL.Grant grantAccess(
      OperationContext octxt,
      int itemId,
      String grantee,
      byte granteeType,
      short rights,
      String args,
      long expiry)
      throws ServiceException {
    // Only internal users and groups can be granted the admin right.
    if ((rights & ACL.RIGHT_ADMIN) != 0) {
      if (granteeType != ACL.GRANTEE_USER && granteeType != ACL.GRANTEE_GROUP) {
        // Reject wrong grantee types.
        throw MailServiceException.CANNOT_GRANT(
            "admin right can be granted to users and groups only");
      } else if (granteeType == ACL.GRANTEE_USER) {
        // Reject external virtual accounts.
        Account account = Provisioning.getInstance().get(AccountBy.id, grantee);
        if (account != null && account.isIsExternalVirtualAccount()) {
          throw MailServiceException.CANNOT_GRANT("admin right cannot be granted to virtual users");
        }
      }
    }

    GrantAccess redoPlayer =
        new GrantAccess(mbox.getId(), itemId, grantee, granteeType, rights, args, expiry);

    boolean success = false;
    ACL.Grant grant = null;
    try {
      mbox.beginTransaction("grantAccess", octxt, redoPlayer);

      MailItem item = mbox.getItemById(itemId, MailItem.Type.UNKNOWN);
      mbox.checkItemChangeID(item);

      grant = item.grantAccess(grantee, granteeType, rights, args, expiry);
      success = true;
    } finally {
      mbox.endTransaction(success);
    }
    return grant;
  }

  public void revokeAccess(OperationContext octxt, int itemId, String grantee)
      throws ServiceException {
    revokeAccess(octxt, false, itemId, grantee);
  }

  public void revokeAccess(OperationContext octxt, boolean dueToExpiry, int itemId, String grantee)
      throws ServiceException {
    RevokeAccess redoPlayer = new RevokeAccess(dueToExpiry, mbox.getId(), itemId, grantee);

    boolean success = false;
    try {
      mbox.beginTransaction(dueToExpiry ? "expireAccess" : "revokeAccess", octxt, redoPlayer);

      MailItem item = mbox.getItemById(itemId, MailItem.Type.UNKNOWN);
      mbox.checkItemChangeID(item);
      item.revokeAccess(grantee);
      success = true;
    } finally {
      mbox.endTransaction(success);
    }
  }

  public void setPermissions(OperationContext octxt, int itemId, ACL acl) throws ServiceException {
    SetPermissions redoPlayer = new SetPermissions(mbox.getId(), itemId, acl);

    boolean success = false;
    try {
      mbox.beginTransaction("setPermissions", octxt, redoPlayer);

      MailItem item = mbox.getItemById(itemId, MailItem.Type.UNKNOWN);
      mbox.checkItemChangeID(item);
      item.setPermissions(acl);
      success = true;
    } finally {
      mbox.endTransaction(success);
    }
  }

  public void setRetentionPolicy(
      OperationContext octxt, int itemId, MailItem.Type type, RetentionPolicy rp)
      throws ServiceException {
    if (type != MailItem.Type.FOLDER && type != MailItem.Type.TAG) {
      throw ServiceException.FAILURE("Cannot set retention policy for " + type, null);
    }
    if (rp == null) {
      rp = new RetentionPolicy();
    } else {
      validateRetentionPolicy(rp.getPurgePolicy());
    }

    SetRetentionPolicy redoPlayer = new SetRetentionPolicy(mbox.getId(), type, itemId, rp);

    boolean success = false;
    try {
      mbox.beginTransaction("setRetentionPolicy", octxt, redoPlayer);

      if (type == MailItem.Type.FOLDER) {
        Folder folder = getFolderById(itemId);
        mbox.checkItemChangeID(folder);
        folder.setRetentionPolicy(rp);
      } else {
        Tag tag = new MailboxTags(mbox).getTagById(itemId);
        mbox.checkItemChangeID(tag);
        tag.setRetentionPolicy(rp);
      }
      success = true;
    } finally {
      mbox.endTransaction(success);
    }
  }

  private void validateRetentionPolicy(List<Policy> list) throws ServiceException {
    int numUser = 0;

    for (Policy p : list) {
      String lifetime = p.getLifetime();
      if (!StringUtil.isNullOrEmpty(lifetime)) {
        // Validate lifetime string.
        DateUtil.getTimeInterval(lifetime);
      }
      if (p.getType() == Policy.Type.USER) {
        numUser++;
      }
    }

    if (numUser > 1) {
      throw ServiceException.INVALID_REQUEST(
          "Cannot set more than one user retention policy per folder.", null);
    }
  }

  public void setFolderDefaultView(OperationContext octxt, int folderId, MailItem.Type view)
      throws ServiceException {
    SetFolderDefaultView redoRecorder = new SetFolderDefaultView(mbox.getId(), folderId, view);

    boolean success = false;
    try {
      mbox.beginTransaction("setFolderDefaultView", octxt, redoRecorder);

      Folder folder = getFolderById(folderId);
      if (!mbox.checkItemChangeID(folder)) {
        throw MailServiceException.MODIFY_CONFLICT();
      }
      folder.setDefaultView(view);
      success = true;
    } finally {
      mbox.endTransaction(success);
    }
  }

  public void setFolderUrl(OperationContext octxt, int folderId, String url)
      throws ServiceException {
    SetFolderUrl redoRecorder = new SetFolderUrl(mbox.getId(), folderId, url);

    Folder folder;
    boolean success = false;
    try {
      mbox.beginTransaction("setFolderUrl", octxt, redoRecorder);

      folder = getFolderById(folderId);
      mbox.checkItemChangeID(folder);
      folder.setUrl(url);
      success = true;
    } finally {
      mbox.endTransaction(success);
    }
    updateRssDataSource(folder);
  }

  public void setFolderWebOfflineSyncDays(OperationContext octxt, int folderId, int days)
      throws ServiceException {
    SetWebOfflineSyncDays redoRecorder = new SetWebOfflineSyncDays(mbox.getId(), folderId, days);

    boolean success = false;
    try {
      mbox.beginTransaction("setFolderWebOfflineSyncDays", octxt, redoRecorder);

      Folder folder = getFolderById(folderId);
      if (!mbox.checkItemChangeID(folder)) {
        throw MailServiceException.MODIFY_CONFLICT();
      }
      folder.setWebOfflineSyncDays(days);
      success = true;
    } finally {
      mbox.endTransaction(success);
    }
  }

  /**
   * Updates the data source for an RSS folder. If the folder URL is set, checks or creates a data
   * source that updates the folder. If the URL is not set, deletes the data source if necessary.
   */
  protected void updateRssDataSource(Folder folder) {
    try {
      Provisioning prov = Provisioning.getInstance();
      Account account = mbox.getAccount();
      DataSource ds = null;
      List<DataSource> dataSources = prov.getAllDataSources(account);
      for (DataSource i : dataSources) {
        if (i.getFolderId() == folder.getId()
            && (i.getType() == DataSourceType.rss || i.getType() == DataSourceType.cal)) {
          ds = i;
          break;
        }
      }

      if (StringUtil.isNullOrEmpty(folder.getUrl())) {
        if (ds != null) {
          // URL removed from folder.
          String dsid = ds.getId();
          prov.deleteDataSource(account, dsid);
          DataSourceManager.cancelSchedule(account, dsid);
        }
        return;
      }

      // URL is not null or empty.  Create data source if necessary.
      if (ds == null) {
        Map<String, Object> attrs = new HashMap<>();
        attrs.put(Provisioning.A_zimbraDataSourceEnabled, LdapConstants.LDAP_TRUE);
        attrs.put(Provisioning.A_zimbraDataSourceFolderId, Integer.toString(folder.getId()));

        DataSourceType type;
        String name;
        if (folder.getDefaultView() == MailItem.Type.APPOINTMENT) {
          type = DataSourceType.cal;
          name = "CAL-" + folder.getId();
        } else {
          type = DataSourceType.rss;
          name = "RSS-" + folder.getId();
        }

        ds = prov.createDataSource(account, type, name, attrs);
        DataSourceManager.updateSchedule(account, ds);
      }
    } catch (ServiceException e) {
      ZimbraLog.mailbox.warn("Unable to update data source for folder %s.", folder.getPath(), e);
    }
  }

  public void synchronizeFolder(OperationContext octxt, int folderId) throws ServiceException {
    importFeed(octxt, folderId, getFolderById(octxt, folderId).getUrl(), true);
  }

  public void importFeed(OperationContext octxt, int folderId, String url, boolean subscription)
      throws ServiceException {
    if (StringUtil.isNullOrEmpty(url)) {
      return;
    }

    // get the remote data, skipping anything we've already seen (if applicable)
    Folder folder = getFolderById(octxt, folderId);
    Folder.SyncData fsd = subscription ? folder.getSyncData() : null;
    FeedManager.SubscriptionData<?> sdata =
        FeedManager.retrieveRemoteDatasource(mbox.getAccount(), url, fsd);
    if (!sdata.isNotModified()) {
      mbox.lock.lock();
      try {
        importFeedInternal(octxt, folder, subscription, sdata);
      } finally {
        mbox.lock.release();
      }
    }
  }

  private void importFeedInternal(
      OperationContext octxt,
      Folder folder,
      boolean subscription,
      FeedManager.SubscriptionData<?> sdata)
      throws ServiceException {
    assert (mbox.currentChange().lockFree || mbox.lock.isWriteLockedByCurrentThread());
    // If syncing a folder with calendar items, remember the current items.  After applying the new
    // appointments/tasks, we need to remove ones that were not updated because they are apparently
    // deleted from the source feed.
    boolean isCalendar = folder.getDefaultView() == MailItem.Type.APPOINTMENT;
    Set<Integer> toRemove = new HashSet<>();
    if (subscription && isCalendar) {
      toRemove.addAll(new MailboxItems(mbox).listItemIds(octxt, Type.UNKNOWN, folder.getId()));
    }

    // if there's nothing to add, we can short-circuit here
    List<?> items = sdata.getItems();
    if (items.isEmpty()) {
      if (subscription && isCalendar) {
        emptyFolder(
            octxt, folder.getId(), false); // quicker than deleting appointments one at a time
      }
      updateRssDataSource(folder);
      return;
    }

    // disable modification conflict checks, as we've already wiped the folder and we may hit an
    // appoinment >1 times
    OperationContext octxtNoConflicts = null;
    if (octxt != null) {
      octxtNoConflicts = new OperationContext(octxt).unsetChangeConstraint();
    } else {
      octxtNoConflicts = new OperationContext(mbox.getAccountId()).unsetChangeConstraint();
    }

    // add the newly-fetched items to the folder
    Set<String> calUidsSeen = new HashSet<>();
    int numSkipped = 0;
    for (Object obj : items) {
      try {
        if (obj instanceof Invite) {
          Invite inv = (Invite) obj;
          String uid = inv.getUid();
          if (uid == null) {
            uid = UUIDUtil.generateUUID();
            inv.setUid(uid);
          }
          // Create the event in accepted state.  (bug 41639)
          inv.setPartStat(IcalXmlStrMap.PARTSTAT_ACCEPTED);
          inv.setRsvp(false);

          boolean addRevision;
          if (!calUidsSeen.contains(uid)) {
            addRevision = true;
            calUidsSeen.add(uid);
          } else {
            addRevision = false;
          }
          try {
            boolean importIt;
            Appointment calItem = new MailboxCalendar(mbox).getCalendarItemByUid(octxtNoConflicts, uid);
            if (calItem == null) {
              // New appointment.  Import it.
              importIt = true;
            } else {
              toRemove.remove(calItem.getId());
              Folder curFolder = calItem.getFolder();
              boolean sameFolder = curFolder.getId() == folder.getId();
              boolean inTrashOrSpam = !sameFolder && (curFolder.inTrash() || curFolder.inSpam());
              if (inTrashOrSpam) {
                // If appointment is under trash/spam, delete it now to allow the downloaded invite
                // to
                // be imported cleanly.  Appointment in trash/spam is effectively non-existent,
                // because
                // it will eventually get purged.
                new MailboxItems(mbox).delete(octxtNoConflicts, calItem.getId(), MailItem.Type.UNKNOWN);
                importIt = true;
              } else {
                Invite[] oldInvites = calItem.getInvites();
                if (oldInvites.length == 0) {
                  // Something is seriously wrong with the existing calendar item.  Delete it so
                  // new invite will import cleanly
                  new MailboxItems(mbox).delete(octxtNoConflicts, calItem.getId(), MailItem.Type.UNKNOWN);
                  importIt = true;
                } else {
                  // Don't import if item is in a different folder.  It might be a regular
                  // appointment, and
                  // should not be overwritten by a feed version. (bug 14306)
                  // Import only if downloaded version is newer.
                  boolean changed;
                  Invite curInv = calItem.getInvite(inv.getRecurId());
                  if (curInv == null) {
                    // We have an appointment with the same UID, but don't have an invite
                    // with the same RECURRENCE-ID.  Treat it as a changed item.
                    changed = true;
                  } else {
                    if (inv.getSeqNo() > curInv.getSeqNo()) {
                      changed = true;
                    } else if (inv.getSeqNo() == curInv.getSeqNo()) {
                      // Compare LAST-MODIFIED rather than DTSTAMP. (bug 55735)
                      changed = inv.getLastModified() > curInv.getLastModified();
                    } else {
                      changed = false;
                    }
                  }
                  importIt = sameFolder && changed;
                  if (!importIt && ZimbraLog.calendar.isDebugEnabled()) {
                    if (sameFolder) {
                      ZimbraLog.calendar.debug(
                          "Skip importing UID=%s. Already present & not newer. "
                              + " SEQUENCE/LAST-MODIFIED old=%s,%s new=%s,%s",
                          uid,
                          curInv.getSeqNo(),
                          curInv.getLastModified(),
                          inv.getSeqNo(),
                          inv.getLastModified());
                    } else {
                      ZimbraLog.calendar.debug(
                          "Skip importing UID=%s. Already in different folder id=%d",
                          uid, curFolder.getId());
                    }
                  }
                }
              }
            }
            if (importIt) {
              new MailboxCalendar(mbox).addInvite(octxtNoConflicts, inv, folder.getId(), true, addRevision);
            } else {
              numSkipped++;
            }
          } catch (ServiceException e) {
            ZimbraLog.calendar.warn(
                "Skipping bad iCalendar object UID=%s during import into folder id=%d",
                inv.getUid(), folder.getId(), e);
          }
        } else if (obj instanceof ParsedMessage) {
          DeliveryOptions dopt =
              new DeliveryOptions()
                  .setFolderId(folder)
                  .setNoICal(true)
                  .setFlags(Flag.BITMASK_UNREAD);
          new MailboxMail(mbox).addMessage(octxtNoConflicts, (ParsedMessage) obj, dopt, null);
        }
      } catch (IOException e) {
        throw ServiceException.FAILURE("IOException", e);
      }
    }

    if (numSkipped > 0) {
      ZimbraLog.calendar.warn(
          "Skipped importing %d iCalendar objects with clashing UIDs", numSkipped);
    }
    // Delete calendar items that have been deleted in the source feed.
    for (int i : toRemove) {
      new MailboxItems(mbox).delete(octxtNoConflicts, i, MailItem.Type.UNKNOWN);
    }

    // update the subscription to avoid downloading items twice
    long lastModDate = sdata.getLastModifiedDate();
    if (subscription && lastModDate > 0) {
      try {
        setSubscriptionData(octxt, folder.getId(), lastModDate, sdata.getMostRecentGuid());
      } catch (Exception e) {
        ZimbraLog.mailbox.warn("could not update feed metadata", e);
      }
    }

    updateRssDataSource(folder);
  }

  public void setSubscriptionData(OperationContext octxt, int folderId, long date, String uuid)
      throws ServiceException {
    SetSubscriptionData redoRecorder = new SetSubscriptionData(mbox.getId(), folderId, date, uuid);

    boolean success = false;
    try {
      mbox.beginTransaction("setSubscriptionData", octxt, redoRecorder);
      getFolderById(folderId).setSubscriptionData(uuid, date);
      success = true;
    } finally {
      mbox.endTransaction(success);
    }
  }

  boolean deletedBatchOfItemsInFolder(
      OperationContext octxt, QueryParams params, TargetConstraint tcon) throws ServiceException {
    // Lock this mailbox to make sure that no one modifies the items we're about to delete.
    mbox.lock.lock();
    try {
      DeleteItem redoRecorder = new DeleteItem(mbox.getId(), MailItem.Type.UNKNOWN, tcon);
      boolean success = false;
      try {
        mbox.beginTransaction("delete", octxt, redoRecorder);
        mbox.setOperationTargetConstraint(tcon);
        PendingDelete info = DbMailItem.getLeafNodes(mbox, params);
        if (info.itemIds.isEmpty()) {
          return false;
        }
          redoRecorder.setIds(Ints.toArray(info.itemIds.getAllIds()));
        MailItem.delete(mbox, info, null, true /* writeTombstones */, false /* not fromDumpster */);
        success = true;
      } finally {
        mbox.endTransaction(success);
      }
    } finally {
      mbox.lock.release();
    }
    return true;
  }

  /**
   * @param removeTopLevelFolder - delete folder after it has been emptied
   */
  void emptyFolder(
      OperationContext octxt,
      int folderId,
      boolean removeTopLevelFolder,
      boolean removeSubfolders,
      TargetConstraint tcon,
      FolderActionEmptyOpTypes itemsType)
      throws ServiceException {
    try {
      if (mbox.emptyFolderOpLock.tryLock()
          || mbox.emptyFolderOpLock.tryLock(
              Provisioning.getInstance().getLocalServer().getEmptyFolderOpTimeout(),
              TimeUnit.SECONDS)) {
        int batchSize = Provisioning.getInstance().getLocalServer().getMailEmptyFolderBatchSize();
        ZimbraLog.mailbox.debug(
            "Emptying folder %s, removeTopLevelFolder=%b, removeSubfolders=%b, batchSize=%d",
            folderId, removeTopLevelFolder, removeSubfolders, batchSize);
        List<Integer> folderIds = new ArrayList<>();
        if (!removeSubfolders) {
          folderIds.add(folderId);
        } else {
          List<Folder> folders = getFolderById(octxt, folderId).getSubfolderHierarchy();
          for (Folder folder : folders) {
            if (itemsType == null
                || FolderActionEmptyOpTypes.getIncludedTypesFor(itemsType)
                    .contains(folder.getDefaultView())
                || folder.getId() == FolderConstants.ID_FOLDER_TRASH) {
              folderIds.add(folder.getId());
            }
          }
        }
        // Make sure that the user has the delete permission for all folders in the hierarchy.
        for (int id : folderIds) {
          if ((mbox.getEffectivePermissions(octxt, id, MailItem.Type.FOLDER) & ACL.RIGHT_DELETE) == 0) {
            throw ServiceException.PERM_DENIED(
                "not authorized to empty folder " + getFolderById(octxt, id).getPath());
          }
        }
        int lastChangeID = octxt != null && octxt.change != -1 ? octxt.change : mbox.getLastChangeID();
        // Delete the items in batches.  (1000 items by default)
        QueryParams params = new QueryParams();
        params
            .setFolderIds(folderIds)
            .setModifiedSequenceBefore(lastChangeID + 1)
            .setRowLimit(batchSize);

        if (itemsType != null) {
          params.setIncludedTypes(FolderActionEmptyOpTypes.getIncludedTypesFor(itemsType));
        }

        boolean firstTime = true;
        do {
          // Give other threads a chance to use the mailbox between deletion batches.
          if (firstTime) {
            firstTime = false;
          } else {
            long sleepMillis = LC.empty_folder_batch_sleep_ms.longValue();
            try {
              ZimbraLog.mailbox.debug("emptyLargeFolder() sleeping for %dms", sleepMillis);
              Thread.sleep(sleepMillis);
            } catch (InterruptedException e) {
              ZimbraLog.mailbox.warn("Sleep was interrupted", e);
            }
          }
        } while (deletedBatchOfItemsInFolder(octxt, params, tcon));
        if ((removeTopLevelFolder || removeSubfolders) && (!folderIds.isEmpty())) {
          if (!removeTopLevelFolder) {
            folderIds.remove(0); // 0th position is the folder being emptied
          }
          if (!folderIds.isEmpty()) {
            mbox.lock.lock();
            try {
                new MailboxItems(mbox).delete(
                  octxt,
                    Ints.toArray(folderIds),
                  MailItem.Type.FOLDER,
                  tcon,
                  false /* don't useEmptyForFolders */,
                  null);
            } finally {
              mbox.lock.release();
            }
          }
        }
      } else {
        ZimbraLog.mailbox.info(
            "Empty large folder operation canceled because previous empty folder operation is in"
                + " progress");
        throw ServiceException.ALREADY_IN_PROGRESS(
            "Empty Folder operation is in progress. Please wait for the operation to complete");
      }
    } catch (InterruptedException e) {
      ZimbraLog.mailbox.warn(
          "Empty folder operation interupted while acquiring emptyFolderOpLock", e);
      throw ServiceException.ALREADY_IN_PROGRESS(
          "Empty Folder operation is in progress. Please wait for the operation to complete");
    } finally {
      if (mbox.emptyFolderOpLock.isHeldByCurrentThread()) {
        mbox.emptyFolderOpLock.unlock();
      }
    }
  }

  public void emptyFolder(
      OperationContext octxt,
      int folderId,
      boolean removeSubfolders,
      FolderActionEmptyOpTypes matchType)
      throws ServiceException {
    emptyFolder(octxt, folderId, false, removeSubfolders, null, matchType);
  }

  public void emptyFolder(OperationContext octxt, int folderId, boolean removeSubfolders)
      throws ServiceException {
    emptyFolder(
        octxt,
        folderId,
        false /* removeTopLevelFolder */,
        removeSubfolders,
        null /* TargetConstraint */,
        null);
  }

  public SearchFolder createSearchFolder(
      OperationContext octxt,
      int folderId,
      String name,
      String query,
      String types,
      String sort,
      int flags,
      byte color)
      throws ServiceException {
    return createSearchFolder(octxt, folderId, name, query, types, sort, flags, new Color(color));
  }

  public SearchFolder createSearchFolder(
      OperationContext octxt,
      int folderId,
      String name,
      String query,
      String types,
      String sort,
      int flags,
      Color color)
      throws ServiceException {
    CreateSavedSearch redoRecorder =
        new CreateSavedSearch(mbox.getId(), folderId, name, query, types, sort, flags, color);

    boolean success = false;
    try {
      mbox.beginTransaction("createSearchFolder", octxt, redoRecorder);
      CreateSavedSearch redoPlayer = (CreateSavedSearch) mbox.currentChange().getRedoPlayer();

      int searchId =
          mbox.getNextItemId(redoPlayer == null ? Mailbox.ID_AUTO_INCREMENT : redoPlayer.getSearchId());
      String uuid = redoPlayer == null ? UUIDUtil.generateUUID() : redoPlayer.getUuid();
      SearchFolder search =
          SearchFolder.create(
              searchId,
              uuid,
              getFolderById(folderId),
              name,
              query,
              types,
              sort,
              flags,
              color);
      redoRecorder.setSearchIdAndUuid(search.getId(), search.getUuid());
      success = true;
      return search;
    } finally {
      mbox.endTransaction(success);
    }
  }

  public void modifySearchFolder(
      OperationContext octxt, int id, String query, String types, String sort)
      throws ServiceException {
    ModifySavedSearch redoRecorder = new ModifySavedSearch(mbox.getId(), id, query, types, sort);

    boolean success = false;
    try {
      mbox.beginTransaction("modifySearchFolder", octxt, redoRecorder);

      SearchFolder search = getSearchFolderById(id);
      mbox.checkItemChangeID(search);

      search.changeQuery(query, types, sort);
      success = true;
    } finally {
      mbox.endTransaction(success);
    }
  }

  public Mountpoint createMountpoint(
      OperationContext octxt,
      int folderId,
      String name,
      String ownerId,
      int remoteId,
      String remoteUuid,
      MailItem.Type view,
      int flags,
      byte color,
      boolean showReminders)
      throws ServiceException {
    return createMountpoint(
        octxt,
        folderId,
        name,
        ownerId,
        remoteId,
        remoteUuid,
        view,
        flags,
        new Color(color),
        showReminders);
  }

  public Mountpoint createMountpoint(
      OperationContext octxt,
      int folderId,
      String name,
      String ownerId,
      int remoteId,
      String remoteUuid,
      MailItem.Type view,
      int flags,
      Color color,
      boolean showReminders)
      throws ServiceException {
    CreateMountpoint redoRecorder =
        new CreateMountpoint(
            mbox.getId(), folderId, name, ownerId, remoteId, remoteUuid, view, flags, color, showReminders);

    boolean success = false;
    try {
      mbox.beginTransaction("createMountpoint", octxt, redoRecorder);
      CreateMountpoint redoPlayer = (CreateMountpoint) mbox.currentChange().getRedoPlayer();

      int mptId = mbox.getNextItemId(redoPlayer == null ? Mailbox.ID_AUTO_INCREMENT : redoPlayer.getId());
      String uuid = redoPlayer == null ? UUIDUtil.generateUUID() : redoPlayer.getUuid();
      Mountpoint mpt =
          Mountpoint.create(
              mptId,
              uuid,
              getFolderById(folderId),
              name,
              ownerId,
              remoteId,
              remoteUuid,
              view,
              flags,
              color,
              showReminders
          );
      redoRecorder.setIdAndUuid(mpt.getId(), mpt.getUuid());
      success = true;
      return mpt;
    } finally {
      mbox.endTransaction(success);
    }
  }

  public Mountpoint refreshMountpoint(
      OperationContext octxt, int mountpointId, String ownerId, int remoteId)
      throws ServiceException {
    RefreshMountpoint redoRecorder = new RefreshMountpoint(mbox.getId(), mountpointId, ownerId, remoteId);
    boolean success = false;
    try {
      mbox.beginTransaction("refreshMountpoint", octxt, redoRecorder);
      Mountpoint mpt = getMountpointById(octxt, mountpointId);
      mpt.setRemoteInfo(ownerId, remoteId);
      success = true;
    } finally {
      mbox.endTransaction(success);
    }

    return getMountpointById(octxt, mountpointId);
  }

  /**
   * @param id - String representation of the ID which MUST be in this mailbox
   * @return FolderStore or null
   */
  @Override
  public FolderStore getFolderById(OpContext octxt, String id) throws ServiceException {
    try {
      String idString = ItemIdentifier.asSimplestString(id, mbox.getAccountId());
      Folder fldr = getFolderById((OperationContext) octxt, Integer.parseInt(idString));
      return fldr;
    } catch (NumberFormatException nfe) {
      return null;
    }
  }

  /**
   * Returns the folder with the specified path, delimited by slashes (<tt>/</tt>).
   *
   * @throws {@link NoSuchItemException} if the folder does not exist
   */
  @Override
  public FolderStore getFolderByPath(OpContext octxt, String path) throws ServiceException {
    return getFolderByPath((OperationContext) octxt, path);
  }

  /**
   * Given a path, resolves as much of the path as possible and returns the folder and the unmatched
   * part.
   *
   * <p>For path e.g. "/foo/bar/baz/gub" where a mailbox has a Folder at "/foo/bar" but NOT one at
   * "/foo/bar/baz" this class can encapsulate this information where: parentFolderStore is the
   * folder at path "/foo/bar" unmatchedPart = "baz/gub".
   *
   * <p>If the returned folder is a mountpoint, then perhaps the remaining part is a subfolder in
   * the remote mailbox.
   */
  @Override
  public ExistingParentFolderStoreAndUnmatchedPart getParentFolderStoreAndUnmatchedPart(
      OpContext octxt, String path) throws ServiceException {
    int baseFolderId = Mailbox.ID_FOLDER_USER_ROOT;
    Pair<Folder, String> pair =
        getFolderByPathLongestMatch((OperationContext) octxt, baseFolderId, path);
    return new ExistingParentFolderStoreAndUnmatchedPart(pair.getFirst(), pair.getSecond());
  }

  @Override
  public void flagFolderAsSubscribed(OpContext ctxt, FolderStore folder) throws ServiceException {
    new MailboxTags(mbox).alterTag(
        (OperationContext) ctxt,
        ((Folder) folder).getId(),
        MailItem.Type.FOLDER,
        Flag.FlagInfo.SUBSCRIBED,
        true,
        null);
  }

  @Override
  public void flagFolderAsUnsubscribed(OpContext ctxt, FolderStore folder) throws ServiceException {
    new MailboxTags(mbox).alterTag(
        (OperationContext) ctxt,
        ((Folder) folder).getId(),
        MailItem.Type.FOLDER,
        Flag.FlagInfo.SUBSCRIBED,
        false,
        null);
  }

  @Override
  public void renameFolder(OpContext octxt, FolderStore folder, String path)
      throws ServiceException {
    new MailboxItems(mbox).rename((OperationContext) octxt, ((Folder) folder).getId(), MailItem.Type.FOLDER, path);
  }

  @Override
  public void deleteFolder(OpContext octxt, String itemId) throws ServiceException {
    new MailboxItems(mbox).delete((OperationContext) octxt, Integer.parseInt(itemId), MailItem.Type.FOLDER);
  }

  @Override
  public void createFolderForMsgs(OpContext octxt, String path) throws ServiceException {
    createFolder(
        (OperationContext) octxt,
        path,
        new Folder.FolderOptions().setDefaultView(MailItem.Type.MESSAGE));
  }

  /**
   * @param perms permission mask ("rwid")
   * @param args extra args
   */
  @Override
  public void modifyFolderGrant(
      OpContext ctxt,
      FolderStore folder,
      com.zimbra.common.mailbox.GrantGranteeType granteeType,
      String granteeId,
      String perms,
      String args)
      throws ServiceException {
    grantAccess(
        (OperationContext) ctxt,
        folder.getFolderIdInOwnerMailbox(),
        granteeId,
        granteeType.asByte(),
        ACL.stringToRights(perms),
        null);
  }

  @Override
  public void modifyFolderRevokeGrant(OpContext ctxt, String folderId, String granteeId)
      throws ServiceException {
    revokeAccess((OperationContext) ctxt, Integer.parseInt(folderId), granteeId);
  }

  @Override
  public void emptyFolder(OpContext octxt, String folderId, boolean removeSubfolders)
      throws ServiceException {
    emptyFolder((OperationContext) octxt, Integer.parseInt(folderId), removeSubfolders);
  }

  @Override
  public List<FolderStore> getUserRootSubfolderHierarchy(OpContext ctxt) throws ServiceException {
    List<Folder> fldrs =
        getFolderById((OperationContext) ctxt, Mailbox.ID_FOLDER_USER_ROOT).getSubfolderHierarchy();
    List<FolderStore> folderStores = Lists.newArrayList(fldrs);
    return folderStores;
  }

  /**
   * Returns the folder with the specified id.
   *
   * @throws NoSuchItemException if the folder does not exist
   */
  public Folder getFolderById(int id) throws ServiceException {
    return (Folder) mbox.getItemById(id, MailItem.Type.FOLDER);
  }

  SearchFolder getSearchFolderById(int searchId) throws ServiceException {
    return (SearchFolder) mbox.getItemById(searchId, MailItem.Type.SEARCHFOLDER);
  }

  /**
   * Checks if folder can be accessed using current operation context.
   *
   * @param octxt current operation context, used for security checks
   * @param folderId id of the requested folder
   * @return if can or cannot access folder
   */
  public boolean canAccessFolder(OperationContext octxt, int folderId) {
    try {
      mbox.getItemById(octxt, folderId, MailItem.Type.FOLDER);
    } catch (ServiceException e) {
      ZimbraLog.security.warn(e.getMessage());
      return false;
    }
    return true;
  }
}
