// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.mailbox.acl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zextras.mailbox.MailboxTestSuite;
import com.zimbra.common.account.Key;
import com.zimbra.common.service.ServiceException;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.Domain;
import com.zimbra.cs.account.Entry;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.account.accesscontrol.ACLUtil;
import com.zimbra.cs.account.accesscontrol.GranteeType;
import com.zimbra.cs.account.accesscontrol.RightManager;
import com.zimbra.cs.account.accesscontrol.ZimbraACE;
import com.zimbra.cs.account.accesscontrol.generated.RightConsts;
import com.zimbra.cs.account.ldap.LdapProvisioning;
import com.zimbra.soap.admin.type.CacheEntryType;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class LoginAsAceCallbackTest extends MailboxTestSuite {

  private static final String ALL = "00000000-0000-0000-0000-000000000000 all ";
  private static final String PUBLIC = "99999999-9999-9999-9999-999999999999 pub ";

  private Account owner;
  private Account grantee;

  @BeforeEach
  void setUp() throws Exception {
    owner = createAccount().create();
    grantee = createAccount().create();
  }

  static Stream<String> targets() {
    return Stream.of("account", "domain", "distributionList", "cos", "server", "config", "global");
  }

  @ParameterizedTest
  @MethodSource("targets")
  void addingLoginAsIsRefusedOnEveryTarget(String targetKind) throws Exception {
    final Entry target = target(targetKind);
    final Set<String> before = ExistingAces.of(target);

    assertPermissionDenied(() -> addAce(target, usr("loginAs")));

    assertEquals(before, ExistingAces.of(target));
  }

  @ParameterizedTest
  @ValueSource(strings = {"loginAs", "-loginAs", "+loginAs", "LOGINAS"})
  void everyFormOfLoginAsIsRefused(String right) {
    assertPermissionDenied(() -> addAce(owner, usr(right)));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "usr",
        "grp",
        DEFAULT_DOMAIN_ID + " dom ",
        "example.com edom ",
        DEFAULT_DOMAIN_ID + ":group@external.com egp ",
        ALL,
        PUBLIC,
        "grantee@example.com:secret key ",
        "{grantee with spaces}:{key with spaces} key ",
        "grantee@example.com:pw gst "
      })
  void loginAsIsRefusedForEveryGranteeType(String granteeAndType) {
    final String prefix =
        granteeAndType.equals("usr") || granteeAndType.equals("grp")
            ? grantee.getId() + " " + granteeAndType + " "
            : granteeAndType;

    assertPermissionDenied(() -> addAce(owner, prefix + RightConsts.RT_loginAs));
  }

  @ParameterizedTest
  @ValueSource(strings = {"domain", "distributionList", "cos"})
  void creatingAnEntryWithLoginAsIsRefused(String kind) throws Exception {
    final Provisioning prov = Provisioning.getInstance();
    final Map<String, Object> attrs = new HashMap<>();
    attrs.put(Provisioning.A_zimbraACE, usr(RightConsts.RT_loginAs));
    final String name = UUID.randomUUID().toString();

    final var error =
        assertThrows(
            ServiceException.class,
            () -> {
              switch (kind) {
                case "domain" -> prov.createDomain(name + ".com", attrs);
                case "distributionList" ->
                    prov.createDistributionList(name + "@" + DEFAULT_DOMAIN_NAME, attrs);
                default -> prov.createCos(name, attrs);
              }
            });

    assertTrue(isPermissionDenied(error), error.toString());
    assertNull(prov.get(Key.DomainBy.name, name + ".com"));
    assertNull(prov.get(Key.DistributionListBy.name, name + "@" + DEFAULT_DOMAIN_NAME));
    assertNull(prov.get(Key.CosBy.name, name));
  }

  private static boolean isPermissionDenied(Throwable error) {
    for (Throwable cause = error; cause != null; cause = cause.getCause()) {
      if (cause instanceof ServiceException e && ServiceException.PERM_DENIED.equals(e.getCode())) {
        return true;
      }
    }
    return false;
  }

  @Test
  void attributeNameCaseDoesNotMatter() {
    assertPermissionDenied(
        () ->
            Provisioning.getInstance()
                .modifyAttrs(owner, Map.of("+zimbraace", usr(RightConsts.RT_loginAs))));
  }

  @Test
  void changingTheSecretOfAnExistingKeyGrantIsRefused() throws Exception {
    ExistingAces.add(owner, "partner:AbC key " + RightConsts.RT_loginAs);

    assertPermissionDenied(() -> replaceAces(owner, "partner:aBc key " + RightConsts.RT_loginAs));

    assertEquals(Set.of("partner:AbC key " + RightConsts.RT_loginAs), ExistingAces.of(owner));
  }

  @Test
  void existingKeyGrantIsKeptWhenOtherRightsAreGranted() throws Exception {
    ExistingAces.add(owner, "partner:AbC key " + RightConsts.RT_loginAs);

    ACLUtil.grantRight(Provisioning.getInstance(), owner, Set.of(aceObject(RightConsts.RT_sendAs)));

    assertEquals(
        Set.of("partner:AbC key " + RightConsts.RT_loginAs, usr(RightConsts.RT_sendAs)),
        ExistingAces.of(owner));
  }

  @Test
  void grantRevokedElsewhereIsNotWrittenBackFromAStaleCache() throws Exception {
    final var prov = Provisioning.getInstance();
    ExistingAces.add(owner, usr(RightConsts.RT_loginAs));
    final Account cached = prov.get(Key.AccountBy.id, owner.getId());
    cached.getMultiAttrSet(Provisioning.A_zimbraACE);
    prov.flushCache(CacheEntryType.account, null);
    final Account fresh = prov.get(Key.AccountBy.id, owner.getId());
    prov.modifyAttrs(fresh, Map.of("-" + Provisioning.A_zimbraACE, usr(RightConsts.RT_loginAs)));

    assertPermissionDenied(
        () -> ACLUtil.grantRight(prov, cached, Set.of(aceObject(RightConsts.RT_sendAs))));

    assertEquals(Set.of(), ExistingAces.of(fresh));
  }

  @Test
  void replacingTheAcesWithANewLoginAsIsRefused() throws Exception {
    addAce(owner, usr(RightConsts.RT_sendAs));

    assertPermissionDenied(
        () -> replaceAces(owner, usr(RightConsts.RT_sendAs), usr(RightConsts.RT_loginAs)));

    assertEquals(Set.of(usr(RightConsts.RT_sendAs)), ExistingAces.of(owner));
  }

  @Test
  void creatingAnAccountWithLoginAsIsRefused() {
    final Map<String, Object> attrs = new HashMap<>();
    attrs.put(Provisioning.A_zimbraACE, usr(RightConsts.RT_loginAs));

    assertPermissionDenied(
        () ->
            Provisioning.getInstance()
                .createAccount(UUID.randomUUID() + "@" + DEFAULT_DOMAIN_NAME, "password", attrs));
  }

  @Test
  void existingLoginAsIsKeptWhenOtherRightsAreGranted() throws Exception {
    ExistingAces.add(owner, usr(RightConsts.RT_loginAs));

    ACLUtil.grantRight(Provisioning.getInstance(), owner, Set.of(aceObject(RightConsts.RT_sendAs)));

    assertEquals(
        Set.of(usr(RightConsts.RT_loginAs), usr(RightConsts.RT_sendAs)), ExistingAces.of(owner));
  }

  @Test
  void existingLoginAsCanBeRemoved() throws Exception {
    ExistingAces.add(owner, usr(RightConsts.RT_loginAs), usr(RightConsts.RT_sendAs));

    Provisioning.getInstance()
        .modifyAttrs(owner, Map.of("-" + Provisioning.A_zimbraACE, usr(RightConsts.RT_loginAs)));

    assertEquals(Set.of(usr(RightConsts.RT_sendAs)), ExistingAces.of(owner));
  }

  @Test
  void existingLoginAsCanBeRevoked() throws Exception {
    ExistingAces.add(owner, usr(RightConsts.RT_loginAs));

    ACLUtil.revokeRight(
        Provisioning.getInstance(), owner, Set.of(aceObject(RightConsts.RT_loginAs)));

    assertEquals(Set.of(), ExistingAces.of(owner));
  }

  @Test
  void renamingADomainKeepsItsExistingGrants() throws Exception {
    final var prov = (LdapProvisioning) Provisioning.getInstance();
    final Domain domain = prov.createDomain(UUID.randomUUID() + ".com", new HashMap<>());
    ExistingAces.add(domain, usr(RightConsts.RT_loginAs), usr(RightConsts.RT_viewFreeBusy));
    final String newName = UUID.randomUUID() + ".com";

    prov.renameDomain(domain.getId(), newName);

    assertEquals(
        Set.of(usr(RightConsts.RT_loginAs), usr(RightConsts.RT_viewFreeBusy)),
        ExistingAces.of(prov.get(Key.DomainBy.name, newName)));
  }

  @ParameterizedTest
  @ValueSource(strings = {"sendAs", "sendOnBehalfOf", "viewFreeBusy", "invite", "adminLoginAs"})
  void otherRightsAreAccepted(String right) throws Exception {
    addAce(owner, usr(right));

    assertEquals(Set.of(usr(right)), ExistingAces.of(owner));
  }

  private Entry target(String kind) throws ServiceException {
    final Provisioning prov = Provisioning.getInstance();
    final String name = UUID.randomUUID().toString();
    return switch (kind) {
      case "account" -> owner;
      case "domain" -> prov.createDomain(name + ".com", new HashMap<>());
      case "distributionList" ->
          prov.createDistributionList(name + "@" + DEFAULT_DOMAIN_NAME, new HashMap<>());
      case "cos" -> prov.createCos(name, new HashMap<>());
      case "server" -> prov.getLocalServer();
      case "config" -> prov.getConfig();
      case "global" -> prov.getGlobalGrant();
      default -> throw new IllegalArgumentException(kind);
    };
  }

  private String usr(String right) {
    return grantee.getId() + " usr " + right;
  }

  private ZimbraACE aceObject(String right) throws ServiceException {
    return new ZimbraACE(
        grantee.getId(),
        GranteeType.GT_USER,
        RightManager.getInstance().getRight(right),
        null,
        null);
  }

  private static void addAce(Entry target, String ace) throws ServiceException {
    Provisioning.getInstance().modifyAttrs(target, Map.of("+" + Provisioning.A_zimbraACE, ace));
  }

  private static void replaceAces(Entry target, String... aces) throws ServiceException {
    Provisioning.getInstance().modifyAttrs(target, Map.of(Provisioning.A_zimbraACE, aces));
  }

  private static void assertPermissionDenied(ThrowingAction action) {
    final var error = assertThrows(ServiceException.class, action::run);
    assertEquals(ServiceException.PERM_DENIED, error.getCode());
  }

  @FunctionalInterface
  private interface ThrowingAction {
    void run() throws Exception;
  }
}
