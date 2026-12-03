// SPDX-FileCopyrightText: 2022 Synacor, Inc.
// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.client;

import com.google.common.base.CharMatcher;
import com.google.common.base.Strings;
import com.google.common.collect.Lists;
import com.zimbra.client.ZFolder.Color;
import com.zimbra.client.ZFolder.Flag;
import com.zimbra.client.ZFolder.View;
import com.zimbra.client.ZGrant.GranteeType;
import com.zimbra.client.ZMailbox.OwnerBy;
import com.zimbra.client.ZMailbox.SharedItemBy;
import com.zimbra.client.ZMailbox.ZActionResult;
import com.zimbra.common.mailbox.ExistingParentFolderStoreAndUnmatchedPart;
import com.zimbra.common.mailbox.FolderStore;
import com.zimbra.common.mailbox.GrantGranteeType;
import com.zimbra.common.mailbox.ItemIdentifier;
import com.zimbra.common.mailbox.MailboxFolderStore;
import com.zimbra.common.mailbox.OpContext;
import com.zimbra.common.service.ServiceException;
import com.zimbra.common.soap.Element;
import com.zimbra.common.soap.MailConstants;
import com.zimbra.common.util.Pair;
import com.zimbra.common.util.StringUtil;
import com.zimbra.soap.mail.message.CreateSearchFolderRequest;
import com.zimbra.soap.mail.message.CreateSearchFolderResponse;
import com.zimbra.soap.mail.message.GetFolderRequest;
import com.zimbra.soap.mail.message.GetFolderResponse;
import com.zimbra.soap.mail.type.Folder;
import com.zimbra.soap.mail.type.GetFolderSpec;
import com.zimbra.soap.mail.type.NewSearchFolderSpec;
import com.zimbra.soap.type.SearchSortBy;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public class ZMailboxFolders implements MailboxFolderStore {

  private final ZMailbox zmbox;

  public ZMailboxFolders(ZMailbox zmbox) {
    this.zmbox = zmbox;
  }

  @Override
  public FolderStore getFolderByPath(OpContext octxt, String path) throws ServiceException {
    return getFolderByPath(path);
  }

  /**
   * @param id - String representation of integer ID of the folder in its mailbox
   * @return FolderStore or null
   */
  @Override
  public FolderStore getFolderById(OpContext octxt, String id) throws ServiceException {
    return getFolderById(id);
  }

  @Override
  public List<FolderStore> getUserRootSubfolderHierarchy(OpContext ctxt) throws ServiceException {
    List<FolderStore> folders = Lists.newArrayList(getAllFolders());
    return folders;
  }

  @Override
  public void createFolderForMsgs(OpContext octxt, String path) throws ServiceException {
    createFolder(null, path, View.message, Color.DEFAULTCOLOR, null, null);
  }

  @Override
  public void deleteFolder(OpContext octxt, String itemId) throws ServiceException {
    deleteFolder(itemId);
  }

  @Override
  public void emptyFolder(OpContext octxt, String folderId, boolean removeSubfolders)
      throws ServiceException {
    emptyFolder(folderId, removeSubfolders);
  }

  @Override
  public void renameFolder(OpContext octxt, FolderStore folder, String path)
      throws ServiceException {
    renameFolder(folder.getFolderIdAsString(), path);
  }

  /**
   * @param perms permission mask ("rwid")
   * @param args extra args
   */
  @Override
  public void modifyFolderGrant(
      OpContext ctxt,
      FolderStore folder,
      GrantGranteeType granteeType,
      String granteeId,
      String perms,
      String args)
      throws ServiceException {
    modifyFolderGrant(
        folder.getFolderIdAsString(),
        GranteeType.fromCommon(granteeType),
        true,
        granteeId,
        perms,
        args);
  }

  @Override
  public void modifyFolderRevokeGrant(OpContext ctxt, String folderId, String granteeId)
      throws ServiceException {
    modifyFolderRevokeGrant(folderId, granteeId);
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
    if (Strings.isNullOrEmpty(path)) {
      return new ExistingParentFolderStoreAndUnmatchedPart(getFolderById(ZFolder.ID_USER_ROOT), "");
    }
    try {
      Pair<ZFolder, String> pair = getFolderByPathLongestMatch(ZFolder.ID_USER_ROOT, path);
      if (pair != null) {
        return new ExistingParentFolderStoreAndUnmatchedPart(pair.getFirst(), pair.getSecond());
      }
    } catch (ServiceException e) {
    }
    return new ExistingParentFolderStoreAndUnmatchedPart(getFolderById(ZFolder.ID_USER_ROOT), path);
  }

  @Override
  public void flagFolderAsSubscribed(OpContext ctxt, FolderStore folder) throws ServiceException {
    if (folder instanceof ZFolder zFolder && !folder.isIMAPSubscribed()) {
            String flags = zFolder.getFlags() == null ? "" : zFolder.getFlags();
      flags = flags + Flag.imapSubscribed.getFlagChar();
      updateFolder(zFolder.getFolderIdAsString(), null, null, null, null, flags, null);
    }
  }

  @Override
  public void flagFolderAsUnsubscribed(OpContext ctxt, FolderStore folder) throws ServiceException {
    if (folder instanceof ZFolder zFolder && folder.isIMAPSubscribed()) {
            String flags =
          zFolder.getFlags().replace(String.valueOf(Flag.imapSubscribed.getFlagChar()), "");
      updateFolder(zFolder.getFolderIdAsString(), null, null, null, null, flags, null);
    }
  }

  /**
   * find the folder with the specified path, starting from the user root.
   *
   * @param path path of folder. Must start with {@link #PATH_SEPARATOR}.
   * @return ZFolder if found, null otherwise.
   * @throws ServiceException on error
   */
  public ZFolder getFolderByPath(String path) throws ServiceException {
    zmbox.populateFolderCache();
    if (!path.startsWith(ZMailbox.PATH_SEPARATOR)) {
      path = ZMailbox.PATH_SEPARATOR + path;
    }
    if (zmbox.mUserRoot == null) {
      return null;
    }
    return zmbox.mUserRoot.getSubFolderByPath(path.substring(1));
  }

  /**
   * find the folder with the specified id.
   *
   * @param id id of folder
   * @return ZFolder if found, null otherwise.
   * @throws ServiceException on error
   */
  public ZFolder getFolderById(String id) throws ServiceException {
    zmbox.populateFolderCache();
    ZItem item = zmbox.mItemCache.getById(id);
    if (item == null && zmbox.mUserRoot != null) {
      // try rebuilding folder cache
      zmbox.addIdMappings(zmbox.mUserRoot);
    }
    item = zmbox.mItemCache.getById(id);
    if (item == null) {
      /* sometimes when working on behalf of, we're getting just by item id but the
       * cache has fully qualified keys.  Or sometimes it is the other way around.
       */
      try {
        String ident = ItemIdentifier.asSimplestString(id, zmbox.getAccountId());
        if (!id.equals(ident)) {
          item = zmbox.mItemCache.getById(ident);
        }
      } catch (ServiceException e) {
        // This can be raised when constructing an ItemIdentifier with a folder name; e.g., "INBOX"
        if (!(e.getCause() instanceof NumberFormatException)) {
          throw e;
        }
      }
    }
    if (!(item instanceof ZFolder folder)) {
      return null;
    }
        return folder.isHierarchyPlaceholder() ? null : folder;
  }

  /**
   * find the folder with the specified UUID.
   *
   * @param uuid UUID of folder
   * @return ZFolder if found, null otherwise.
   * @throws ServiceException on error
   */
  public ZFolder getFolderByUuid(String uuid) throws ServiceException {
    zmbox.populateFolderCache();
    ZItem item = zmbox.mItemCache.getByUuid(uuid);
    if (!(item instanceof ZFolder folder)) {
      return null;
    }
        return folder.isHierarchyPlaceholder() ? null : folder;
  }

  /**
   * find the folder with the specified path/id. Look up by path first, then id if path not found.
   *
   * @param pathOrId path or id of folder
   * @return ZFolder if found, null otherwise.
   * @throws ServiceException on error
   */
  public ZFolder getFolder(String pathOrId) throws ServiceException {
    ZFolder result = getFolderByPath(pathOrId);
    return result != null ? result : getFolderById(pathOrId);
  }

  /**
   * always bypass caching and issues a GetFolderRequest
   *
   * @param id
   * @return
   * @throws ServiceException
   */
  public ZFolder getFolderRequestById(String id) throws ServiceException {
    Element req =
        zmbox.newRequestElement(MailConstants.GET_FOLDER_REQUEST)
            .addAttribute(MailConstants.A_VISIBLE, true);
    req.addNonUniqueElement(MailConstants.E_FOLDER).addAttribute(MailConstants.A_FOLDER, id);

    Element response = zmbox.invoke(req);
    Element eFolder = response.getOptionalElement(MailConstants.E_FOLDER);
    if (eFolder == null) {
      eFolder = response.getOptionalElement(MailConstants.E_MOUNT);
    }
    if (eFolder == null) {
      return null;
    }

    ZFolder folder = new ZFolder(eFolder, null, zmbox);
    return folder.isHierarchyPlaceholder() ? null : folder;
  }

  /** always bypass caching and issues a GetFolderRequest */
  public ZSharedFolder getSharedFolderById(String id) throws ServiceException {
    GetFolderRequest req = new GetFolderRequest(GetFolderSpec.forID(id));
    req.setVisible(true);
    GetFolderResponse resp = zmbox.invokeJaxb(req);
    Folder folderInfo = resp.getFolder();
    ZSharedFolder folder = new ZSharedFolder(folderInfo, null /* parent */, id, zmbox);
    return folder.isHierarchyPlaceholder() ? null : folder;
  }

  /**
   * Returns all folders and subfolders in this mailbox.
   *
   * @throws ServiceException on error
   * @return all folders and subfolders in this mailbox
   */
  public List<ZFolder> getAllFolders() throws ServiceException {
    zmbox.populateFolderCache();
    List<ZFolder> allFolders = new ArrayList<>();
    if (zmbox.getUserRoot() != null) {
      addSubFolders(zmbox.getUserRoot(), allFolders);
    }
    return allFolders;
  }

  void addSubFolders(ZFolder folder, List<ZFolder> folderList) throws ServiceException {
    if (!folder.isHierarchyPlaceholder()) {
      folderList.add(folder);
    }
    for (ZFolder subFolder : folder.getSubFolders()) {
      addSubFolders(subFolder, folderList);
    }
  }

  /**
   * find the search folder with the specified id.
   *
   * @param id id of folder
   * @return ZSearchFolder if found, null otherwise.
   * @throws ServiceException on error
   */
  public ZSearchFolder getSearchFolderById(String id) throws ServiceException {
    zmbox.populateFolderCache();
    ZItem item = zmbox.mItemCache.getById(id);
    if (item instanceof ZSearchFolder) {
      return (ZSearchFolder) item;
    } else {
      return null;
    }
  }

  /**
   * find the mountpoint with the specified id.
   *
   * @param id id of mountpoint
   * @return ZMountpoint if found, null otherwise.
   * @throws ServiceException on error
   */
  public ZMountpoint getMountpointById(String id) throws ServiceException {
    zmbox.populateFolderCache();
    ZItem item = zmbox.mItemCache.getById(id);
    if (item instanceof ZMountpoint) {
      return (ZMountpoint) item;
    } else {
      return null;
    }
  }

  /**
   * create a new sub folder of the specified parent folder.
   *
   * @param parentId parent folder id
   * @param name name of new folder
   * @param defaultView default view of new folder or null.
   * @param color color of folder, or null to use default
   * @param flags flags for folder, or null
   * @return newly created folder
   * @throws ServiceException on error
   * @param url remote url for rss/atom/ics feeds
   */
  public ZFolder createFolder(
      String parentId,
      String name,
      View defaultView,
      Color color,
      String flags,
      String url)
      throws ServiceException {
    Element req = zmbox.newRequestElement(MailConstants.CREATE_FOLDER_REQUEST);
    Element folderEl = req.addUniqueElement(MailConstants.E_FOLDER);
    folderEl.addAttribute(MailConstants.A_NAME, name);
    folderEl.addAttribute(MailConstants.A_FOLDER, parentId);
    if (defaultView != null) {
      folderEl.addAttribute(MailConstants.A_DEFAULT_VIEW, defaultView.name());
    }
    if (color != null) {
      String s1 = color.getName();
      if (Objects.equals(s1, Color.RGBCOLOR)) {
        folderEl.addAttribute(MailConstants.A_RGB, color.getRgbColorValue());
      } else {
        folderEl.addAttribute(MailConstants.A_COLOR, color.getValue());
      }
    }
    if (flags != null) {
      folderEl.addAttribute(MailConstants.A_FLAGS, flags);
    }
    if (url != null && url.length() > 0) {
      folderEl.addAttribute(MailConstants.A_URL, url);
    }
    Element newFolderEl = zmbox.invoke(req).getElement(MailConstants.E_FOLDER);
    ZFolder newFolder = getFolderById(newFolderEl.getAttribute(MailConstants.A_ID));
    return newFolder != null ? newFolder : new ZFolder(newFolderEl, null, zmbox);
  }

  /**
   * create a new sub folder of the specified parent folder.
   *
   * @param parentId parent folder id
   * @param name name of new folder
   * @param query search query (required)
   * @param types comma-sep list of types to search for. Use null for default value.
   * @param sortBy how to sort the result. Use null for default value.
   * @see {@link ZSearchParams#TYPE_MESSAGE}
   * @return newly created search folder
   * @throws ServiceException on error
   * @param color color of folder
   */
  public ZSearchFolder createSearchFolder(
      String parentId,
      String name,
      String query,
      String types,
      SearchSortBy sortBy,
      Color color)
      throws ServiceException {
    NewSearchFolderSpec spec = NewSearchFolderSpec.forNameQueryAndFolder(name, query, parentId);
    if (color != null) {
      String s1 = color.getName();
      if (Objects.equals(s1, Color.RGBCOLOR)) {
        spec.setRgb(color.getRgbColorValue());
      } else {
        spec.setColor((byte) color.getValue());
      }
    }
    spec.setSearchTypes(types);
    if (sortBy != null) {
      spec.setSortBy(sortBy.name());
    }
    CreateSearchFolderResponse resp = zmbox.invokeJaxb(new CreateSearchFolderRequest(spec));
    ZSearchFolder newSearch = getSearchFolderById(resp.getSearchFolder().getId());
    return newSearch != null ? newSearch : new ZSearchFolder(resp.getSearchFolder(), null, zmbox);
  }

  /**
   * sets or unsets the folder's checked state in the UI
   *
   * @param ids ids of folder to check
   * @param checked checked/unchecked
   * @throws ServiceException on error
   * @return action result
   */
  public ZActionResult modifyFolderChecked(String ids, boolean checked) throws ServiceException {
    return zmbox.doAction(zmbox.folderAction(checked ? "check" : "!check", ids));
  }

  /**
   * modifies the folder's color
   *
   * @param ids ids to modify
   * @param color new color
   * @return action result
   * @throws ServiceException on error
   */
  public ZActionResult modifyFolderColor(String ids, Color color) throws ServiceException {
    return zmbox.doAction(
        zmbox.folderAction("color", ids).addAttribute(MailConstants.A_COLOR, color.getValue()));
  }

  /**
   * hard delete the folder, all items in folder and all sub folders
   *
   * @param ids ids to delete
   * @return action result
   * @throws ServiceException on error
   */
  public ZActionResult deleteFolder(String ids) throws ServiceException {
    return zmbox.doAction(zmbox.folderAction("delete", ids));
  }

  /**
   * hard delete all items in folder and sub folders (doesn't delete the folder itself)
   *
   * @param ids ids of folders to empty
   * @return action result
   * @throws ServiceException on error
   */
  public ZActionResult emptyFolder(String ids) throws ServiceException {
    return emptyFolder(ids, true);
  }

  /**
   * hard delete all items in folder (doesn't delete the folder itself) deletes subfolders contained
   * in the specified folder(s) if <tt>subfolders</tt> is set
   *
   * @param ids ids of folders to empty
   * @param subfolders whether to delete subfolders of this folder
   * @return action result
   * @throws ServiceException on error
   */
  public ZActionResult emptyFolder(String ids, boolean subfolders) throws ServiceException {
    return zmbox.doAction(zmbox.folderAction("empty", ids).addAttribute(MailConstants.A_RECURSIVE, subfolders));
  }

  /**
   * mark all items in folder as read
   *
   * @param ids ids of folders to mark as read
   * @return action result
   * @throws ServiceException on error
   */
  public ZActionResult markFolderRead(String ids) throws ServiceException {
    return zmbox.doAction(zmbox.folderAction("read", ids));
  }

  /**
   * add the contents of the remote feed at target-url to the folder (one time action)
   *
   * @param id of folder to import into
   * @param url url to import
   * @return action result
   * @throws ServiceException on error
   */
  public ZActionResult importURLIntoFolder(String id, String url) throws ServiceException {
    return zmbox.doAction(zmbox.folderAction("import", id).addAttribute(MailConstants.A_URL, url));
  }

  /**
   * change the folder's name; if new name begins with '/', the folder is moved to the new path and
   * any missing path elements are created
   *
   * @param id id of folder to rename
   * @param name new name
   * @return action result
   * @throws ServiceException on error
   */
  public ZActionResult renameFolder(String id, String name) throws ServiceException {
    return renameFolder(id, name, null);
  }

  /**
   * changes the folder's name and moves it be a child of the given target folder.
   *
   * @param id folder id
   * @param name new name
   * @param targetFolderId new parent, or <tt>null</tt> to keep the current parent
   * @return action result
   * @throws ServiceException on error
   */
  public ZActionResult renameFolder(String id, String name, String targetFolderId)
      throws ServiceException {
    Element folderAction = zmbox.folderAction("rename", id);
    folderAction.addAttribute(MailConstants.A_NAME, name);
    if (targetFolderId != null) {
      folderAction.addAttribute(MailConstants.A_FOLDER, targetFolderId);
    }
    return zmbox.doAction(folderAction);
  }

  /**
   * sets or unsets the folder's exclude from free busy state
   *
   * @param ids folder id
   * @param state exclude/not-exclude
   * @throws ServiceException on error
   * @return action result
   */
  public ZActionResult modifyFolderExcludeFreeBusy(String ids, boolean state)
      throws ServiceException {
    return zmbox.doAction(zmbox.folderAction("fb", ids).addAttribute(MailConstants.A_EXCLUDE_FREEBUSY, state));
  }

  /**
   * @param folderId to modify
   * @param granteeType type of grantee
   * @param name of grantee
   * @param perms permission mask ("rwid")
   * @param args extra args
   */
  public ZActionResult modifyFolderGrant(
      String folderId, GranteeType granteeType, String name, String perms, String args)
      throws ServiceException {
    return modifyFolderGrant(folderId, granteeType, false, name, perms, args);
  }

  /**
   * @param folderId to modify
   * @param granteeType type of grantee
   * @param useId - false if granteeId is actually a name/email address
   * @param granteeId of grantee
   * @param perms permission mask ("rwid")
   * @param args extra args
   */
  public ZActionResult modifyFolderGrant(
      String folderId,
      GranteeType granteeType,
      boolean useId,
      String granteeId,
      String perms,
      String args)
      throws ServiceException {
    Element action = zmbox.folderAction("grant", folderId);
    Element grant = action.addUniqueElement(MailConstants.E_GRANT);
    grant.addAttribute(MailConstants.A_RIGHTS, perms);
    if (useId) {
      grant.addAttribute(MailConstants.A_ZIMBRA_ID, granteeId);
    } else {
      grant.addAttribute(MailConstants.A_DISPLAY, granteeId);
    }
    grant.addAttribute(MailConstants.A_DISPLAY, granteeId);
    grant.addAttribute(MailConstants.A_GRANT_TYPE, granteeType.name());
    if (args != null) {
      if (granteeType == GranteeType.key) {
        grant.addAttribute(MailConstants.A_ACCESSKEY, args);
      } else {
        grant.addAttribute(MailConstants.A_ARGS, args);
      }
    }
    ZActionResult r = zmbox.doAction(action);

    /*
     * for key grantee type, the accesskey is not encoded in the <notify>
     * block in FolderAction or the <refresh> block for any calls.
     * accesskey is only returned on explicit GetFolderRequest.
     *
     * add a convenient hack here so client does not have to call
     * mbox.getFolderRequest after a modifyFolderGrant in order to get
     * the (new or modified) accesskey.
     */
    if (granteeType == GranteeType.key) {
      ZFolder folder = getFolderById(folderId);
      for (ZGrant g : folder.getGrants()) {
        if (g.getGranteeType() == GranteeType.key && g.getGranteeId().equals(granteeId)) {
          String key = null;
          Element eAction = r.getResponse().getOptionalElement(MailConstants.E_ACTION);
          if (eAction != null) {
            key = eAction.getAttribute(MailConstants.A_ACCESSKEY, null);
          }
          if (key != null) {
            g.setAccessKey(key);
          }
          break;
        }
      }
    }

    return r;
  }

  /**
   * revoke a grant
   *
   * @param folderId folder id to modify
   * @param grantreeId zimbra ID
   * @return action result
   * @throws ServiceException on error
   */
  public ZActionResult modifyFolderRevokeGrant(String folderId, String grantreeId)
      throws ServiceException {
    Element action = zmbox.folderAction("!grant", folderId);
    action.addAttribute(MailConstants.A_ZIMBRA_ID, grantreeId);
    return zmbox.doAction(action);
  }

  /**
   * set the synchronization url on the folder to {target-url}, empty the folder, and synchronize
   * the folder's contents to the remote feed, also sets {exclude-free-busy-boolean}
   *
   * @param id id of folder
   * @param url new URL
   * @return action result
   * @throws ServiceException on error
   */
  public ZActionResult modifyFolderURL(String id, String url) throws ServiceException {
    return zmbox.doAction(zmbox.folderAction("url", id).addAttribute(MailConstants.A_URL, url));
  }

  public ZActionResult updateFolder(
      String id,
      String name,
      String parentId,
      Color newColor,
      String rgbColor,
      String flags,
      List<ZGrant> acl)
      throws ServiceException {
    Element action = zmbox.folderAction("update", id);
    if (name != null && name.length() > 0) {
      action.addAttribute(MailConstants.A_NAME, name);
    }
    if (parentId != null && parentId.length() > 0) {
      action.addAttribute(MailConstants.A_FOLDER, parentId);
    }
    if (newColor != null) {
      action.addAttribute(MailConstants.A_COLOR, newColor.getValue());
    }
    if (rgbColor != null) {
      action.addAttribute(MailConstants.A_RGB, rgbColor);
    }
    if (flags != null) {
      action.addAttribute(MailConstants.A_FLAGS, flags);
    }
    if (acl != null) {
      Element aclEl = action.addNonUniqueElement(MailConstants.E_ACL);
      for (ZGrant grant : acl) {
        grant.toElement(aclEl);
      }
    }
    return zmbox.doAction(action);
  }

  /**
   * sync the folder's contents to the remote feed specified by the folders URL
   *
   * @param ids folder id
   * @throws ServiceException on error
   * @return action result
   */
  public ZActionResult syncFolder(String ids) throws ServiceException {
    return zmbox.doAction(zmbox.folderAction("sync", ids));
  }

  /**
   * create a new mountpoint in the specified parent folder.
   *
   * @param parentId parent folder id
   * @param name name of new folder
   * @param defaultView default view of new folder.
   * @param color
   * @param flags
   * @param ownerBy used to specify whether owner is an id or account name (email address)
   * @param owner either the id or name of the owner
   * @param itemBy used to specify whether sharedItem is an id or path to the shared item
   * @param sharedItem either the id or path of the item
   * @param reminderEnabled whether client should show reminders on appointments
   * @return newly created folder
   * @throws ServiceException on error
   * @param color initial color
   * @param flags initial flags
   */
  public ZMountpoint createMountpoint(
      String parentId,
      String name,
      View defaultView,
      Color color,
      String flags,
      OwnerBy ownerBy,
      String owner,
      SharedItemBy itemBy,
      String sharedItem,
      boolean reminderEnabled)
      throws ServiceException {
    Element req = zmbox.newRequestElement(MailConstants.CREATE_MOUNTPOINT_REQUEST);
    Element linkEl = req.addUniqueElement(MailConstants.E_MOUNT);
    linkEl.addAttribute(MailConstants.A_NAME, name);
    linkEl.addAttribute(MailConstants.A_FOLDER, parentId);
    if (defaultView != null) {
      linkEl.addAttribute(MailConstants.A_DEFAULT_VIEW, defaultView.name());
    }
    if (color != null) {
      String s1 = color.getName();
      if (Objects.equals(s1, Color.RGBCOLOR)) {
        linkEl.addAttribute(MailConstants.A_RGB, color.getRgbColorValue());
      } else {
        linkEl.addAttribute(MailConstants.A_COLOR, color.getValue());
      }
    }
    if (flags != null) {
      linkEl.addAttribute(MailConstants.A_FLAGS, flags);
    }
    linkEl.addAttribute(
        ownerBy == OwnerBy.BY_ID ? MailConstants.A_ZIMBRA_ID : MailConstants.A_OWNER_NAME, owner);
    linkEl.addAttribute(
        itemBy == SharedItemBy.BY_ID ? MailConstants.A_REMOTE_ID : MailConstants.A_PATH,
        sharedItem);
    linkEl.addAttribute(MailConstants.A_REMINDER, reminderEnabled);
    Element newMountEl = zmbox.invoke(req).getElement(MailConstants.E_MOUNT);
    ZMountpoint newMount = getMountpointById(newMountEl.getAttribute(MailConstants.A_ID));
    return newMount != null ? newMount : new ZMountpoint(newMountEl, null, zmbox);
  }

  /**
   * Given a path, resolves as much of the path as possible and returns the folder and the unmatched
   * part.
   *
   * <p>E.G. if the path is "/foo/bar/baz/gub" and this mailbox has a Folder at "/foo/bar" -- this
   * API returns a Pair containing that Folder and the unmatched part "baz/gub".
   *
   * <p>If the returned folder is a ZMountpoint, then it can be assumed that the remaining part is a
   * subfolder in the remote mailbox.
   *
   * @param baseFolderItemId Folder to start from (pass ZFolder.ID_USER_ROOT as String to start from
   *     the root)
   * @throws ServiceException if the folder with {@code startingFolderId} does not exist or {@code
   *     path} is {@code null} or empty.
   */
  public Pair<ZFolder, String> getFolderByPathLongestMatch(String baseFolderItemId, String path)
      throws ServiceException {
    if (Strings.isNullOrEmpty(path)) {
      throw ServiceException.INVALID_REQUEST("no such folder " + path, null);
    }
    ZFolder folder = getFolderById(baseFolderItemId);
    assert (folder != null);
    String trimmedPath = CharMatcher.is('/').trimFrom(path); // trim leading and trailing '/'
    if (trimmedPath.isEmpty()) { // relative root to the base folder
      return new Pair<>(folder, null);
    }
    String unmatched = null;
    String[] segments = trimmedPath.split("/");
    for (int i = 0; i < segments.length; i++) {
      ZFolder subfolder = folder.getSubFolderByPath(segments[i]);
      if (subfolder == null) {
        unmatched = StringUtil.join("/", segments, i, segments.length - i);
        break;
      }
      folder = subfolder;
      if (folder instanceof ZMountpoint) {
        if ((i + 1) < segments.length) {
          unmatched = StringUtil.join("/", segments, i + 1, segments.length - (i + 1));
        }
        break;
      }
    }
    return new Pair<>(folder, unmatched);
  }
}
