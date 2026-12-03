// SPDX-FileCopyrightText: 2022 Synacor, Inc.
// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.common.mailbox;


import com.zimbra.common.service.ServiceException;

public interface MailboxStore {
    String getAccountId() throws ServiceException;
    long getSize() throws ServiceException;
    /** Acquire an in process lock relevant for this type of MailboxStore */
    void lock(boolean write);
    /** Release an in process lock relevant for this type of MailboxStore */
    void unlock();
    /**
     * Returns the change sequence number for the most recent transaction.  This will be either the change number
     * for the current transaction or, if no database changes have yet been made in this transaction, the sequence
     * number for the last committed change.
     */
    int getLastChangeID();
    void noOp() throws ServiceException;
}
