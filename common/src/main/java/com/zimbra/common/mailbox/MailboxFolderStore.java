// SPDX-FileCopyrightText: 2022 Synacor, Inc.
// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.common.mailbox;

import com.zimbra.common.service.ServiceException;
import java.util.List;

public interface MailboxFolderStore {
    FolderStore getFolderByPath(OpContext octxt, String path) throws ServiceException;
    FolderStore getFolderById(OpContext octxt, String id) throws ServiceException;
    ExistingParentFolderStoreAndUnmatchedPart getParentFolderStoreAndUnmatchedPart(OpContext octxt, String path)
    throws ServiceException;
    void createFolderForMsgs(OpContext octxt, String path) throws ServiceException;
    void renameFolder(OpContext octxt, FolderStore folder, String path) throws ServiceException;
    void deleteFolder(OpContext octxt, String itemId) throws ServiceException;
    void emptyFolder(OpContext octxt, String folderId, boolean removeSubfolders) throws ServiceException;
    void flagFolderAsSubscribed(OpContext ctxt, FolderStore folder) throws ServiceException;
    void flagFolderAsUnsubscribed(OpContext ctxt, FolderStore folder) throws ServiceException;
    List<FolderStore> getUserRootSubfolderHierarchy(OpContext ctxt) throws ServiceException;
    void modifyFolderGrant(OpContext ctxt, FolderStore folder, GrantGranteeType granteeType, String granteeId,
        String perms, String args) throws ServiceException;
    void modifyFolderRevokeGrant(OpContext ctxt, String folderId, String granteeId) throws ServiceException;
}
