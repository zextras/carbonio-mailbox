// SPDX-FileCopyrightText: 2022 Synacor, Inc.
// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.common.mailbox;

import com.zimbra.common.service.ServiceException;
import java.util.List;

public interface MailboxImapStore {
    void resetRecentMessageCount(OpContext octxt) throws ServiceException;
    List<Integer> getIdsOfModifiedItemsInFolder(OpContext octxt, int lastSync, int folderId)
            throws ServiceException;
    ZimbraSearchParams createSearchParams(String queryString);
    ZimbraQueryHitResults searchImap(OpContext octx, ZimbraSearchParams params) throws ServiceException;
    List<Integer> resetImapUid(OpContext octxt, List<Integer> itemIds) throws ServiceException;
}
