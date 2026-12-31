// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.mailbox.acl;

import com.zextras.mailbox.acl.LoginAsGrants.LoginAsGrant;
import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.AttributeInfo;
import com.zimbra.cs.account.LdapAttributeInfo;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.account.StoreAttributeManager;
import java.util.List;

/**
 * Logs the loginAs grants stored in LDAP. Run at mailbox startup, so that after an upgrade the
 * log lists the grants made before loginAs could no longer be granted. Grants are not removed.
 */
public class LoginAsGrantReport implements Runnable {

  private final LoginAsGrants loginAsGrants;

  public LoginAsGrantReport(LoginAsGrants loginAsGrants) {
    this.loginAsGrants = loginAsGrants;
  }

  @Override
  public void run() {
    checkCallbackIsActive();
    try {
      final List<LoginAsGrant> grants = loginAsGrants.find();
      if (grants.isEmpty()) {
        ZimbraLog.acl.info("No loginAs grants found");
        return;
      }
      ZimbraLog.acl.warn(
          "Found %d loginAs grants. They keep working until revoked; list and revoke them with"
              + " zmloginasaudit",
          grants.size());
      for (LoginAsGrant grant : grants) {
        ZimbraLog.acl.info("loginAs grant found, %s", grant.describe());
      }
    } catch (ServiceException | RuntimeException e) {
      ZimbraLog.acl.warn("Unable to search for loginAs grants", e);
    }
  }

  /**
   * The callback is bound in attrs.xml and loaded by name: if this mailbox cannot load it, new
   * loginAs grants written straight to zimbraACE are not refused, so say it loudly.
   */
  private static void checkCallbackIsActive() {
    try {
      final AttributeInfo info =
          StoreAttributeManager.getInstance().getAttributeInfo(Provisioning.A_zimbraACE);
      if (info == null
          || !(LdapAttributeInfo.get(info).getCallback() instanceof LoginAsAceCallback)) {
        ZimbraLog.acl.error(
            "The zimbraACE callback is not active: loginAs grants written straight to zimbraACE"
                + " are not refused on this server");
      }
    } catch (ServiceException | RuntimeException e) {
      ZimbraLog.acl.error("Unable to check the zimbraACE callback", e);
    }
  }
}
