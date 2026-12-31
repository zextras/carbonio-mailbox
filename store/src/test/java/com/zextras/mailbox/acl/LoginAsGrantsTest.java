// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.mailbox.acl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zextras.mailbox.MailboxTestSuite;
import com.zextras.mailbox.acl.LoginAsGrants.LoginAsGrant;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.Domain;
import com.zimbra.cs.account.Entry;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.account.accesscontrol.generated.RightConsts;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class LoginAsGrantsTest extends MailboxTestSuite {

  private static final String ALL = "00000000-0000-0000-0000-000000000000";

  private final LoginAsGrants loginAsGrants = new LoginAsGrants(Provisioning::getInstance);
  private Account owner;
  private Account grantee;
  private Domain domain;

  @BeforeEach
  void setUp() throws Exception {
    owner = createAccount().create();
    grantee = createAccount().create();
    domain = Provisioning.getInstance().createDomain(UUID.randomUUID() + ".com", new HashMap<>());
  }

  @AfterEach
  void tearDown() throws Exception {
    clearData();
    initData();
  }

  @Test
  void findsLoginAsGrantsOnEveryKindOfTarget() throws Exception {
    ExistingAces.add(owner, usr(RightConsts.RT_loginAs), usr(RightConsts.RT_sendAs));
    ExistingAces.add(domain, ALL + " all -" + RightConsts.RT_loginAs);
    ExistingAces.add(Provisioning.getInstance().getGlobalGrant(), usr(RightConsts.RT_loginAs));

    final List<String> found = describe(loginAsGrants.find());

    assertEquals(3, found.size(), found.toString());
    assertTrue(found.contains(expected("account", owner.getName(), "usr", "loginAs")), found.toString());
    assertTrue(
        found.stream()
            .anyMatch(
                line ->
                    line.startsWith("target: domain " + domain.getName() + ",")
                        && line.endsWith("grantee type: all, right: -loginAs")),
        found.toString());
    assertTrue(found.stream().anyMatch(line -> line.startsWith("target: global ")), found.toString());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "calresource", "account", "dl", "group", "domain", "cos", "server", "config", "global"
      })
  void findsAndRevokesGrantsOnEveryKindOfTarget(String kind) throws Exception {
    final Entry target = target(kind);
    ExistingAces.add(target, usr(RightConsts.RT_loginAs));

    final List<LoginAsGrant> grants = loginAsGrants.find();

    assertEquals(1, grants.size(), describe(grants).toString());
    assertEquals(kind, grants.get(0).targetType().getCode());
    loginAsGrants.revoke(grants.get(0));
    assertTrue(ExistingAces.of(target).stream().noneMatch(LoginAsAceCallback::isLoginAs));
  }

  @ParameterizedTest
  @ValueSource(strings = {" usr -loginAs", ":AbC key loginAs"})
  void revokesDeniedAndKeyGrants(String typeAndRight) throws Exception {
    final String ace =
        (typeAndRight.startsWith(":") ? "partner" : grantee.getId()) + typeAndRight;
    ExistingAces.add(owner, ace);

    for (LoginAsGrant grant : loginAsGrants.find()) {
      loginAsGrants.revoke(grant);
    }

    assertEquals(Set.of(), ExistingAces.of(owner));
  }

  @Test
  void ignoresOtherRights() throws Exception {
    ExistingAces.add(owner, usr(RightConsts.RT_sendAs), usr(RightConsts.RT_adminLoginAs));

    assertEquals(List.of(), loginAsGrants.find());
  }

  @Test
  void revokeRemovesOnlyTheLoginAsGrant() throws Exception {
    ExistingAces.add(owner, usr(RightConsts.RT_loginAs), usr(RightConsts.RT_sendAs));

    for (LoginAsGrant grant : loginAsGrants.find()) {
      loginAsGrants.revoke(grant);
    }

    assertEquals(Set.of(usr(RightConsts.RT_sendAs)), ExistingAces.of(owner));
    assertEquals(List.of(), loginAsGrants.find());
  }

  @Test
  void auditListsGrantsWithoutChangingThem() throws Exception {
    ExistingAces.add(owner, usr(RightConsts.RT_loginAs));
    final var out = new ByteArrayOutputStream();

    final int status = audit(out).run(new String[] {"list"});

    assertEquals(LoginAsGrantAudit.OK, status);
    assertTrue(output(out).contains(expected("account", owner.getName(), "usr", "loginAs")), output(out));
    assertTrue(output(out).contains("1 loginAs grants found"), output(out));
    assertEquals(Set.of(usr(RightConsts.RT_loginAs)), ExistingAces.of(owner));
  }

  @Test
  void auditRevokesEveryGrant() throws Exception {
    ExistingAces.add(owner, usr(RightConsts.RT_loginAs), usr(RightConsts.RT_sendAs));
    ExistingAces.add(domain, ALL + " all " + RightConsts.RT_loginAs);
    final var out = new ByteArrayOutputStream();

    final int status = audit(out).run(new String[] {"revoke"});

    assertEquals(LoginAsGrantAudit.OK, status);
    assertTrue(output(out).contains("2 loginAs grants revoked, 0 failed"), output(out));
    assertEquals(Set.of(usr(RightConsts.RT_sendAs)), ExistingAces.of(owner));
    assertEquals(Set.of(), ExistingAces.of(domain));
  }

  @Test
  void auditRejectsUnknownCommands() {
    final var out = new ByteArrayOutputStream();

    assertEquals(LoginAsGrantAudit.USAGE, audit(out).run(new String[] {"delete"}));
    assertTrue(output(out).startsWith("usage:"), output(out));
  }

  private LoginAsGrantAudit audit(ByteArrayOutputStream out) {
    return new LoginAsGrantAudit(loginAsGrants, new PrintStream(out, true, StandardCharsets.UTF_8));
  }

  private static String output(ByteArrayOutputStream out) {
    return out.toString(StandardCharsets.UTF_8);
  }

  private static List<String> describe(List<LoginAsGrant> grants) {
    return grants.stream().map(LoginAsGrant::describe).toList();
  }

  private String expected(String targetType, String target, String granteeType, String right) {
    return String.format(
        "target: %s %s, grantee: %s (%s), grantee type: %s, right: %s",
        targetType, target, grantee.getName(), grantee.getId(), granteeType, right);
  }

  private Entry target(String kind) throws Exception {
    final Provisioning prov = Provisioning.getInstance();
    final String name = UUID.randomUUID().toString();
    return switch (kind) {
      case "calresource" ->
          prov.createCalendarResource(
              name + "@" + DEFAULT_DOMAIN_NAME,
              "password",
              new HashMap<>(
                  Map.of(
                      Provisioning.A_displayName, name,
                      Provisioning.A_zimbraCalResType, "Location")));
      case "account" -> owner;
      case "dl" -> prov.createDistributionList(name + "@" + DEFAULT_DOMAIN_NAME, new HashMap<>());
      case "group" -> prov.createGroup(name + "@" + DEFAULT_DOMAIN_NAME, new HashMap<>(), true);
      case "domain" -> domain;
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
}
