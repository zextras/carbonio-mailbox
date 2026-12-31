// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.mailbox.acl;

import com.zextras.mailbox.acl.LoginAsGrants.LoginAsGrant;
import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.CliUtil;
import com.zimbra.cs.account.Provisioning;
import java.io.PrintStream;
import java.util.List;

/**
 * Command line audit of loginAs grants: {@code list} prints every grant, {@code revoke} removes
 * them all. Run it after every mailbox node is upgraded, so that no node can still create grants.
 */
public class LoginAsGrantAudit {

  static final int OK = 0;
  static final int FAILED = 1;
  static final int USAGE = 2;

  private final LoginAsGrants loginAsGrants;
  private final PrintStream out;

  LoginAsGrantAudit(LoginAsGrants loginAsGrants, PrintStream out) {
    this.loginAsGrants = loginAsGrants;
    this.out = out;
  }

  public static void main(String[] args) {
    CliUtil.toolSetup();
    final var audit = new LoginAsGrantAudit(new LoginAsGrants(Provisioning::getInstance), System.out);
    System.exit(audit.run(args));
  }

  int run(String[] args) {
    final String command = args.length == 0 ? "list" : args[0];
    if (args.length > 1 || !(command.equals("list") || command.equals("revoke"))) {
      out.println("usage: zmloginasaudit [list|revoke]");
      out.println("  list    print every loginAs grant (default)");
      out.println("  revoke  remove every loginAs grant");
      return USAGE;
    }
    try {
      final List<LoginAsGrant> grants = loginAsGrants.find();
      return command.equals("list") ? list(grants) : revoke(grants);
    } catch (ServiceException e) {
      out.println("Unable to search for loginAs grants: " + e.getMessage());
      return FAILED;
    }
  }

  private int list(List<LoginAsGrant> grants) {
    grants.forEach(grant -> out.println(grant.describe()));
    out.println(grants.size() + " loginAs grants found");
    return OK;
  }

  private int revoke(List<LoginAsGrant> grants) {
    int failed = 0;
    for (LoginAsGrant grant : grants) {
      try {
        loginAsGrants.revoke(grant);
        out.println("revoked, " + grant.describe());
      } catch (ServiceException e) {
        failed++;
        out.println("not revoked, " + grant.describe() + ": " + e.getMessage());
      }
    }
    out.println((grants.size() - failed) + " loginAs grants revoked, " + failed + " failed");
    if (grants.size() > failed) {
      out.println(
          "Running mailboxes drop revoked grants when their cache expires; run"
              + " 'zmprov flushCache -a all' to apply the change now");
    }
    return failed == 0 ? OK : FAILED;
  }
}
