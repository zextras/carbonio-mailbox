// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.mailbox.acl;

import com.zimbra.common.service.ServiceException;
import com.zimbra.cs.account.Entry;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.account.accesscontrol.PermissionCache;
import java.util.Map;
import java.util.Set;

/** Stores zimbraACE values as a release before the loginAs block would have left them. */
public final class ExistingAces {

  private ExistingAces() {}

  public static void add(Entry entry, String... aces) throws ServiceException {
    Provisioning.getInstance()
        .modifyAttrs(entry, Map.of("+" + Provisioning.A_zimbraACE, aces), false, false);
    PermissionCache.invalidateCache(entry);
  }

  public static Set<String> of(Entry entry) throws ServiceException {
    Provisioning.getInstance().reload(entry);
    return entry.getMultiAttrSet(Provisioning.A_zimbraACE);
  }
}
