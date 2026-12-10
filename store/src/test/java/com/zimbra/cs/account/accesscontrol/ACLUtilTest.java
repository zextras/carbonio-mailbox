// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.cs.account.accesscontrol;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.zextras.mailbox.MailboxTestSuite;
import com.zimbra.common.account.Key.DomainBy;
import com.zimbra.common.service.ServiceException;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.Domain;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.account.accesscontrol.Rights.Admin;
import com.zimbra.soap.admin.type.CacheEntryType;
import com.zimbra.soap.admin.type.GranteeSelector.GranteeBy;
import com.zimbra.soap.type.TargetBy;
import java.util.HashMap;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class ACLUtilTest extends MailboxTestSuite {

  private static Provisioning provisioning;

  @BeforeAll
  static void setUp() {
    provisioning = Provisioning.getInstance();
  }

  @Test
  void grantFromOutdatedCopyKeepsGrantsStoredInTheMeantime() throws Exception {
    final Domain domain = createDomain();
    final Account admin = createDelegatedAdmin();
    final Domain outdatedCopy = loadUncached(domain);

    ACLUtil.grantRight(provisioning, loadUncached(domain), Set.of(allow(admin, Admin.R_setAccountQuota)));
    ACLUtil.grantRight(provisioning, outdatedCopy, Set.of(allow(admin, Admin.R_getAccountInfo)));

    assertEquals(Set.of("setAccountQuota", "getAccountInfo"), storedRightNames(domain));
  }

  @Test
  void bug_revokeFromOutdatedCopyKeepsGrantStoredInTheMeantime() throws Exception {
    final Domain domain = createDomain();
    final Account admin = createDelegatedAdmin();
    final Domain outdatedCopy = loadUncached(domain);

    ACLUtil.grantRight(provisioning, loadUncached(domain), Set.of(allow(admin, Admin.R_setAccountQuota)));
    ACLUtil.revokeRight(provisioning, outdatedCopy, Set.of(allow(admin, Admin.R_setAccountQuota)));

    assertEquals(Set.of("setAccountQuota"), storedRightNames(domain));
  }

  @Test
  void bug_denyFromOutdatedCopyKeepsAllowStoredInTheMeantime() throws Exception {
    final Domain domain = createDomain();
    final Account admin = createDelegatedAdmin();
    final Domain outdatedCopy = loadUncached(domain);

    ACLUtil.grantRight(provisioning, loadUncached(domain), Set.of(allow(admin, Admin.R_setAccountQuota)));
    ACLUtil.grantRight(provisioning, outdatedCopy, Set.of(deny(admin, Admin.R_setAccountQuota)));

    assertEquals(Set.of("setAccountQuota", "-setAccountQuota"), storedRightNames(domain));
  }

  @Test
  void addRightsFromOutdatedCopyKeepsGrantsStoredInTheMeantime() throws Exception {
    final Domain domain = createDomain();
    final Account admin = createDelegatedAdmin();
    final Domain outdatedCopy = loadUncached(domain);

    ACLUtil.addRights(provisioning, loadUncached(domain), Set.of(allow(admin, Admin.R_setAccountQuota)));
    ACLUtil.addRights(provisioning, outdatedCopy, Set.of(allow(admin, Admin.R_getAccountInfo)));

    assertEquals(Set.of("setAccountQuota", "getAccountInfo"), storedRightNames(domain));
  }

  @Test
  void grantingDenyAddsItNextToAllow() throws Exception {
    final Domain domain = createDomain();
    final Account admin = createDelegatedAdmin();

    grant(domain, admin, null);
    grant(domain, admin, RightModifier.RM_DENY);

    assertEquals(Set.of("setAccountQuota", "-setAccountQuota"), storedRightNames(domain));
  }

  @Test
  void grantingTheSameRightTwiceStoresItOnce() throws Exception {
    final Domain domain = createDomain();
    final Account admin = createDelegatedAdmin();

    grant(domain, admin, null);
    grant(domain, admin, null);

    assertEquals(1, loadUncached(domain).getMultiAttr(Provisioning.A_zimbraACE).length);
  }

  private static void grant(Domain domain, Account grantee, RightModifier modifier) throws ServiceException {
    provisioning.grantRight("domain", TargetBy.name, domain.getName(),
        "usr", GranteeBy.name, grantee.getName(), null, "setAccountQuota", modifier);
  }

  private static Domain createDomain() throws ServiceException {
    return provisioning.createDomain(UUID.randomUUID() + ".com", new HashMap<>());
  }

  private static Account createDelegatedAdmin() throws ServiceException {
    return createAccount().withAttribute(Provisioning.A_zimbraIsDelegatedAdminAccount, "TRUE").create();
  }

  private static Domain loadUncached(Domain domain) throws ServiceException {
    provisioning.flushCache(CacheEntryType.domain, null);
    return provisioning.get(DomainBy.id, domain.getId());
  }

  private static ZimbraACE allow(Account grantee, Right right) throws ServiceException {
    return new ZimbraACE(grantee.getId(), GranteeType.GT_USER, right, null, null);
  }

  private static ZimbraACE deny(Account grantee, Right right) throws ServiceException {
    return new ZimbraACE(grantee.getId(), GranteeType.GT_USER, right, RightModifier.RM_DENY, null);
  }

  private static Set<String> storedRightNames(Domain domain) throws ServiceException {
    final Domain stored = loadUncached(domain);
    return Set.of(stored.getMultiAttr(Provisioning.A_zimbraACE)).stream()
        .map(ace -> ace.split(" ")[2])
        .collect(Collectors.toSet());
  }
}
