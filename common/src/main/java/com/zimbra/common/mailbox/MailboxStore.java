// SPDX-FileCopyrightText: 2022 Synacor, Inc.
// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.common.mailbox;

import java.util.Collection;
import java.util.List;

import com.zimbra.common.service.ServiceException;

public interface MailboxStore {
    String getAccountId() throws ServiceException;
    long getSize() throws ServiceException;
    MailboxFolderStore getFolderStore();
    MailboxTagStore getTagStore();
    MailboxImapStore getImapStore();
    /**
     * Copies the items identified in {@link idlist} to folder {@link targetFolder}
     * @param idlist - list of item ids for items to copy
     * @param targetFolder - Destination folder
     * @return Item IDs of successfully copied items
     */
    List<String> copyItemAction(OpContext ctxt, ItemIdentifier targetFolder, List<ItemIdentifier> idlist)
            throws ServiceException;
    /**
     * Delete <tt>MailItem</tt>s with given ids.  If there is no <tt>MailItem</tt> for a given id, that id is ignored.
     *
     * @param octxt operation context or {@code null}
     * @param itemIds item ids
     * @param nonExistingItems If not null, This gets populated with the item IDs of nonExisting items
     */
    void delete(OpContext octxt, List<Integer> itemIds, List<Integer> nonExistingItems) throws ServiceException;
    /** Acquire an in process lock relevant for this type of MailboxStore */
    void lock(boolean write);
    /** Release an in process lock relevant for this type of MailboxStore */
    void unlock();
    /**
     * @return the item with the specified ID.
     */
    ZimbraMailItem getItemById(OpContext octxt, ItemIdentifier id, MailItemType type) throws ServiceException;
    List<ZimbraMailItem> getItemsById(OpContext octxt, Collection<ItemIdentifier> ids) throws ServiceException;
    /**
     * Returns the change sequence number for the most recent transaction.  This will be either the change number
     * for the current transaction or, if no database changes have yet been made in this transaction, the sequence
     * number for the last committed change.
     */
    int getLastChangeID();
    void noOp() throws ServiceException;
}
