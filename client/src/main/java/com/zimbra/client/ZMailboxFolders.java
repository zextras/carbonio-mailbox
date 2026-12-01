// SPDX-FileCopyrightText: 2022 Synacor, Inc.
// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.client;

import com.google.common.base.Strings;
import com.google.common.collect.Lists;
import com.zimbra.client.ZFolder.Color;
import com.zimbra.client.ZFolder.Flag;
import com.zimbra.client.ZFolder.View;
import com.zimbra.client.ZGrant.GranteeType;
import com.zimbra.common.mailbox.ExistingParentFolderStoreAndUnmatchedPart;
import com.zimbra.common.mailbox.FolderStore;
import com.zimbra.common.mailbox.GrantGranteeType;
import com.zimbra.common.mailbox.MailboxFolderStore;
import com.zimbra.common.mailbox.OpContext;
import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.Pair;
import java.util.List;

public class ZMailboxFolders implements MailboxFolderStore {

  private final ZMailbox zmbox;

  public ZMailboxFolders(ZMailbox zmbox) {
    this.zmbox = zmbox;
  }

  @Override
  public FolderStore getFolderByPath(OpContext octxt, String path) throws ServiceException {
    return zmbox.getFolderByPath(path);
  }

  /**
   * @param id - String representation of integer ID of the folder in its mailbox
   * @return FolderStore or null
   */
  @Override
  public FolderStore getFolderById(OpContext octxt, String id) throws ServiceException {
    return zmbox.getFolderById(id);
  }

  @Override
  public List<FolderStore> getUserRootSubfolderHierarchy(OpContext ctxt) throws ServiceException {
    List<FolderStore> folders = Lists.newArrayList(zmbox.getAllFolders());
    return folders;
  }

  @Override
  public void createFolderForMsgs(OpContext octxt, String path) throws ServiceException {
    zmbox.createFolder(null, path, View.message, Color.DEFAULTCOLOR, null, null);
  }

  @Override
  public void deleteFolder(OpContext octxt, String itemId) throws ServiceException {
    zmbox.deleteFolder(itemId);
  }

  @Override
  public void emptyFolder(OpContext octxt, String folderId, boolean removeSubfolders)
      throws ServiceException {
    zmbox.emptyFolder(folderId, removeSubfolders);
  }

  @Override
  public void renameFolder(OpContext octxt, FolderStore folder, String path)
      throws ServiceException {
    zmbox.renameFolder(folder.getFolderIdAsString(), path);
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
    zmbox.modifyFolderGrant(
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
    zmbox.modifyFolderRevokeGrant(folderId, granteeId);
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
      return new ExistingParentFolderStoreAndUnmatchedPart(zmbox.getFolderById(ZFolder.ID_USER_ROOT), "");
    }
    try {
      Pair<ZFolder, String> pair = zmbox.getFolderByPathLongestMatch(ZFolder.ID_USER_ROOT, path);
      if (pair != null) {
        return new ExistingParentFolderStoreAndUnmatchedPart(pair.getFirst(), pair.getSecond());
      }
    } catch (ServiceException e) {
    }
    return new ExistingParentFolderStoreAndUnmatchedPart(zmbox.getFolderById(ZFolder.ID_USER_ROOT), path);
  }

  @Override
  public void flagFolderAsSubscribed(OpContext ctxt, FolderStore folder) throws ServiceException {
    if (folder instanceof ZFolder zFolder && !folder.isIMAPSubscribed()) {
            String flags = zFolder.getFlags() == null ? "" : zFolder.getFlags();
      flags = flags + Flag.imapSubscribed.getFlagChar();
      zmbox.updateFolder(zFolder.getFolderIdAsString(), null, null, null, null, flags, null);
    }
  }

  @Override
  public void flagFolderAsUnsubscribed(OpContext ctxt, FolderStore folder) throws ServiceException {
    if (folder instanceof ZFolder zFolder && folder.isIMAPSubscribed()) {
            String flags =
          zFolder.getFlags().replace(String.valueOf(Flag.imapSubscribed.getFlagChar()), "");
      zmbox.updateFolder(zFolder.getFolderIdAsString(), null, null, null, null, flags, null);
    }
  }
}
